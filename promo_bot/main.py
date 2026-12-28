"""Orquestrador: lê canais -> filtra -> limpa -> manda ao Divulgador."""
import os
import asyncio
import re
import subprocess
import sys
import time

from . import config as C
from . import filtro, inteligencia, links, lojas_extra, ml_vendedor, repetidos, templates, texto as T, vigia, painel, sentinela
from . import cadastro_canais, saude, precos_meus, dicas_bot, monitora_botao
from .driver import Driver, Falha
from .estado import Estado


def _sem(*_a, **_k):
    return None


def avisar_esgotado(chave, canal, texto, cfg, est, modo, log, avisar_robo):
    """Post de 'cupom esgotado' no canal -> manda /cupomacabou ao robô de cupons (ele pergunta se posta)."""
    cods = T.cupons_esgotados(texto)
    if not cods:
        return None
    log("  %s: aviso de ESGOTADO %s" % (chave, ", ".join(cods)))
    if modo != "live":
        return "esgotado_" + modo
    novos = [c for c in cods if not est.ja_fez("esg:" + c)]
    if novos:
        avisar_robo("/cupomacabou %s | %s" % (" ".join(novos), canal))
        for c in novos:
            est.marcar("esg:" + c, "avisado")
    est.marcar(chave, "esgotado_avisado")
    est.salvar()
    return "esgotado_avisado"


def processar_post(post_id, canal, texto, cfg, est, driver, modo, log, notificar,
                   avisar_robo=_sem, divulgador=None, ml_extra=None, resolver=None, midia=None, forcar=False):
    # forcar (13/12, botao Criar promocao do bot de dicas): voce pediu -> nao pula por "ja visto/repetido/
    # mesmo link", mas TODAS as conferencias continuam (preco da loja, esgotado, cupom esgotado/desconhecido)
    chave = "%s:%s" % (canal, post_id)
    if est.ja_fez(chave) and not forcar:
        return "repetido"
    _ant = next((x for x in (est.d.get("retry") or []) if x.get("canal") == canal and x.get("id") == post_id), None)
    if _ant:
        est.d["retry"] = [x for x in est.d["retry"] if x is not _ant]
    if cfg.get("avisar_esgotado", True):
        r = avisar_esgotado(chave, canal, texto, cfg, est, modo, log, avisar_robo)
        if r:
            return r
    if T.tem_sinal_esgotado_no_post(texto):
        log("  pulado %s (o proprio post ja avisa esgotado/encerrado/expirado)" % chave)
        if modo != "dry":
            est.marcar(chave, "pulado:esgotado no post")
        return "pulado"
    limpo = T.limpar(texto, cfg)
    cfg_f = cfg
    if canal in (cfg.get("sacola_liberada_canais") or []):       # ex.: Pincei usa 🛍️ em todo post
        cfg_f = dict(cfg, bloquear_sacola_laranja=False)
    ok, motivo, info = filtro.avaliar(limpo, cfg_f, resolver=resolver)
    if not ok:
        log("  pulado %s (%s)" % (chave, motivo))
        if modo != "dry":
            est.marcar(chave, "pulado:" + motivo)
        return "pulado"
    cupom_code = (info.get("cupom") or "").upper()
    if cupom_code and est.ja_fez("esg:" + cupom_code):
        log("  pulado %s (cupom %s ja avisado como esgotado antes)" % (chave, cupom_code))
        if modo != "dry":
            est.marcar(chave, "pulado:cupom esgotado antes")
        return "pulado"

    cent = cfg["preco"]["centavos_quando_inteiro"]
    p = info["preco"]
    preco_txt = T.formatar_preco(p, cent)
    if p < cfg["preco"]["suspeito_abaixo_de"]:
        log("  aviso: preco suspeito R$ %s (bug?)" % preco_txt)
        if cfg["preco"]["politica_suspeito"] == "pular":
            if modo != "dry":
                est.marcar(chave, "pulado:suspeito")
            return "pulado"
    antigo = inteligencia.preco_antigo(limpo)
    if painel.trava_bloqueia(est, cfg, p, antigo):
        log("  TRAVA %s: preco R$ %s muito abaixo do De R$ %s" % (chave, preco_txt, T.formatar_preco(antigo)))
        if modo != "dry":
            est.marcar(chave, "pulado:trava preco")
            notificar("🛑 Trava de preço: não gerei %s\nPreço lido: R$ %s | De: R$ %s (menos de %d%%). Confira se não é erro de leitura.\nLink: %s\n\nPara desligar a trava: /trava desligar"
                      % (chave, preco_txt, T.formatar_preco(antigo), int(float(cfg.get("trava_preco_pct", 0.3)) * 100), info["link"]))
        return "pulado"
    # 08/12 (pedido do Oscar): mesmo sem "De R$X" no post, nao deixa passar um preco com mais do que o
    # DOBRO do desconto que ele costuma ver nesse MESMO produto (mesma cor/produto/site, pelo historico do
    # SEU grupo) - a nao ser que tenha um cupom forte (>=40%) explicando a queda, ou va um sinal de bug de
    # verdade no proprio post (desconto citado/"De" >= bug_desconto, hoje 60%). Nesses dois casos, gera
    # igual, do jeito que ja fazia. So trava com pelo menos 2 posts no historico (senao a media nao vale nada).
    if painel.flags(est).get("trava"):
        try:
            media, qtd_media = precos_meus.media_recente(limpo)
        except Exception as e:  # noqa
            media, qtd_media = None, 0
            log("  aviso: media de precos: %r" % e)
        pct_media = float(cfg.get("trava_media_pct", 0.5))
        if media and p < media * pct_media:
            det_cupom_pre = T.cupom_detalhes(limpo) if info.get("cupom") else {}
            cupom_min = float(cfg.get("trava_media_cupom_min", 40))
            cupom_forte = det_cupom_pre.get("tipo") == "percent" and (det_cupom_pre.get("valor") or 0) >= cupom_min
            bug_pct = float((cfg.get("inteligencia") or {}).get("bug_desconto", 0.6))
            parece_bug = inteligencia.desconto(limpo, p) >= bug_pct
            if not cupom_forte and not parece_bug:
                log("  TRAVA MEDIA %s: preco R$ %s menos da metade da media R$ %s (%d posts/30d)"
                    % (chave, preco_txt, T.formatar_preco(media), qtd_media))
                if modo != "dry":
                    est.marcar(chave, "pulado:trava media")
                    notificar("🛑 Trava de preço (média): não gerei %s\nPreço lido: R$ %s | Média desse produto (%d posts nos últimos 30 dias): R$ %s — mais da metade abaixo, sem cupom de %d%%+ nem sinal de bug.\nLink: %s\n\nSe for um preço bom de verdade, confira e gere na mão.\nPara desligar a trava: /trava desligar"
                              % (chave, preco_txt, qtd_media, T.formatar_preco(media), int(cupom_min), info["link"]))
                return "pulado"
    link = links.preparar(info["link"], info["loja"])
    extra = None
    if info["loja"] == "mercadolivre" and cfg.get("ml_vendedor_extra", True):
        try:
            extra = (ml_extra or ml_vendedor.extra)(info["link"], limpo, log=log)
        except Exception as e:  # noqa
            log("  ML vendedor: %r" % e)
        if extra:
            log("  extra: " + extra.splitlines()[0])
    if cfg.get("copiar_extra", True):
        do_post = T.extra_do_post(limpo)
        if do_post:
            extra = (extra + "\n\n" + do_post) if extra else do_post
            log("  extra do post: " + do_post.replace("\n", " / ")[:120])

    det_cupom = T.cupom_detalhes(limpo) if info["cupom"] else {}
    if info["cupom"] and not T.cupom_vale(p, det_cupom):
        log("  cupom %s NAO usado: compra minima R$ %s e o produto custa R$ %s" % (info["cupom"], det_cupom.get("minimo"), preco_txt))
        info["cupom"] = None
    # 14/12 (pedido do Oscar): cupom NOMINAL (tem o nome/apelido do canal que postou dentro do codigo,
    # ex.: PINCEI10, PROMOSLUH20) e de uso pessoal de quem postou -- nunca pode ser usado/mostrado por nos.
    # Antes isto so era conferido DENTRO do "if cupom_fixo_por_loja[loja]", entao numa loja sem substituto
    # configurado (toda loja menos Netshoes hoje) o cupom nominal passava direto, sem filtro nenhum --
    # foi assim que PROMOSLUH20 saiu num produto Shopee/Amazon. Agora a checagem roda para QUALQUER loja:
    # se a loja tem cupom_fixo_por_loja, troca por ele (continua igual); se nao tem, remove o cupom da
    # promocao (sem substituto, mas nunca mostra o nominal de outra pessoa).
    if info["cupom"]:
        apelidos = {canal} | set((cfg.get("apelidos_cupom_canal") or {}).get(canal, []))
        if T.cupom_eh_nominal(info["cupom"], apelidos):
            cupom_fixo = (cfg.get("cupom_fixo_por_loja") or {}).get(info["loja"])
            if cupom_fixo and info["cupom"] != cupom_fixo:
                log("  cupom %s -> %s (nominal do canal %s, sempre vira o nosso)" % (info["cupom"], cupom_fixo, canal))
                info["cupom"] = cupom_fixo
            else:
                log("  cupom %s REMOVIDO (nominal do canal %s, sem cupom proprio pra loja '%s')" % (info["cupom"], canal, info["loja"]))
                info["cupom"] = None
    # 28/12 (pedido do Oscar): loja com cupons pausados ate uma data (ex.: Netshoes ate 01/01/27 00h) ->
    # tira o cupom da promocao ate la; depois da data volta sozinho, sem precisar mexer.
    if info["cupom"]:
        ate = (cfg.get("cupom_pausado_ate") or {}).get(info["loja"])
        if ate:
            try:
                import datetime as _dt
                if _dt.datetime.now(_dt.timezone.utc) < _dt.datetime.fromisoformat(str(ate)):
                    log("  cupom %s REMOVIDO (cupons da loja '%s' pausados ate %s)" % (info["cupom"], info["loja"], ate))
                    info["cupom"] = None
            except Exception as e:  # noqa
                log("  cupom_pausado_ate invalido: %r" % e)
    log("  %s -> %s loja=%s preco=%s cupom=%s" % (chave, link, info["loja"], preco_txt, info["cupom"]))
    if modo == "dry":
        return "dry"          # dry NUNCA consome o post: o modo live ainda poderá processá-lo
    # mesmo produto já saiu hoje (pelo robô ou no seu grupo)? só repete se o preço caiu bastante
    rcfg = cfg.get("repetidos") or {}
    reg = repetidos.registro(limpo, link, info.get("preco"))
    if rcfg.get("ligado", True) and not forcar:
        hist = (est.d.get("postados") or []) + (est.d.get("_grupo_hoje") or [])
        rep, motivo = repetidos.ja_postado(reg, hist, rcfg.get("faixas"), rcfg.get("horas", 24), acima=rcfg.get("acima", repetidos.ACIMA))
        if rep:
            log("  pulado %s (%s)" % (chave, motivo))
            est.marcar(chave, "pulado:repetido")
            return "pulado"
    chave_link = "link:" + link
    ant = est.d.get("feitos", {}).get(chave_link)
    if ant and modo == "live" and not forcar and time.time() - ant.get("t", 0) < 12 * 3600:   # canal repostou o MESMO produto em 12 h: não tenta de novo
        log("  pulado %s (mesmo link ja tentado: %s)" % (chave, ant.get("r")))
        est.marcar(chave, "pulado:mesmo link")
        return "pulado"
    est.marcar(chave, "em_andamento")   # marca ANTES: se algo travar, nunca posta em duplicidade
    est.salvar()
    # cupom: cadastra/atualiza na página de cupons do Divulgador (desconto, acima de, máximo, código)
    if info["cupom"] and info["loja"] in filtro.LOJAS and modo == "live" and divulgador is not None and getattr(divulgador, "ligado", False) and cfg.get("cupons_no_divulgador", True):
        det = det_cupom
        if det and det.get("minimo"):
            # 21/11: o Divulgador não guarda compra mínima; o piloto automático aplicaria em produto barato
            log("  cupom %s NAO cadastrado no Divulgador (tem compra minima R$ %s)" % (info["cupom"], det["minimo"]))
        elif det:
            try:
                log("  cupom %s no Divulgador: %s" % (info["cupom"], divulgador.salvar_cupom(info["loja"], info["cupom"], det)))
            except Exception as e:  # noqa
                log("  aviso: cupom no Divulgador falhou: %s" % e)
    try:
        dados = {
            "titulo": inteligencia.titulo(limpo),
            "preco_antigo": (T.formatar_preco(inteligencia.preco_antigo(limpo), cent) if inteligencia.preco_antigo(limpo) else None),
            "loja_nome": info["loja"],
            "foto": (lambda: midia(canal, post_id)) if midia else None,
            "texto": limpo,                              # 28/11: trava de valor v2 le o cupom/desconto do post
            "cupom_cache": est.d.get("cupom_min"),
        }
        res, det = driver.gerar(link, preco_txt, info["cupom"], extra, modo=modo, loja=info["loja"], dados=dados)
        if res in ("gerado", "duplicado") and modo == "live":
            est.d["postados"] = repetidos.limpar_historico((est.d.get("postados") or []) + [reg])
        if res == "gerado" and modo == "live":
            # guarda este link como "link de destrave": e um link que o Divulgador aceitou de verdade
            # agora mesmo, entao serve para tirar qualquer bot de um loop de erro travado mais tarde
            # (manda esse MESMO link de novo -> o Divulgador reconhece "ja foi gerado" e so cancela,
            # nunca publica de novo) sem precisar de nenhum passo manual. Ver ConvTelethon.destravar_forcado.
            est.d["link_destravar"] = link
    except Exception as e:  # Falha, TimeoutError, limite do Telegram etc.
        log("  FALHA %s: %r" % (chave, e))
        try:
            driver.conv.cancelar_tudo()
        except Exception:  # noqa
            pass
        msg_e = str(e)
        awin_instavel = "AWIN INSTAVEL" in msg_e
        # AWIN INSTAVEL: instabilidade da rede de afiliados (nao e bug nosso) - repetir na hora so
        # gasta credito de novo pro mesmo resultado, entao tratamos como definitiva (1 tentativa so)
        # 30/11: 'erro inesperado' em 4 dos 7 bots ao mesmo tempo -> as promocoes eram perdidas na 1a tentativa.
        # Agora o bot que deu erro sai do rodizio e a promocao volta para a fila (outro bot, ate 3 tentativas).
        definitiva = bool(re.search(r"VALOR NAO|cupom desconhecido|recusei clicar|nao tem foto|FloodWait|PRODUTO ESGOTADO", msg_e))
        tents = est.d.setdefault("tentativas", {})
        if len(tents) > 400:
            tents.clear()
        tent = tents.get(chave, 0) + 1
        if not definitiva and hasattr(driver.conv, "marcar_falha"):
            try:
                driver.conv.marcar_falha(msg_e)      # 27/11: bot travado sai do rodizio por 5 min
            except Exception:  # noqa
                pass
        if modo == "live" and not definitiva and tent < 3 and not forcar:
            # falha passageira (tela velha, bot lento...): NAO perde a promocao, tenta de novo em ~8 min (ate 3 vezes)
            tents[chave] = tent
            est.d["feitos"].pop(chave, None)
            est.d["feitos"].pop(chave_link, None)
            est.d["retry"] = (est.d.get("retry") or []) + [{"canal": canal, "id": post_id, "txt": texto, "t": (_ant or {}).get("t", time.time()), "quando": time.time() + 480, "n": tent}]
            log("  vai tentar de novo %s (tentativa %d de 3) em ~8 min" % (chave, tent + 1))
            est.salvar()
            return "falha"
        if awin_instavel:
            # varios posts podem bater nisso ao mesmo tempo (ex.: rede de afiliados fora do ar);
            # evita floodar o Telegram com a mesma notificacao a cada poucos minutos
            ult = est.d.get("ult_aviso_awin", 0)
            if time.time() - ult > 1800:
                notificar("⚠️ Robô de promoções: a rede de afiliados (Awin) está instável, não consegui gerar %s (e possivelmente outras da mesma loja).\nLink: %s\n\nNão é erro do robô; deve voltar ao normal sozinho. Posts dessa loja vão continuar falhando rápido (1 tentativa só) até lá, pra economizar." % (chave, link))
                est.d["ult_aviso_awin"] = time.time()
            else:
                log("  aviso suprimido (AWIN INSTAVEL ja avisado ha pouco): %s" % chave)
        else:
            notificar("⚠️ Robô de promoções: NAO gerei %s%s\n%s\nLink: %s" % (chave, (" (depois de %d tentativas)" % tent) if tent > 1 else "", e, link))
        est.marcar(chave, "falha")
        est.marcar(chave_link, "falha")
        est.salvar()
        return "falha"
    est.marcar(chave, res)
    est.marcar(chave_link, res)
    if res == "gerado":
        est.somar()
    est.salvar()
    log("  resultado %s: %s" % (chave, det))
    return res


def rodar(cfg, posts_por_canal, est, driver, log=print, notificar=lambda m: None, dormir=time.sleep,
          avisar_robo=_sem, divulgador=None, ml_extra=None, resolver=None, perfil=None, agora=None, midia=None,
          entre_posts=None):
    """posts_por_canal: {canal: [(id, texto), ...]} em ordem crescente de id.

    1) avisos de esgotado e posts que não passam no filtro são tratados na hora;
    2) as promoções válidas recebem uma NOTA (inteligencia.nota) e são geradas da maior para a menor,
       no máximo `max_por_canal` de cada canal por execução;
    3) as que sobrarem vão para a FILA e concorrem de novo na próxima execução (até max_idade_min).
    """
    modo = cfg["mode"]
    if modo == "off":
        log("modo OFF: nada a fazer.")
        return {"off": 1}
    agora = agora or time.time()
    lim = cfg["limites"]
    ic = cfg.get("inteligencia") or {}
    cont, feitos, por_canal = {}, 0, {}

    def conta(r):
        cont[r] = cont.get(r, 0) + 1

    def fazer(canal, pid, txt):
        if entre_posts:                       # 15/12: botões (Criar promoção) respondem entre um post e outro
            try:
                entre_posts()
            except Exception as e:  # noqa
                log("aviso: botoes entre posts: %r" % e)
        return processar_post(pid, canal, txt, cfg, est, driver, modo, log, notificar,
                              avisar_robo=avisar_robo, divulgador=divulgador, ml_extra=ml_extra, resolver=resolver,
                              midia=midia)

    # fila da execução anterior + posts novos
    itens = []
    max_idade = lim.get("max_idade_min", 90) * 60
    for f in (est.d.get("fila") or []):
        lim_f = idade_max_min(cfg, f["canal"]) * 60 if max_idade else 0
        if not lim_f or agora - f.get("t", agora) <= lim_f:
            itens.append((f["canal"], f["id"], f["txt"], f.get("t", agora)))
        elif modo != "dry" and not est.ja_fez("%s:%s" % (f["canal"], f["id"])):
            est.marcar("%s:%s" % (f["canal"], f["id"]), "pulado:atrasado na fila")   # 29/11: aparece no resumo
    # 28/11: retry vencido (mais velho que 2x max_idade) nunca mais era tentado nem apagado: a lista crescia
    # para sempre no estado.json (149 itens de ate 85h). Agora sai da lista.
    if max_idade and est.d.get("retry"):
        est.d["retry"] = [f for f in est.d["retry"] if agora - f.get("t", agora) <= max_idade * 2]
    for f in (est.d.get("retry") or []):          # promocoes que falharam por motivo passageiro e voltam para nova tentativa
        if agora >= f.get("quando", 0) and (not max_idade or agora - f.get("t", agora) <= max_idade * 2):
            itens.append((f["canal"], f["id"], f["txt"], f.get("t", agora)))
    vistos = {(c, i) for c, i, _, _ in itens}
    for canal, posts in posts_por_canal.items():
        for p in posts:
            pid, txt = p[0], p[1]
            if (canal, pid) not in vistos:
                itens.append((canal, pid, txt, p[2] if len(p) > 2 and p[2] else agora))
            if modo != "dry":
                est.set_ultimo(canal, pid)

    candidatos = []
    for ordem, (canal, pid, txt, t) in enumerate(itens):
        chave = "%s:%s" % (canal, pid)
        if est.ja_fez(chave):
            continue
        limpo = T.limpar(txt, cfg)
        ok = False
        if not (cfg.get("avisar_esgotado", True) and T.cupons_esgotados(txt)):
            ok, _, info = filtro.avaliar(limpo, cfg, resolver=resolver)
        if not ok:
            conta(fazer(canal, pid, txt))            # pulado / esgotado (não usa o bot)
            continue
        if ic.get("ligada", True):
            info = dict(info or {}, _canal=canal)
            n, det = inteligencia.nota(limpo, info, perfil, cfg)
        else:
            n, det = 0, "inteligencia desligada"
        if ic.get("ligada", True) and perfil and perfil.get("n") and n < ic.get("nota_minima", 0):
            log("  pulado %s (nota %s < %s: %s)" % (chave, n, ic.get("nota_minima"), det))
            if modo != "dry":
                est.marcar(chave, "pulado:nota")
            conta("pulado")
            continue
        candidatos.append((-n, ordem, canal, pid, txt, t, det))
    candidatos.sort()
    if candidatos and ic.get("ligada", True):
        log("ranking: " + " | ".join("%s:%s=%s" % (c[2], c[3], -c[0]) for c in candidatos[:10]))

    fila = []
    max_canal = lim.get("max_por_canal", 0)
    t_gerar = time.time()
    orcamento = float(lim.get("max_ciclo_min", 0) or 0) * 60      # 28/11: um ciclo nao pode passar de N min (alertas de cadastro/BUG/menor preco dependem da leitura do proximo)
    avisou_tempo = False
    for neg, _, canal, pid, txt, t, det in candidatos:
        cheio = feitos >= lim["max_por_execucao"] or est.contagem_hoje() >= lim["max_por_dia"]
        estourou = bool(orcamento) and time.time() - t_gerar > orcamento
        if estourou and not avisou_tempo:
            avisou_tempo = True
            log("ciclo passou de %d min: o resto fica na fila e a proxima leitura dos canais vem agora" % (orcamento // 60))
        prio = canal in (cfg.get("canais_prioridade") or {})       # 29/11: pincei nao fica preso no limite por canal
        if cheio or estourou or (max_canal and not prio and por_canal.get(canal, 0) >= max_canal):
            fila.append({"canal": canal, "id": pid, "txt": txt, "t": t})
            continue
        if ic.get("ligada", True):
            log("  %s:%s nota %s (%s)" % (canal, pid, -neg, det))
        r = fazer(canal, pid, txt)
        conta(r)
        if r in ("gerado", "cancelado_teste", "duplicado"):
            feitos += 1
            por_canal[canal] = por_canal.get(canal, 0) + 1
            dormir(lim["pausa_entre_promocoes_seg"])
    if modo != "dry":
        est.d["fila"] = fila[:lim.get("fila_max", 200)]
    if fila:
        log("%d promoções ficaram na fila para a próxima execução" % len(fila))
    return cont


def grupo_hoje(client, cfg, log):
    """O que saiu no SEU grupo nas últimas 24 h (para não repetir o mesmo produto no dia)."""
    grupo = (cfg.get("inteligencia") or {}).get("meu_grupo")
    if not grupo or not (cfg.get("repetidos") or {}).get("ligado", True):
        return []
    try:
        desde = time.time() - 24 * 3600
        out = []
        for m in client.iter_messages(int(grupo), limit=2000):
            if m.date and m.date.timestamp() < desde:
                break
            if m.message:
                p, _, _ = T.preco(m.message)
                out.append(repetidos.registro(m.message, "", p, m.date.timestamp()))
        log("seu grupo: %d posts nas ultimas 24 h" % len(out))
        return out
    except Exception as e:  # noqa
        log("aviso: nao li o seu grupo: %r" % e)
        return []


def atualizar_perfil(client, cfg, est, log):
    """1x por dia: lê os SEUS posts no seu grupo do Telegram e refaz o perfil da inteligência."""
    ic = cfg.get("inteligencia") or {}
    grupo = ic.get("meu_grupo")
    if not ic.get("ligada", True) or not grupo:
        return est.d.get("perfil")
    perfil = est.d.get("perfil")
    if not inteligencia.perfil_vencido(perfil, ic.get("atualizar_horas", 24)):
        return perfil
    try:
        client.get_dialogs(limit=300)            # carrega o grupo no cache da sessão
        desde = time.time() - ic.get("dias_perfil", 7) * 86400
        textos = []
        for m in client.iter_messages(int(grupo), limit=ic.get("max_posts_perfil", 6000)):
            if m.date and m.date.timestamp() < desde:
                break
            if m.message:
                textos.append(m.message)
        novo = inteligencia.montar_perfil(textos)
        if novo["n"] >= 30:
            est.d["perfil"] = novo
            top = list(novo["palavras"])[:15]
            log("perfil atualizado: %d posts seus; mais comuns: %s" % (novo["n"], ", ".join(top)))
            return novo
        log("perfil: poucos posts (%d); mantive o anterior" % novo["n"])
    except Exception as e:  # noqa
        log("aviso: nao consegui montar o perfil: %r" % e)
    return perfil


def _ler_canais(client, cfg, est, log):
    out = {}
    for canal in cfg["canais"]:
        ultimo = est.ultimo(canal)
        if ultimo is None:
            recentes = client.loop.run_until_complete(_buscar(client, canal, None, max(cfg["limites"]["primeira_vez_ler_ultimos"], 1)))
            n = cfg["limites"]["primeira_vez_ler_ultimos"]
            base = recentes[-1][0] if recentes else 0
            out[canal] = recentes[-n:] if n else []
            if not n and recentes:
                est.set_ultimo(canal, base)
            log("canal %s: primeira leitura (base id=%s)" % (canal, base))
        else:
            todos = client.loop.run_until_complete(_buscar(client, canal, ultimo, 100, com_data=True))
            out[canal] = recentes_apenas(todos, idade_max_min(cfg, canal), est, canal, log)
    return out



def _ler_canais_cadastro(client, cfg, est, log, agora=None):
    """27/11: canais SÓ para cruzar com os cadastros (config.yaml -> canais_cadastro). NUNCA geram promoção.
    Cada canal tem ponteiro próprio ("cadonly:<canal>"); erro num canal não atrapalha os outros nem o ciclo.
    Lê no máximo a cada `cadastro_ler_seg` (padrão 120 s) e para se a leitura passar de 60 s."""
    lista = [c for c in (cfg.get("canais_cadastro") or []) if c and c not in (cfg.get("canais") or [])]
    agora = agora or time.time()
    if not lista or agora - float(est.d.get("_cadonly_ts") or 0) < float(cfg.get("cadastro_ler_seg", 120)):
        return {}
    est.d["_cadonly_ts"] = agora
    out, t0 = {}, time.time()
    for canal in lista:
        if time.time() - t0 > 60:
            log("aviso: leitura dos canais de cadastro passou de 60 s; o resto fica para o próximo ciclo")
            break
        chave = "cadonly:" + canal
        try:
            ultimo = est.ultimo(chave)
            if ultimo is None:
                rec = client.loop.run_until_complete(_buscar(client, canal, None, 1))
                est.set_ultimo(chave, rec[-1][0] if rec else 0)
                log("canal de cadastro %s: primeira leitura (base id=%s)" % (canal, est.ultimo(chave)))
                continue
            msgs = client.loop.run_until_complete(_buscar(client, canal, ultimo, 60, com_data=True))
            if msgs:
                est.set_ultimo(chave, msgs[-1][0])
            out[canal] = [p for p in msgs if not p[2] or agora - p[2] <= 3 * 3600]
        except Exception as e:  # noqa
            log("aviso: canal de cadastro %s nao foi lido: %r" % (canal, e))
    return out


def _verificar_cadastros_canais(posts_por_canal, est, log):
    """v73: manda cada post novo dos canais pro cadastro (Apps Script); se bater, avisa o Oscar
    pelo bot do monitor de precos (NAO cria a promocao sozinho -- so avisa)."""
    for canal, posts in posts_por_canal.items():
        for p in posts:
            pid, txt = p[0], p[1]
            chave = "cad:%s:%s" % (canal, pid)
            if est.ja_fez(chave):
                continue
            try:
                achados = cadastro_canais.verificar(txt, canal, log=log)
                if achados:
                    link = "https://t.me/%s/%s" % (canal, pid)
                    log("  cadastro bateu em %s:%s: %s" % (canal, pid, ", ".join(a.get("nome") or "?" for a in achados)))
                    cadastro_canais.avisar(achados, canal, txt, link, log=log)
            except Exception as e:  # noqa
                log("  aviso: verificacao de cadastro falhou em %s:%s: %r" % (canal, pid, e))
            est.marcar(chave, "cad_verificado")


def idade_max_min(cfg, canal):
    """29/11: canais prioritários (ex.: pincei) esperam mais antes de serem descartados (robô parado / fila cheia)."""
    lim = cfg.get("limites") or {}
    base = lim.get("max_idade_min", 90)
    if canal in (cfg.get("canais_prioridade") or {}):
        return max(base, lim.get("max_idade_prioridade_min", 240))
    return base


def recentes_apenas(msgs, max_idade_min, est, canal, log, agora=None):
    """Posts velhos (ex.: o robô ficou parado) NÃO são postados: só avançam o ponteiro."""
    agora = agora or time.time()
    out = []
    for pid, txt, quando in msgs:
        if max_idade_min and quando and agora - quando > max_idade_min * 60:
            est.set_ultimo(canal, pid)
            chave = "%s:%s" % (canal, pid)
            if not est.ja_fez(chave):          # 29/11: nao some em silencio, aparece no resumo diario
                est.marcar(chave, "pulado:atrasado (mais de %d min)" % max_idade_min)
            continue
        out.append((pid, txt, quando))
    if len(out) < len(msgs):
        log("canal %s: %d posts antigos (mais de %s min) ignorados" % (canal, len(msgs) - len(out), max_idade_min))
    return out


async def _buscar(client, canal, min_id, limite, com_data=False):
    msgs = []
    async for m in client.iter_messages(canal, limit=limite, min_id=min_id or 0):
        if m.message:
            if com_data:
                msgs.append((m.id, m.message, m.date.timestamp() if m.date else None))
            else:
                msgs.append((m.id, m.message))
    return sorted(msgs)


def usar_vigia(cfg, agora=None):
    """Vigia só no modo live, de dia, e quando não é um teste manual."""
    vc = cfg.get("vigia") or {}
    return bool(vc.get("ligado")) and cfg["mode"] == "live" and not os.environ.get("PROMO_TESTE_LINK", "").strip() \
        and not vigia.noite(cfg, agora)


_VERSAO = {"t": 0.0}


def codigo_novo():
    """True se alguém publicou código/config novo depois que esta execução começou (confere a cada 5 min)."""
    if not os.environ.get("GITHUB_ACTIONS") or time.time() - _VERSAO["t"] < 300:
        return False
    _VERSAO["t"] = time.time()
    r = subprocess.run(["git", "fetch", "-q", "origin", "main"], capture_output=True, text=True, timeout=60)
    if r.returncode:
        return False
    r = subprocess.run(["git", "diff", "--quiet", "HEAD", "FETCH_HEAD", "--", "promo_bot", "config.yaml",
                        "requirements.txt", ".github"], capture_output=True, text=True, timeout=60)
    return r.returncode == 1


def proxima_execucao(log):
    """Pede ao GitHub a próxima execução (fica na fila e começa assim que esta terminar)."""
    tok, repo = os.environ.get("GH_TOKEN"), os.environ.get("GITHUB_REPOSITORY")
    if not (tok and repo):
        return False
    import json
    import urllib.request
    req = urllib.request.Request(
        "https://api.github.com/repos/%s/actions/workflows/promo-bot.yml/dispatches" % repo,
        data=json.dumps({"ref": os.environ.get("GITHUB_REF_NAME", "main"), "inputs": {"mode": "", "link": ""}}).encode(),
        headers={"Authorization": "Bearer " + tok, "Accept": "application/vnd.github+json"}, method="POST")
    try:
        urllib.request.urlopen(req, timeout=30)
        log("proxima execucao pedida ao GitHub")
        return True
    except Exception as e:  # noqa
        log("aviso: nao pedi a proxima execucao: %r" % e)
        return False


def salvar_no_git(est, log):
    """No GitHub, grava o estado no repositório durante o dia (se o robô cair, não perde o histórico)."""
    est.salvar()
    try:
        precos_meus.salvar(int((C.carregar().get("menor_preco") or {}).get("dias", 90)))
    except Exception as e:  # noqa
        log("aviso: nao salvei o historico de menor preco: %r" % e)
    if not os.environ.get("GITHUB_ACTIONS"):
        return
    try:
        cmds = [["git", "add", "state/estado.json"], ["git", "add", "-A", "state/precos"],
                ["git", "-c", "user.name=promo-bot", "-c", "user.email=promo-bot@users.noreply.github.com",
                 "commit", "-q", "-m", "estado"],
                ["git", "pull", "-q", "--rebase"], ["git", "push", "-q"]]
        for c in cmds:
            r = subprocess.run(c, capture_output=True, text=True, timeout=60)
            if r.returncode and c[1] == "commit":
                return            # nada mudou
    except Exception as e:  # noqa
        log("aviso: nao salvei o estado no git: %r" % e)


def teste_link_env():
    return bool(os.environ.get("PROMO_TESTE_LINK", "").strip())


def main():
    cfg = C.carregar()
    cfg["_manual"] = os.environ.get("GITHUB_EVENT_NAME") == "workflow_dispatch"
    def log(s):
        saude.pulso()          # 27/11: cada linha de log = sinal de vida (o vigia de saude reinicia se parar)
        print(time.strftime("%H:%M:%S"), s, flush=True)
    if cfg["mode"] == "off":
        log("modo OFF (config.yaml / PROMO_MODE). Nada foi feito. Para ligar: mode: dry, test ou live.")
        return 0
    from telethon.sync import TelegramClient
    from telethon.sessions import StringSession
    from .telethon_conv import ConvTelethon, MultiConv, resolver_bots

    api_id, api_hash, sess = os.environ["TG_API_ID"], os.environ["TG_API_HASH"], os.environ["TG_SESSION"]
    est = Estado(os.environ.get("PROMO_STATE", "state/estado.json"))
    with TelegramClient(StringSession(sess), int(api_id), api_hash) as client:
        def notificar(msg):
            try:
                client.send_message("me", msg)  # Mensagens Salvas do seu Telegram
            except Exception as e:  # noqa
                log("aviso: nao consegui notificar: %s" % e)
        def avisar_robo(msg):
            try:
                client.send_message(cfg["robo_cupons"], msg)   # sai pela sua conta, como se você digitasse
                log("  avisado %s: %s" % (cfg["robo_cupons"], msg))
            except Exception as e:  # noqa
                log("aviso: nao consegui avisar o robo de cupons: %s" % e)
                notificar("⚠️ Robô de promoções: não consegui avisar @%s:\n%s" % (cfg["robo_cupons"], msg))
        def dormir(seg):
            fim_d = time.time() + seg
            while True:                     # em pedacos de 60 s: cada pedaco e um sinal de vida
                saude.pulso()
                falta_d = fim_d - time.time()
                if falta_d <= 0:
                    break
                client.loop.run_until_complete(asyncio.sleep(min(60, falta_d)))   # o vigia continua ouvindo

        def sem_travar(fn, *a):
            """27/11: roda trabalho demorado (navegador do Pechinchou/Pincei, HTTP do cadastro) numa linha de
            execucao separada ENQUANTO o loop do Telegram continua rodando. Antes, 20 min abrindo links do
            Pechinchou sem o loop rodar quebravam a conexao ('very old message') e travavam os bots."""
            saude.pulso()
            try:
                return client.loop.run_until_complete(client.loop.run_in_executor(None, lambda: fn(*a)))
            finally:
                saude.pulso()

        _links = {}

        def resolver_vivo(u):
            """Resolve link encurtado sem travar o Telegram, e lembra o resultado (o mesmo link era aberto 2x:
            no ranking e de novo na hora de gerar)."""
            agora_r = time.time()
            if u in _links and agora_r - _links[u][1] < 6 * 3600:
                return _links[u][0]
            r = sem_travar(lojas_extra.resolver, u)
            if len(_links) > 3000:
                _links.clear()
            _links[u] = (r, agora_r)
            return r

        if cfg["mode"] == "live" and os.environ.get("GITHUB_ACTIONS"):
            saude.vigiar(log, reiniciar=lambda: proxima_execucao(log))
        sent = None
        if cfg["mode"] == "live" and not teste_link_env():
            try:                       # v74: apaga do grupo e avisa quando o Divulgador aplica cupom abaixo do mínimo
                canais_s = list(dict.fromkeys(list(cfg.get("canais") or []) + list((cfg.get("vigia") or {}).get("canais") or [])))
                sent = sentinela.Sentinela(client, cfg, log, canais_s, memoria=est.d.setdefault("cupom_min", {}))
                sent.ligar()
            except Exception as e:  # noqa
                log("aviso: sentinela nao ligou: %r" % e)
        bug_vivo = None
        if cfg["mode"] == "live" and not teste_link_env():
            try:                       # 28/11: alerta de BUG em tempo real (alem da leitura do ciclo)
                canais_b = list(cfg.get("canais") or []) + list((cfg.get("vigia") or {}).get("canais") or []) + list(cfg.get("canais_cadastro") or [])
                cadastro_canais.verificar_bots(log, est)      # confere de quem e cada token (nao mistura os robos)
                bug_vivo = cadastro_canais.BugVigia(client, canais_b, est, log)
                if not bug_vivo.ligar():
                    bug_vivo = None
            except Exception as e:  # noqa
                bug_vivo = None
                log("aviso: alerta de BUG em tempo real nao ligou: %r" % e)
        from .divulgador_api import Divulgador
        teste_link = os.environ.get("PROMO_TESTE_LINK", "").strip()
        def midia(canal, pid):
            """Foto do post original (para o cadastro manual do Divulgador)."""
            try:
                m = client.get_messages(canal, ids=pid)
                return m.photo if m and m.photo else None
            except Exception as e:  # noqa
                log("aviso: nao peguei a foto de %s:%s: %r" % (canal, pid, e))
                return None

        _conv = {}

        def conv_divulgador():
            """UM conjunto de bots do Divulgador por execucao: o rodizio e o 'castigo' dos bots lentos valem entre os ciclos."""
            if "c" not in _conv:
                bots = resolver_bots(client, cfg.get("bots_divulgador") or [cfg["bot_divulgador"]], log)
                if not bots:
                    bots = [cfg["bot_divulgador"]]
                log("bots do Divulgador (rodizio): %s" % ", ".join("@" + x for x in bots))
                # link_destravar: um link ja aceito pelo Divulgador em algum ciclo anterior (guardado no
                # estado). Serve so para tirar um bot de um loop de erro quando o /cancelar normal nao
                # resolve (ver ConvTelethon.zerar/destravar_forcado). Sem esse link ainda (primeira vez
                # que o robo roda, por exemplo), o comportamento continua exatamente igual a antes.
                link_destravar = est.d.get("link_destravar")
                convs = [ConvTelethon(client, x, link_destravar=link_destravar) for x in bots]
                _conv["c"] = convs[0] if len(convs) == 1 else MultiConv(convs)
            return _conv["c"]

        def criar_da_dica(canal, pid):
            """13/12: botao 🚀 Criar promocao do bot de dicas -> (ok, texto da resposta)."""
            from .cadastro_canais import _esc
            if cfg["mode"] != "live":
                return False, "⚠️ O robô está em modo <b>%s</b>: não gera promoção agora." % cfg["mode"]
            m = client.get_messages(canal, ids=pid)
            txt = (m.message or "") if m else ""
            if not txt:
                return False, "❌ O post do canal foi apagado. Não criei."
            avisos = []
            chave = "%s:%s" % (canal, pid)
            res = processar_post(pid, canal, txt, cfg, est, Driver(conv_divulgador(), cfg, log), cfg["mode"], log,
                                 lambda msg: avisos.append(msg), avisar_robo=avisar_robo, divulgador=Divulgador(),
                                 resolver=resolver_vivo, midia=midia, forcar=True)
            r = ((est.d.get("feitos") or {}).get(chave) or {}).get("r", "")
            if res == "gerado":
                return True, "✅ <b>Promoção criada!</b> Preço, cupom e estoque conferidos; foi para um robô do rodízio."
            if res == "duplicado":
                return True, "ℹ️ O Divulgador já tinha essa promoção (não publiquei de novo)."
            det = " ".join(avisos) or r
            if "VALOR NAO" in det:
                motivo = "💲 O preço na loja não é mais o da dica."
            elif "ESGOTADO" in det.upper() or "esgotado" in r:
                motivo = "🚫 Produto ou cupom esgotado."
            elif "cupom desconhecido" in det:
                motivo = "🎟️ O cupom não está ativo no Divulgador."
            elif r.startswith("pulado:"):
                motivo = "⏭️ Não passou nas regras: %s." % r[7:]
            else:
                motivo = "⚠️ Falhou."
            return False, "❌ <b>Não criei.</b> %s\n<i>%s</i>" % (motivo, _esc(det[:350]))

        _botoes = {"ocupado": False, "ult": 0.0}

        def botoes_agora(forcar=False):
            """15/12: botões 🚀 Criar promoção (bot de dicas e monitora). Antes só rodavam quando o ciclo
            de promoções terminava (às vezes 1 h ou mais): agora também entre um post e outro, no máx. a cada 20 s."""
            if _botoes["ocupado"] or (not forcar and time.time() - _botoes["ult"] < 20):
                return
            _botoes["ocupado"], _botoes["ult"] = True, time.time()
            try:
                try:                              # 13/12: botoes do bot de dicas (Criar promocao / passar dicas)
                    dicas_bot.atender(est, log, criar_da_dica)
                except Exception as e:  # noqa
                    log("aviso: bot de dicas: %r" % e)
                try:                              # 13/12: botao Criar promocao do @Achadosfutricamonitorabot
                    monitora_botao.atender(est, log, criar_da_dica)
                except Exception as e:  # noqa
                    log("aviso: botao do monitora: %r" % e)
            finally:
                _botoes["ocupado"] = False

        def painel_agora():
            painel.ler_comandos(client, est, log, cfg)
            painel.resumo_se_hora(client, est, log)
            botoes_agora(forcar=True)

        def ciclo(posts=None):
            painel_agora()
            templates.encaminhar_manuais(client, cfg, est, log, cfg["mode"])   # @di48291bot -> não vira arte
            extras = {}
            lidos_aqui = posts is None
            if posts is None:
                posts = _ler_canais(client, cfg, est, log)
                try:                                              # 27/11: alerta de BUG (todos os canais de promoção)
                    cadastro_canais.enfileirar_bugs(posts, est, log)
                except Exception as e:  # noqa
                    log("aviso: alerta de BUG: %r" % e)
                if not cadastro_canais.configurado():
                    if not est.d.get("_aviso_cadastro"):
                        log("aviso: alerta de cadastro DESLIGADO (faltam CADASTRO_CANAIS_URL/CHAVE ou BOT_MONITOR_TOKEN/CHAT_MONITOR_ID no workflow)")
                        est.d["_aviso_cadastro"] = 1
                else:
                    try:                                          # 27/11: canais só de cadastro (não geram promoção)
                        extras = _ler_canais_cadastro(client, cfg, est, log)
                        cadastro_canais.enfileirar_bugs(extras, est, log)   # BUG também nos canais de nicho
                    except Exception as e:  # noqa
                        log("aviso: canais de cadastro: %r" % e)
            drv = Driver(conv_divulgador(), cfg, log)
            perfil = atualizar_perfil(client, cfg, est, log)
            est.d["_grupo_hoje"] = grupo_hoje(client, cfg, log)
            cont = rodar(cfg, posts, est, drv, log, notificar, dormir=dormir, avisar_robo=avisar_robo,
                         divulgador=Divulgador(), resolver=resolver_vivo, perfil=perfil, midia=midia,
                         entre_posts=botoes_agora)
            if lidos_aqui and cadastro_canais.configurado():     # 13/12: DEPOIS de gerar -> nao avisa cadastro do que o robo acabou de postar
                try:
                    cadastro_canais.enfileirar(posts, est, log)   # em segundo plano, nunca segura o ciclo
                    cadastro_canais.enfileirar(extras, est, log)
                except Exception as e:  # noqa
                    log("aviso: alerta de cadastro: %r" % e)
            try:                                  # 27/11: alerta de MENOR PREÇO (13/12: DEPOIS de gerar -> nao manda dica do que o robo acabou de postar)
                precos_meus.atualizar(client, cfg, log)
                precos_meus.conferir(posts, cfg, est, log)
                precos_meus.conferir(extras, cfg, est, log)
            except Exception as e:  # noqa
                log("aviso: alerta de menor preço: %r" % e)
            est.d["ult_ciclo"] = time.time()
            log("resumo: %s" % cont)
            est.salvar()

        post_tg = re.match(r"https?://t\.me/(?:s/)?([A-Za-z0-9_]+)/(\d+)", teste_link or "")
        if teste_link and cfg["mode"] == "test" and post_tg:
            # teste com um post REAL de um canal (texto + foto), ex.: https://t.me/teniscertocupons/63531
            canal_t, pid_t = post_tg.group(1), int(post_tg.group(2))
            m = client.get_messages(canal_t, ids=pid_t)
            est.d.get("feitos", {}).pop("%s:%s" % (canal_t, pid_t), None)
            log("teste com o post %s/%s" % (canal_t, pid_t))
            ciclo({canal_t: [(pid_t, (m.message or "") if m else "")]})
        elif teste_link and cfg["mode"] == "test":
            # teste manual: usa só este link (não lê os canais, não mexe no ponteiro dos canais)
            log("teste com o link informado: %s" % teste_link)
            ciclo({"teste": [(int(time.time()), "Produto de teste por R$ 99,90 no Pix\n" + teste_link)]})
        elif usar_vigia(cfg):
            if vigia.rodar_vigia(client, cfg, log, ciclo, lambda: salvar_no_git(est, log), dormir, painel_agora, codigo_novo) in ("duracao", "atualizar"):
                proxima_execucao(log)          # não depende do agendamento do GitHub (que atrasa)
        elif vigia.noite(cfg) and not cfg.get("_manual"):
            intervalo = float((cfg.get("vigia") or {}).get("noite_ciclo_min", 30)) * 60
            falta_ciclo = intervalo - (time.time() - float(est.d.get("ult_ciclo") or 0))
            if falta_ciclo > 90:
                # 30/11: antes so desistia e saia; o agendamento do GitHub e fixo a cada 30 min e quase
                # nunca cai na hora exata, entao o robo ficava parado ~1h em vez de ~30 min. Agora
                # espera aqui mesmo, na mesma execucao, e ja faz o ciclo.
                log("madrugada: faltam %d min pro proximo ciclo; esperando aqui mesmo." % (falta_ciclo // 60 + 1))
                dormir(falta_ciclo + 5)
            ciclo()
            # 30/11: nao depende so do agendamento do GitHub (que atrasa/pula sob carga) -- pede a
            # propria proxima execucao direto pela API, como ja acontece de dia e perto das 07:00.
            proxima_execucao(log)
            falta = vigia.segundos_para_dia(cfg)
            if cfg["mode"] == "live" and (cfg.get("vigia") or {}).get("ligado") and 0 < falta <= 40 * 60:
                # perto das 07:00: esta execução espera e já liga o vigia (o agendamento do GitHub atrasa)
                log("madrugada acabando: espero %d min e ligo o vigia" % (falta // 60 + 1))
                dormir(falta + 5)
                if vigia.rodar_vigia(client, cfg, log, ciclo, lambda: salvar_no_git(est, log), dormir, painel_agora, codigo_novo) in ("duracao", "atualizar"):
                    proxima_execucao(log)
        else:
            ciclo()
        if sent:
            sent.desligar()
        if bug_vivo:
            bug_vivo.desligar()
    salvar_no_git(est, log)          # 27/11: grava também o histórico de menor preço (state/precos)
    return 0


if __name__ == "__main__":
    sys.exit(main())
