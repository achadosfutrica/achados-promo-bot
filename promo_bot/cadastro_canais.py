"""Verifica se um post dos canais (fumotom, promotom, pinchei, pechinchou, apromodaluh, etc.)
bate com algum cadastro de cliente, e avisa o Oscar pelo @Achadosfutricamonitorabot pra ele
criar a promocao na mao (NAO cria nada sozinho)."""
import json
import os
import queue
import re
import threading
import time
import urllib.request


def configurado():
    """True se o workflow passou as 4 variaveis do alerta de cadastro (sem elas o alerta fica mudo)."""
    return all(os.environ.get(k) for k in ("CADASTRO_CANAIS_URL", "CADASTRO_CANAIS_CHAVE", "BOT_MONITOR_TOKEN", "CHAT_MONITOR_ID"))


def verificar(texto, canal, log=print):
    """Manda o texto do post pro Apps Script (mesmo motor de combinacao dos cadastros) e devolve
    a lista de quem bateu: [{"id":.., "nome":.., "whatsapp":.., "produto":..}, ...] (vazio se ninguem bateu
    ou se faltou configuracao/deu erro -- nunca trava o robo por causa disso)."""
    url, chave = os.environ.get("CADASTRO_CANAIS_URL", ""), os.environ.get("CADASTRO_CANAIS_CHAVE", "")
    if not url or not chave or not texto:
        return []
    try:
        body = json.dumps({"acao": "verificarCanal", "chave": chave, "texto": texto, "canal": canal}).encode()
        req = urllib.request.Request(url, data=body, headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(req, timeout=20) as r:
            d = json.loads(r.read().decode())
        return d.get("achados") or [] if d.get("ok") else []
    except Exception as e:  # noqa
        log("  aviso: cadastro_canais.verificar falhou (%s): %r" % (canal, e))
        return []


def _pedido(a, nivel=2):
    """30/12 (pedido do Oscar): o que a pessoa PEDIU no cadastro (produto, marca, modelo, tamanho, cor, voltagem,
    valor maximo e observacao), para ele comparar com a oferta. nivel 2 = tudo; 1 = sem observacao; 0 = so o produto."""
    def v(k, n):
        t = " ".join(str(a.get(k) or "").split())
        return _esc(t if len(t) <= n else t[:n - 1] + "…")
    L = ["👤 <b>%s</b> (%s)" % (v("nome", 60) or "?", v("whatsapp", 20) or "sem whatsapp"),
         "🔎 Quer: <b>%s</b>" % (v("produto", 120) or "não informado")]
    if nivel >= 1:
        falta = []
        for k, rotulo in (("marca", "🏭 Marca"), ("modelo", "🔖 Modelo"), ("tamanho", "📐 Tamanho"), ("cor", "🎨 Cor"), ("voltagem", "⚡ Voltagem")):
            if v(k, 60):
                L.append("%s: %s" % (rotulo, v(k, 60)))
            elif k in a:                       # o Apps Script antigo nao manda estes campos: ai nao diz que falta
                falta.append(rotulo.split(" ", 1)[1].lower())
        try:
            vm = float(a.get("valorMax") or 0)
        except (TypeError, ValueError):
            vm = 0
        if vm > 0:
            L.append("💰 Quer pagar até: R$ " + ("{:,.2f}".format(vm)).replace(",", "x").replace(".", ",").replace("x", "."))
        if nivel >= 2 and v("detalhes", 200):
            L.append("📝 Obs.: " + v("detalhes", 200))
        if falta:
            L.append("<i>Não informou: %s</i>" % ", ".join(falta))
    return chr(10).join(L)


def _msg_cadastro(achados, canal, resumo, link):
    fim = (chr(10) + chr(10) + "🛒 <b>Oferta achada</b>" + chr(10) + _esc(resumo) + chr(10) + chr(10) +
           "Canal: " + _esc(canal) + ((chr(10) + link) if link else ""))
    for nivel in (2, 1, 0):                    # muitos clientes no mesmo aviso: encurta para caber no Telegram
        msg = ("\U0001F514 <b>Cadastro pode ter achado</b>" + chr(10) + chr(10) +
               (chr(10) * 2).join(_pedido(a, nivel) for a in achados) + fim)
        if len(msg) <= 3800:
            return msg
    n = 1
    while n < len(achados) and len(chr(10).join(_pedido(a, 0) for a in achados[:n + 1]) + fim) < 3500:
        n += 1
    return ("\U0001F514 <b>Cadastro pode ter achado</b>" + chr(10) + chr(10) + chr(10).join(_pedido(a, 0) for a in achados[:n]) +
            (chr(10) + "… e mais %d cliente(s)" % (len(achados) - n) if n < len(achados) else "") + fim)


def avisar(achados, canal, texto, link, log=print):
    """Manda pro Telegram (bot do monitor de precos) UM aviso com TODOS os cadastros que bateram nesse
    post, pro Oscar criar a promocao (antes de 04/12 mandava uma mensagem separada por cadastro batido;
    um post que batia com varios clientes virava varias mensagens quase identicas - agora vira so UMA,
    com a lista de quem bateu)."""
    token, chat = os.environ.get("BOT_MONITOR_TOKEN", ""), os.environ.get("CHAT_MONITOR_ID", "")
    if not token or not chat or not achados:
        return
    resumo = (texto or "").strip().replace(chr(10), " ")[:200]
    msg = _msg_cadastro(achados, canal, resumo, link)
    try:
        body = json.dumps({"chat_id": chat, "text": msg, "parse_mode": "HTML"}).encode()
        req = urllib.request.Request("https://api.telegram.org/bot%s/sendMessage" % token, data=body,
                                      headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(req, timeout=20) as r:
            mid = (json.loads(r.read().decode() or "{}").get("result") or {}).get("message_id")
        m = re.match(r"https?://t\.me/([A-Za-z0-9_]+)/(\d+)", link or "")
        if mid and m:                        # 13/12: botao 🚀 Criar promocao (igual ao do bot de dicas)
            from . import monitora_botao
            monitora_botao.colocar_botao(token, chat, mid, m.group(1), m.group(2))
    except Exception as e:  # noqa
        log("  aviso: nao consegui avisar cadastro (%d pessoas): %r" % (len(achados), e))


# ---------------------------------------------------------------------------------------------
# 27/11 (correcao do travamento de 16:18-16:58): a conferencia dos cadastros NAO pode mais segurar o
# robo. Antes, cada post novo era mandado ao Apps Script UM POR VEZ dentro do ciclo (5-20 s cada); com
# a fila acumulada no inicio da execucao isso parou a geracao das promocoes por ~40 min. Agora os posts
# entram numa fila e uma linha de execucao separada confere e avisa; o ciclo segue na hora.
# ---------------------------------------------------------------------------------------------
_FILA = queue.Queue(maxsize=400)
_VISTOS = set()
_THREAD = {"t": None}
_EST_ATUAL = {"est": None}    # 04/12: referencia ao Estado atual, p/ o _trabalhar() checar se o post ja virou promocao
MAX_IDADE_SEG = 3 * 3600      # post mais velho que isso nao e conferido (o cliente ja perdeu a oferta)


def _log_fundo(s):
    # NAO usa o log() do robo: ele marca "sinal de vida" e esconderia um travamento do ciclo principal
    print(time.strftime("%H:%M:%S"), s, flush=True)


def _ja_virou_promocao(canal, pid):
    """04/12: True se esse MESMO post (canal:id) ja foi publicado como promocao de verdade pelo robo de
    criacao (processar_post grava isso em est.d['feitos'] com a chave 'canal:id', sem o prefixo 'cad:').
    Se ja virou promocao, nao faz sentido avisar o Oscar pra ele criar na mao de novo."""
    est = _EST_ATUAL.get("est")
    if est is None:
        return False
    r = (est.d.get("feitos") or {}).get("%s:%s" % (canal, pid))
    return bool(r) and r.get("r") in ("gerado", "duplicado")


# ---------------------------------------------------------------------------------------------
# 05/12: o MESMO produto chegava de varios canais (fumotom, lapromotion, iuriindica, nerdofertas...)
# e virava um "Cadastro pode ter achado" por canal. Agora cada cliente recebe o aviso de um produto
# UMA vez a cada 24 h; so avisa de novo se o preco cair pelo menos 5%.
# ---------------------------------------------------------------------------------------------
JANELA_DUP_SEG = 24 * 3600
_STOP = set("de da do das dos e com para por sem em no na a o as os um uma kit tela full hd smart novo nova "
            "original preto preta branco branca bivolt cor unidade unidades".split())


def _assinatura(txt):
    """Identidade do produto: codigos de modelo (ex.: 43a4nvv, hqs43nkhm) ou, sem eles, as 1as palavras fortes."""
    import unicodedata
    t = unicodedata.normalize("NFKD", (txt or "").lower()).encode("ascii", "ignore").decode()
    t = re.sub(r"https?://\S+", " ", t)
    codigos = sorted(set(w for w in re.findall(r"[a-z0-9]{5,}", t)
                         if re.search(r"[a-z]", w) and re.search(r"\d", w) and not re.match(r"^\d+(gb|tb|mah|ml|kg|w|v|hz|btus?|pol|cm|mm|l)$", w)
                         and not re.match(r"^(hdr|ddr|ipx?|usb|wifi|bt|gen|pcie|lpddr)\d+$", w)))
    if codigos:
        return "c:" + "|".join(codigos[:3])
    palavras = [w for w in re.findall(r"[a-z0-9]+", t) if len(w) > 2 and w not in _STOP][:6]
    return "p:" + " ".join(sorted(palavras))


def _valor(s):
    try:
        return float(s.replace(".", "").replace(",", "."))
    except ValueError:
        return None


def _preco(txt):
    """17/12: preco DA OFERTA. Antes pegava o 1o "R$" do texto, e em "De R$ 4.999 por R$ 2.501" ficava com o
    preco riscado (4.999). Agora: o valor depois de "por"; sem "por", o menor R$ do post."""
    t = (txt or "").lower()
    m = re.search(r"\bpor\s*:?\s*r\$\s*([\d.]+(?:,\d{1,2})?)", t)
    if m and _valor(m.group(1)):
        return _valor(m.group(1))
    vals = [v for v in (_valor(x) for x in re.findall(r"r\$\s*([\d.]+(?:,\d{1,2})?)", t)) if v and v >= 1]
    return min(vals) if vals else None


# ---------------------------------------------------------------------------------------------
# 17/12: o "mesmo produto" passou a ser decidido por SEMELHANCA, nao por assinatura exata.
# Caso real: TV Philco 60" do iuriindica (texto com o modelo "P60crb") e do xetdaspromocoes (texto
# "60 POLEGADAS BAIXOU DE PRECO...", sem o modelo) geravam assinaturas diferentes e o cliente
# recebia o aviso 2x no mesmo minuto. Agora compara as palavras do produto (tirando as de promocao),
# respeitando medidas/modelos: Philco 60" != Philco 50"; 256gb != 512gb; P60crb != P50crb.
# So avisa de novo se o preco cair o minimo da faixa (mesma tabela dos robos: ate R$100 20%,
# ate R$500 15%, ate R$1.000 12%, ate R$5.000 10%, acima 5%).
# ---------------------------------------------------------------------------------------------
_PROMO = set(("cupom cupons use usar aplique aplicar selecione pix boleto cartao vista vendido loja oficial "
              "ml meli mercado livre amazon shopee magalu magazine luiza aliexpress frete gratis gratuito "
              "baixou preco precos menor historico oferta ofertas promo promocao promocoes grupo grupos canal "
              "link aqui compre comprar corre corra achado achados off desconto descontos ate acima abaixo "
              "parcelado parcelas sem juros vezes de por no na nos nas em com para pra e ou o a os as um uma "
              "do da dos das ja so hoje agora valor valores reais rs app pagando pague prime full "
              "resgate resgatar pegar pagina queda caiu minimo lancamento estoque ultimas unidades").split())
_TAM = {"rn", "pp", "p", "m", "g", "gg", "xg", "xxg", "xgg"}        # tamanhos (fralda, roupa)
_MEDIDA = re.compile(r"^\d+(?:[.,]\d+)?(?:gb|tb|mb|mah|ml|l|kg|g|w|v|hz|btus?|pol|cm|mm|m|k|pcs?|un)?$")


def _tokens(txt):
    import unicodedata
    t = unicodedata.normalize("NFKD", (txt or "").lower()).encode("ascii", "ignore").decode()
    t = re.sub(r"(?:https?://|www\.)\S+|\S+\.(?:com|br|la|me|co)\S*|@\w+", " ", t)
    t = re.sub(r"r\$\s*[\d.,]+", " ", t)                 # precos nao entram na identidade do produto
    t = re.sub(r"(\d+)\s*(\"|''|”|polegadas|pol)\b", r"\1pol", t)
    return [w for w in re.findall(r"[a-z0-9]+", t) if (w not in _PROMO and len(w) >= 2) or w.isdigit() or w in _TAM]


def _ident(txt):
    """{"c": codigos de modelo, "m": medidas (60pol, 256gb, 4k...), "w": palavras do produto}"""
    tk = _tokens(txt)
    codigos = {w for w in tk if len(w) >= 5 and re.search(r"[a-z]", w) and re.search(r"\d", w) and not _MEDIDA.match(w)
               and not re.match(r"^(hdr|ddr|ipx?|usb|wifi|bt|gen|pcie|lpddr)\d+$", w)}
    medidas = set()
    for w in tk:
        if _MEDIDA.match(w):
            medidas.add(w[:-3] if w.endswith("pol") else w)  # "60pol" e "60" sao a mesma medida
        elif w in _TAM:
            medidas.add("tam_" + w)                     # fralda G != fralda M
    palavras = {w for w in tk if w not in codigos}
    return {"c": sorted(codigos), "m": sorted(medidas), "w": sorted(palavras)}


def mesmo_produto(a, b):
    ca, cb = set(a.get("c") or []), set(b.get("c") or [])
    if ca and cb:                                   # os dois trazem o modelo: decide pelo modelo
        return bool(ca & cb)
    wa, wb = set(a.get("w") or []), set(b.get("w") or [])
    if len(wa) < 3 or len(wb) < 3:
        return False
    ma, mb = set(a.get("m") or []), set(b.get("m") or [])
    so_a, so_b = {m for m in ma - mb if not m.isdigit()}, {m for m in mb - ma if not m.isdigit()}
    if so_a and so_b:                               # medidas diferentes (256gb x 512gb, 4k x 8k)
        return False
    na, nb = {m for m in ma if m.isdigit()}, {m for m in mb if m.isdigit()}
    if na and nb and not (na & nb):                 # 50 x 60 (polegadas, litros...)
        return False
    comum = len(wa & wb)
    return comum / min(len(wa), len(wb)) >= 0.75 and comum >= 4


def _queda_exigida(preco):
    try:
        from . import repetidos
        return repetidos.desconto_exigido(preco)
    except Exception:  # noqa
        return 0.10


def _so_novos(achados, txt, canal):
    """Tira da lista quem ja foi avisado deste produto (ou de um parecido) nas ultimas 24 h.
    Excecao: o preco caiu o minimo da faixa (mudanca grande de valor) -> avisa de novo."""
    if not achados:
        return achados
    est = _EST_ATUAL.get("est")
    reg = est.d.setdefault("cad_avisados2", {}) if est is not None else _AVISADOS_MEM
    agora, ident, preco = time.time(), _ident(txt), _preco(txt)
    for k in list(reg.keys()):                      # limpa o que passou de 24 h
        reg[k] = [h for h in reg[k] if agora - h.get("t", 0) <= JANELA_DUP_SEG][-300:]
        if not reg[k]:
            reg.pop(k, None)
    novos = []
    for a in achados:
        k = str(a.get("id") or a.get("whatsapp") or a.get("nome"))
        hist = reg.setdefault(k, [])
        ant = next((h for h in reversed(hist) if mesmo_produto(ident, h)), None)
        if ant:
            p_ant = ant.get("p")
            if preco and p_ant and preco <= p_ant * (1 - _queda_exigida(preco)) + 0.005:
                _log_fundo("  cadastro %s: mesmo produto, mas preco caiu de R$ %s p/ R$ %s - aviso de novo (%s)"
                           % (a.get("nome"), p_ant, preco, canal))
            else:
                _log_fundo("  cadastro %s ja avisado deste produto (antes R$ %s, agora R$ %s) - nao repito (%s)"
                           % (a.get("nome"), p_ant, preco, canal))
                continue
        hist.append(dict(ident, t=agora, p=preco))
        novos.append(a)
    return novos


_AVISADOS_MEM = {}


def _produto_ja_postado(txt):
    """13/12: o MESMO produto (codigo ou titulo parecido) ja foi mandado postar hoje pelos robos e o preco nao
    caiu o bastante pra repostar -> o aviso de cadastro nao precisa ir (mesma regra dos robos/dicas)."""
    est = _EST_ATUAL.get("est")
    if est is None:
        return False
    try:
        from . import repetidos
        from . import texto as T
        preco = None
        try:
            preco = T.preco(txt) if hasattr(T, "preco") else None
        except Exception:  # noqa
            preco = None
        if preco is None:
            preco = _preco(txt)
        hist = (est.d.get("postados") or []) + (est.d.get("_grupo_hoje") or [])
        rep, _ = repetidos.ja_postado(repetidos.registro(txt, "", preco), hist)
        return bool(rep)
    except Exception:  # noqa
        return False


def _trabalhar():
    while True:
        canal, pid, txt = _FILA.get()
        try:
            t0 = time.time()
            if _ja_virou_promocao(canal, pid):
                _log_fundo("  cadastro %s:%s pulado (esse post ja virou promocao de verdade)" % (canal, pid))
            elif _produto_ja_postado(txt):
                _log_fundo("  cadastro %s:%s pulado (o robo ja mandou postar esse produto hoje)" % (canal, pid))
            else:
                achados = verificar(txt, canal, log=_log_fundo)
                achados = _so_novos(achados, txt, canal)      # 05/12: mesmo produto p/ o mesmo cliente so 1x
                if achados:
                    link = "https://t.me/%s/%s" % (canal, pid)
                    _log_fundo("  cadastro bateu em %s:%s: %s" % (canal, pid, ", ".join(a.get("nome") or "?" for a in achados)))
                    avisar(achados, canal, txt, link, log=_log_fundo)
            if time.time() - t0 > 30:
                _log_fundo("  aviso: conferencia de cadastro lenta (%ds) em %s:%s" % (time.time() - t0, canal, pid))
        except Exception as e:  # noqa
            _log_fundo("  aviso: verificacao de cadastro falhou em %s:%s: %r" % (canal, pid, e))
        finally:
            _FILA.task_done()


def _garantir_thread():
    t = _THREAD["t"]
    if t is None or not t.is_alive():
        t = threading.Thread(target=_trabalhar, name="cadastro_canais", daemon=True)
        t.start()
        _THREAD["t"] = t


def enfileirar(posts_por_canal, est, log=print, agora=None):
    """Poe os posts novos na fila de conferencia e VOLTA NA HORA (nunca espera o Apps Script)."""
    if not configurado():
        return 0
    _EST_ATUAL["est"] = est      # 04/12: guarda a referencia p/ o _trabalhar() poder checar "ja virou promocao"
    _garantir_thread()
    agora = agora or time.time()
    n = 0
    for canal, posts in (posts_por_canal or {}).items():
        for p in posts:
            pid, txt = p[0], p[1]
            quando = p[2] if len(p) > 2 else None
            chave = "cad:%s:%s" % (canal, pid)
            if chave in _VISTOS or est.ja_fez(chave):
                continue
            _VISTOS.add(chave)
            est.marcar(chave, "cad_verificado")
            if quando and agora - quando > MAX_IDADE_SEG:
                continue
            try:
                _FILA.put_nowait((canal, pid, txt))
                n += 1
            except queue.Full:
                log("  aviso: fila da conferencia de cadastro cheia; %s ficou sem conferir" % chave)
    if len(_VISTOS) > 20000:
        _VISTOS.clear()
    return n

# ---------------------------------------------------------------------------------------------
# 27/11: ALERTA DE BUG -- todo post (dos canais de promoção e dos canais_cadastro) que tiver a palavra
# BUG (bug, bugs, bugou, bugado, bugada, "tá bugado"...) vira um aviso NA HORA no @Achadosfutricamonitorabot.
# Fila e linha de execução próprias: não espera a conferência dos cadastros e nunca segura o ciclo.
# ---------------------------------------------------------------------------------------------
BUG_RE = re.compile(r"(?<![a-z0-9])bug(?:s|ou|ado|ada|ados|adas|adao|adassa|zinho)?(?![a-z0-9])", re.I)
_FILA_BUG = queue.Queue(maxsize=200)
_VISTOS_BUG = set()
_THREAD_BUG = {"t": None}


def tem_bug(texto):
    return bool(BUG_RE.search(texto or ""))


def _telegram(token, chat, msg, html=True):
    dados = {"chat_id": chat, "text": msg, "disable_web_page_preview": False}
    if html:
        dados["parse_mode"] = "HTML"
    body = json.dumps(dados).encode()
    req = urllib.request.Request("https://api.telegram.org/bot%s/sendMessage" % token, data=body,
                                 headers={"Content-Type": "application/json"}, method="POST")
    urllib.request.urlopen(req, timeout=20)
    return True


def _enviar_monitor(msg, log=print):
    token, chat = os.environ.get("BOT_MONITOR_TOKEN", ""), os.environ.get("CHAT_MONITOR_ID", "")
    if not token or not chat:
        return False
    return _telegram(token, chat, msg, html=True)


ROTULO_ROBO = "@AchadosFutricaBot"
ROTULO_MONITORA = "@Achadosfutricamonitorabot"
_BLOQUEADOS = set()        # destinos cujo token NAO e do bot esperado (conferido no getMe): nunca recebem alerta


def destinos_bug():
    """14/12 (pedido do Oscar): para onde vai o alerta de BUG: [(rotulo, token, chat)].
    Ate 13/12 tentava 1o o @AchadosFutricaBot (BOT_ROBO_TOKEN) e so usava o @Achadosfutricamonitorabot
    como reserva. O Oscar pediu pra esse alerta NUNCA ir pro robo principal -- agora vai sempre e so
    pelo @Achadosfutricamonitorabot. BOT_ROBO_TOKEN/CHAT_ROBO_ID ficam sem uso aqui (verificar_bots
    continua conferindo esse token normalmente, sem problema)."""
    chat_m = os.environ.get("CHAT_MONITOR_ID", "")
    out = []
    tm = os.environ.get("BOT_MONITOR_TOKEN", "")
    if tm and chat_m and ROTULO_MONITORA not in _BLOQUEADOS:
        out.append((ROTULO_MONITORA, tm, chat_m))
    return out


def _getme(token):
    """Dono do token (username do bot) segundo o Telegram. O token nunca vai para o log."""
    with urllib.request.urlopen("https://api.telegram.org/bot%s/getMe" % token, timeout=15) as r:
        d = json.loads(r.read().decode())
    return ((d.get("result") or {}).get("username") or "")


_VERIFICADO = {"feito": False}


def verificar_bots(log=print, est=None):
    """28/11: CONFERE de quem e cada token antes de usar, para nunca misturar os robos:
      - BOT_ROBO_TOKEN tem que ser do @AchadosFutricaBot; se for de outro bot (ex.: monitora/dicas), o destino e BLOQUEADO
        (o alerta de BUG vai so pelo monitora) e o aviso sai no monitora;
      - BOT_MONITOR_TOKEN tem que ser do @Achadosfutricamonitorabot (so avisa, nao bloqueia: nao pode ficar sem alerta);
      - BOT_DICAS_TOKEN: so registra de quem e.
    Se o robo estiver certo, manda UMA confirmacao no chat dele (guardada no estado: nao repete)."""
    if _VERIFICADO["feito"]:
        return dict(_VERIFICADO.get("nomes") or {})
    _VERIFICADO["feito"] = True
    toks = {"robo": os.environ.get("BOT_ROBO_TOKEN", ""), "monitora": os.environ.get("BOT_MONITOR_TOKEN", ""),
            "dicas": os.environ.get("BOT_DICAS_TOKEN", "")}
    esperado = {"robo": ROTULO_ROBO.lstrip("@"), "monitora": ROTULO_MONITORA.lstrip("@")}
    nomes, problemas = {}, []
    for k, t in toks.items():
        if not t:
            continue
        try:
            nomes[k] = _getme(t)
        except Exception as e:  # noqa
            log("  aviso: nao consegui conferir de quem e o token %s: %r" % (k, e))
    _VERIFICADO["nomes"] = dict(nomes)
    if nomes:
        log("  bots dos tokens: " + ", ".join("%s=@%s" % (k, v) for k, v in nomes.items()))
    if "robo" in nomes and nomes["robo"].lower() != esperado["robo"].lower():
        _BLOQUEADOS.add(ROTULO_ROBO)
        problemas.append("o secret BOT_ROBO_TOKEN e do bot @%s, e NAO do %s. O alerta de BUG nao vai usar esse token (vai pelo monitora). "
                         "Troque o secret pelo token do %s (BotFather)." % (nomes["robo"], ROTULO_ROBO, ROTULO_ROBO))
    if "monitora" in nomes and nomes["monitora"].lower() != esperado["monitora"].lower():
        problemas.append("o secret BOT_MONITOR_TOKEN e do bot @%s, e nao do %s." % (nomes["monitora"], ROTULO_MONITORA))
    vistos = {}
    for k, t in toks.items():
        if t and t in vistos:
            problemas.append("os secrets %s e %s tem o MESMO token." % (vistos[t], k))
        vistos.setdefault(t, k) if t else None
    for p in problemas:
        log("  ATENCAO: " + p)
        try:
            _enviar_monitor("⚠️ <b>Token conferido no robo</b>: " + _esc(p))
        except Exception as e:  # noqa
            log("  aviso: nao consegui avisar o problema do token: %r" % e)
    # 14/12: o alerta de BUG nao usa mais o @AchadosFutricaBot (ver destinos_bug) -- a confirmacao "os
    # alertas de BUG vao chegar neste chat" no chat do robo ficaria errada, entao nao manda mais.
    return nomes


BUG_CABECALHO = "\U0001F41E ACHADO BUGADO! Corre, pode acabar a qualquer momento!"
BUG_RODAPE = ""
_SO_CANAL = re.compile(r"^\s*(?:@\w+|(?:https?://)?t\.me/\S+)\s*$", re.I)
_TME = re.compile(r"(?:https?://)?t\.me/\S+", re.I)


def mensagem_pronta_bug(txt, limite=900):
    """28/11: a MENSAGEM PRONTA do BUG: o post do canal limpo (sem @canal nem t.me de outro canal), com
    cabecalho de BUG, pronta para copiar/encaminhar. Corta por linha (nunca no meio de um link)."""
    linhas = []
    for l in (txt or "").splitlines():
        l = l.rstrip()
        if _SO_CANAL.match(l):
            continue
        l = _TME.sub("", l).rstrip()
        l = re.sub(r"(?:\s|^)(?:via|fonte|canal|origem)\s*:?\s*$", "", l, flags=re.I).rstrip()   # sobra de "via t.me/..."
        linhas.append(l)
    corpo, usado = [], 0
    for l in linhas:
        if usado + len(l) + 1 > limite and corpo:
            break
        corpo.append(l)
        usado += len(l) + 1
    corpo = re.sub(r"\n{3,}", "\n\n", "\n".join(corpo)).strip()
    if not corpo:
        return ""
    partes = [BUG_CABECALHO, corpo]
    if BUG_RODAPE:
        partes.append(BUG_RODAPE)
    return "\n\n".join(partes)


def _enviar_bug(canal, pid, txt, log=print):
    """Manda o alerta + a mensagem pronta. So pelo @Achadosfutricamonitorabot (ver destinos_bug). Volta o rotulo do destino."""
    resumo = _esc((txt or "").strip()[:600])
    alerta = ("\U0001F41E <b>BUG encontrado</b> · canal <b>%s</b>" % _esc(canal) + chr(10) + chr(10) + resumo +
              chr(10) + chr(10) + "https://t.me/%s/%s" % (canal, pid))
    pronta = mensagem_pronta_bug(txt)
    if pronta:
        alerta += (chr(10) + chr(10) + "✉️ <b>Mensagem pronta</b> na mensagem de baixo. Os links sao do canal de origem: "
                   "passe pelo Divulgador para sair com o seu afiliado.")
    erros = []
    for rotulo, token, chat in destinos_bug():
        msg = alerta if not erros else ("⚠️ (nao consegui avisar no %s: %s)" % (erros[-1][0], _esc(str(erros[-1][1])[:80])) + chr(10) + chr(10) + alerta)
        ok = False
        for tent in (1, 2, 3):
            try:
                _telegram(token, chat, msg, html=True)
                ok = True
                break
            except Exception as e:  # noqa
                erros.append((rotulo, e))
                time.sleep(2 * tent)
        if not ok:
            continue
        if pronta:
            for tent in (1, 2):
                try:
                    _telegram(token, chat, pronta, html=False)
                    break
                except Exception as e:  # noqa
                    log("  aviso: mensagem pronta do BUG %s:%s nao saiu em %s: %r" % (canal, pid, rotulo, e))
                    time.sleep(2)
        return rotulo
    raise RuntimeError("; ".join("%s: %r" % (r, e) for r, e in erros) or "sem destino para o alerta de BUG")


def _esc(t):
    return (t or "").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def _trabalhar_bug():
    while True:
        canal, pid, txt = _FILA_BUG.get()
        try:
            dest = _enviar_bug(canal, pid, txt, log=_log_fundo)
            _log_fundo("  BUG avisado em %s: %s:%s" % (dest, canal, pid))
        except Exception as e:  # noqa
            _log_fundo("  aviso: alerta de BUG falhou em %s:%s: %r" % (canal, pid, e))
        finally:
            _FILA_BUG.task_done()


def enfileirar_bugs(posts_por_canal, est, log=print, agora=None):
    """Procura a palavra BUG nos posts novos e avisa no monitora (em segundo plano). Volta na hora."""
    if not destinos_bug():
        return 0
    t = _THREAD_BUG["t"]
    if t is None or not t.is_alive():
        t = threading.Thread(target=_trabalhar_bug, name="alerta_bug", daemon=True)
        t.start()
        _THREAD_BUG["t"] = t
    agora = agora or time.time()
    n = 0
    for canal, posts in (posts_por_canal or {}).items():
        for p in posts:
            pid, txt = p[0], p[1]
            quando = p[2] if len(p) > 2 else None
            if not tem_bug(txt):
                continue
            chave = "bug:%s:%s" % (canal, pid)
            if chave in _VISTOS_BUG or est.ja_fez(chave):
                continue
            _VISTOS_BUG.add(chave)
            est.marcar(chave, "bug_avisado")
            if quando and agora - quando > 3600:          # bug com mais de 1 h já esgotou
                continue
            try:
                _FILA_BUG.put_nowait((canal, pid, txt))
                n += 1
            except queue.Full:
                log("  aviso: fila do alerta de BUG cheia; %s ficou sem aviso" % chave)
    if len(_VISTOS_BUG) > 20000:
        _VISTOS_BUG.clear()
    return n


class BugVigia:
    """28/11: alerta de BUG em TEMPO REAL. Escuta os canais pela sua conta (evento do Telegram) e, na hora que sai
    um post com a palavra BUG, manda o alerta + a mensagem pronta. A leitura dos canais no ciclo continua como
    reserva (canal onde a conta nao esta inscrita nao gera evento); o mesmo post nunca avisa 2x."""

    def __init__(self, client, canais, est, log=print):
        self.c, self.est, self.log = client, est, log
        self.canais = [str(x).lstrip("@") for x in dict.fromkeys(canais or []) if x]
        self._nomes = {c.lower(): c for c in self.canais}
        self._handler = None
        self.avisos = 0

    def tratar(self, canal, pid, txt, quando=None):
        nome = self._nomes.get((canal or "").lower(), canal)
        n = enfileirar_bugs({nome: [(pid, txt, quando)]}, self.est, self.log)
        self.avisos += n
        return n

    async def _evento(self, ev):
        try:
            txt = ev.message.message or ""
            if not tem_bug(txt):
                return
            ch = await ev.get_chat()
            d = getattr(ev.message, "date", None)
            self.tratar(getattr(ch, "username", "") or "", ev.message.id, txt, d.timestamp() if d else None)
        except Exception as e:  # noqa
            self.log("aviso: alerta de BUG (evento): %r" % e)

    def ligar(self):
        if not self.canais or not destinos_bug():
            return False
        import asyncio
        import inspect
        from telethon import events
        ok = []
        for canal in self.canais:         # so os canais que a conta enxerga: um nome ruim nao derruba o alerta dos outros
            try:
                r = self.c.get_input_entity(canal)       # cliente telethon.sync devolve o resultado; o assincrono devolve corrotina
                if inspect.isawaitable(r):
                    self.c.loop.run_until_complete(asyncio.wait_for(r, timeout=20))
                ok.append(canal)
            except Exception as e:  # noqa
                self.log("aviso: alerta de BUG em tempo real: nao enxergo @%s (%r); fica so na leitura do ciclo" % (canal, e))
        if not ok:
            return False
        self._handler = self._evento
        self.c.add_event_handler(self._handler, events.NewMessage(chats=ok))
        self.log("alerta de BUG em tempo real ligado em %d canais (destino: %s)" % (len(ok), destinos_bug()[0][0]))
        return True

    def desligar(self):
        if self._handler:
            try:
                self.c.remove_event_handler(self._handler)
            except Exception:  # noqa
                pass
            self._handler = None
