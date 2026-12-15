"""13/12: botões do @AchadosFutricaDicasBot (bot de DICAS DE POSTAGEM).

1) "🚀 Criar promoção" em cada dica: o robô relê o post do canal e passa pelas MESMAS conferências de
   sempre antes de gerar -- preço da loja igual ao do post (VALOR NAO BATE), produto esgotado na loja,
   cupom já avisado como esgotado, cupom desconhecido do Divulgador -- e manda para um dos bots do
   rodízio do Divulgador. A resposta (criada / por que não criou) volta na própria dica.
2) Passar as dicas para outra pessoa por um tempo (igual ao /cupompara do @AchadosFutricaBot):
   /passardicas -> escolhe a pessoa (quem já deu /start no bot de dicas) -> escolhe as horas.
   Ou digitado: /passardicas Maria 90 minutos. Volta com /voltardicas (ou quando o tempo acaba).
   Durante o repasse as dicas vão SÓ para a pessoa (com o botão), não para você.

Lido a cada minuto (de dia) pelo painel_agora do main.py, sempre na linha principal (o Driver do
Divulgador não pode ser usado por duas linhas ao mesmo tempo).
"""
import json
import os
import re
import time
import urllib.request
from datetime import datetime, timedelta, timezone

BRT = timezone(timedelta(hours=-3))
HORAS = [1, 2, 3, 6, 12, 24]
_REP = {"d": None}
_DIAG = {}          # cópia do repasse para a linha que envia as dicas (precos_meus._trabalhar)


def _tok():
    return os.environ.get("BOT_DICAS_TOKEN", "")


def admin():
    return os.environ.get("CHAT_DICAS_ID", "") or os.environ.get("CHAT_MONITOR_ID", "")


def _api(metodo, dados, timeout=25):
    req = urllib.request.Request("https://api.telegram.org/bot%s/%s" % (_tok(), metodo),
                                 data=json.dumps(dados).encode(), headers={"Content-Type": "application/json"},
                                 method="POST")
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode() or "{}")


def _esc(t):
    return (t or "").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def enviar(chat, texto, teclado=None, responder_a=None):
    d = {"chat_id": chat, "text": texto, "parse_mode": "HTML", "disable_web_page_preview": True}
    if teclado:
        d["reply_markup"] = {"inline_keyboard": teclado}
    if responder_a:
        d["reply_to_message_id"] = responder_a
        d["allow_sending_without_reply"] = True
    try:
        return _api("sendMessage", d)
    except Exception:  # noqa
        return {}


def teclado_dica(canal, pid):
    """Botão que vai em cada dica. callback_data <= 64 bytes (nome de canal tem no máximo 32)."""
    cb = "cp|%s|%s" % (canal, pid)
    if len(cb.encode()) > 64 or not re.match(r"^[A-Za-z0-9_]+$", str(canal)):
        return None
    return [[{"text": "🚀 Criar promoção", "callback_data": cb}]]


def _hora(ts):
    return datetime.fromtimestamp(ts, BRT).strftime("%d/%m %H:%M")


# ------------------------------------------------------------------ repasse
def repasse_chat():
    """Chat que recebe as dicas agora (a pessoa do repasse, se estiver no prazo; senão você)."""
    d = _REP["d"]
    if d and float(d.get("ate") or 0) > time.time():
        return str(d["chat"])
    return admin()


def _rep_ler(est):
    d = est.d.get("dicas_repasse")
    _REP["d"] = d
    return d


def _rep_encerrar(est, motivo):
    d = est.d.pop("dicas_repasse", None)
    _REP["d"] = None
    if not d:
        return False
    enviar(admin(), "↩️ <b>As dicas voltaram para você</b> (%s).\n<i>Antes iam para %s.</i>" % (_esc(motivo), _esc(d.get("nome") or "outra pessoa")))
    enviar(d["chat"], "📴 O período em que você recebia as dicas de postagem terminou. Obrigado!")
    return True


def _rep_iniciar(est, chat, nome, minutos):
    ate = time.time() + minutos * 60
    est.d["dicas_repasse"] = {"chat": str(chat), "nome": nome, "ate": ate}
    _REP["d"] = est.d["dicas_repasse"]
    enviar(chat, "📥 <b>Você vai receber as dicas de postagem</b> até <b>%s</b>.\nEm cada dica, toque em <b>🚀 Criar promoção</b> para o robô conferir e gerar." % _hora(ate))
    return ate


def _tempo_txt(minutos):
    if minutos % 60 == 0:
        h = minutos // 60
        return "%d hora%s" % (h, "" if h == 1 else "s")
    return "%d minutos" % minutos


def _pessoas(est):
    adm = admin()
    return [(c, n) for c, n in (est.d.get("dicas_pessoas") or {}).items() if str(c) != str(adm)]


def _menu_repasse(est):
    d = _rep_ler(est)
    L = ["📤 <b>DICAS PARA OUTRA PESSOA</b>", ""]
    if d and float(d.get("ate") or 0) > time.time():
        L += ["Agora as dicas estão indo para <b>%s</b> até <b>%s</b>." % (_esc(d.get("nome")), _hora(d["ate"])),
              "Para voltar para você: /voltardicas", ""]
    else:
        L += ["As dicas estão vindo só para você.", ""]
    ps = _pessoas(est)
    if not ps:
        L.append("<i>Ninguém disponível ainda: a pessoa precisa abrir @AchadosFutricaDicasBot e tocar em Iniciar (/start). Depois rode /passardicas de novo.</i>")
        enviar(admin(), "\n".join(L))
        return
    L += ["<b>Escolha quem vai receber:</b>", "<i>A pessoa recebe as dicas com o botão 🚀 Criar promoção. Só ela, não você.</i>",
          "", "Ou digite: <code>/passardicas Nome 90 minutos</code>"]
    linhas, linha = [], []
    for c, n in ps[:20]:
        linha.append({"text": "👤 " + n[:18], "callback_data": "rd|u|%s" % c})
        if len(linha) == 2:
            linhas.append(linha)
            linha = []
    if linha:
        linhas.append(linha)
    if d:
        linhas.append([{"text": "↩️ Voltar para mim", "callback_data": "rd|v"}])
    enviar(admin(), "\n".join(L), linhas)


def _minutos(txt):
    """'90 minutos', '2h', '3 horas', '1 dia' -> minutos (ou None)."""
    t = txt.lower()
    m = re.search(r"(\d+(?:[.,]\d+)?)\s*(min|minuto|minutos|m\b|h|hr|hora|horas|d|dia|dias)", t)
    if not m:
        return None
    v = float(m.group(1).replace(",", "."))
    u = m.group(2)
    if u.startswith("d"):
        return int(v * 1440)
    if u.startswith("h"):
        return int(v * 60)
    return int(v)


def _passar_digitado(est, args):
    mins = _minutos(args)
    nome_q = re.sub(r"\d+(?:[.,]\d+)?\s*(min\w*|m\b|h\w*|d\w*)", "", args.lower()).strip()
    if not mins or not nome_q:
        _menu_repasse(est)
        return
    if mins < 5 or mins > 10080:
        enviar(admin(), "⚠️ O tempo precisa ficar entre <b>5 minutos</b> e <b>7 dias</b>.")
        return
    acha = [(c, n) for c, n in _pessoas(est) if nome_q in n.lower()]
    if len(acha) != 1:
        enviar(admin(), "❌ %s <b>%s</b>. Veja as pessoas com /passardicas." % (
            "Achei mais de uma pessoa com" if acha else "Não achei ninguém com o nome", _esc(nome_q)))
        return
    c, n = acha[0]
    ate = _rep_iniciar(est, c, n, mins)
    enviar(admin(), "✅ <b>Pronto!</b> Por <b>%s</b> (até %s) as dicas vão para <b>%s</b>.\n\nPara voltar antes: /voltardicas" % (_tempo_txt(mins), _hora(ate), _esc(n)))


# ------------------------------------------------------------------ leitura dos botões e comandos
def atender(est, log, criar):
    """Lê o que chegou no bot de dicas. criar(canal, pid) -> (ok: bool, texto: str)."""
    if not _tok() or not admin():
        return
    d = _rep_ler(est)
    if d and float(d.get("ate") or 0) <= time.time():
        _rep_encerrar(est, "o tempo acabou")
    # 15/12: diagnóstico (o botão não respondia): quem mais está lendo este bot? fica no estado.json
    if not _DIAG.get("feito"):
        _DIAG["feito"] = True
        try:
            wh = (_api("getWebhookInfo", {}) or {}).get("result") or {}
            me = (_api("getMe", {}) or {}).get("result") or {}
            est.d["dicas_diag"] = {"t": int(time.time()), "bot": me.get("username"), "webhook": wh.get("url", ""),
                                   "pendentes": wh.get("pending_update_count"), "erro_webhook": wh.get("last_error_message", ""),
                                   "offset": est.d.get("dicas_offset"), "lidos": 0}
            log("bot de dicas: @%s webhook=%r pendentes=%s" % (me.get("username"), wh.get("url", ""), wh.get("pending_update_count")))
        except Exception as e:  # noqa
            log("aviso: diag do bot de dicas: %r" % e)
    try:
        r = _api("getUpdates", {"offset": int(est.d.get("dicas_offset") or 0), "timeout": 0, "limit": 30,
                                "allowed_updates": ["message", "callback_query"]})
        if r.get("result"):
            dg = est.d.setdefault("dicas_diag", {})
            dg["lidos"] = int(dg.get("lidos") or 0) + len(r["result"])
            dg["ult_lido"] = int(time.time())
    except Exception as e:  # noqa
        if "409" in str(e):                  # tinha webhook: tira (o bot de dicas nunca usou webhook)
            try:
                _api("deleteWebhook", {"drop_pending_updates": False})
            except Exception:  # noqa
                pass
        log("aviso: bot de dicas (getUpdates): %r" % e)
        return
    for u in r.get("result") or []:
        est.d["dicas_offset"] = int(u["update_id"]) + 1      # marca antes: um erro nunca repete o clique
        try:
            if u.get("callback_query"):
                _clique(est, log, criar, u["callback_query"])
            elif u.get("message"):
                _mensagem(est, u["message"])
        except Exception as e:  # noqa
            log("aviso: bot de dicas: %r" % e)


def _mensagem(est, m):
    chat = str((m.get("chat") or {}).get("id") or "")
    if (m.get("chat") or {}).get("type") != "private" or not chat:
        return
    tx = (m.get("text") or "").strip()
    fr = m.get("from") or {}
    nome = (fr.get("first_name") or "") + ((" " + fr["last_name"]) if fr.get("last_name") else "")
    nome = nome.strip() or ("@" + fr["username"] if fr.get("username") else chat)
    pessoas = est.d.setdefault("dicas_pessoas", {})
    if chat != str(admin()) and pessoas.get(chat) != nome:
        novo = chat not in pessoas
        pessoas[chat] = nome[:40]
        if novo:
            enviar(admin(), "👤 <b>%s</b> abriu o bot de dicas. Já pode receber as dicas por um tempo: /passardicas" % _esc(nome))
    cmd = re.match(r"^/([a-z_]+)(?:@\w+)?\s*(.*)$", tx, re.I | re.S)
    c = cmd.group(1).lower() if cmd else ""
    args = cmd.group(2).strip() if cmd else ""
    if chat != str(admin()):
        if c == "start":
            enviar(chat, "👋 Oi, %s! Quando o Oscar passar as dicas de postagem para você, elas chegam aqui com o botão <b>🚀 Criar promoção</b>." % _esc(nome.split()[0]))
        return
    if c in ("passardicas", "dicaspara", "passardica"):
        if args:
            _passar_digitado(est, args)
        else:
            _menu_repasse(est)
    elif c in ("voltardicas", "voltardica") or re.match(r"^voltar dicas?$", tx.lower()):
        if not _rep_encerrar(est, "você pediu"):
            enviar(admin(), "ℹ️ As dicas já estão vindo só para você.")
    elif c in ("start", "ajuda", "help"):
        enviar(admin(), "💡 <b>Bot de dicas</b>\n\n• Em cada dica: <b>🚀 Criar promoção</b> confere preço, cupom e estoque e manda para um robô do rodízio.\n• /passardicas — dicas para outra pessoa por um tempo\n• /passardicas Maria 90 minutos — pelo tempo que você digitar\n• /voltardicas — dicas voltam para você")


def _responder_cb(cb, texto, alerta=False):
    try:
        _api("answerCallbackQuery", {"callback_query_id": cb["id"], "text": texto[:190], "show_alert": alerta})
    except Exception:  # noqa
        pass


def _trocar_teclado(msg, teclado):
    try:
        _api("editMessageReplyMarkup", {"chat_id": msg["chat"]["id"], "message_id": msg["message_id"],
                                        "reply_markup": {"inline_keyboard": teclado or []}})
    except Exception:  # noqa
        pass


def _clique(est, log, criar, cb):
    chat = str(((cb.get("message") or {}).get("chat") or {}).get("id") or (cb.get("from") or {}).get("id") or "")
    partes = str(cb.get("data") or "").split("|")
    msg = cb.get("message") or {}
    rep = _rep_ler(est)
    rep_ok = bool(rep and float(rep.get("ate") or 0) > time.time() and str(rep.get("chat")) == chat)
    if partes[0] == "rd":
        if chat != str(admin()):
            _responder_cb(cb, "Sem permissão", True)
            return
        if partes[1:2] == ["v"]:
            _responder_cb(cb, "Voltando")
            if not _rep_encerrar(est, "você pediu"):
                enviar(admin(), "ℹ️ As dicas já estão vindo só para você.")
            _trocar_teclado(msg, None)
            return
        if partes[1:2] == ["x"]:
            _responder_cb(cb, "Cancelado")
            _trocar_teclado(msg, None)
            return
        pessoa = dict(_pessoas(est)).get(partes[2] if len(partes) > 2 else "")
        if not pessoa:
            _responder_cb(cb, "Pessoa não encontrada", True)
            return
        if partes[1] == "u":
            linhas, linha = [], []
            for h in HORAS:
                linha.append({"text": "%d hora%s" % (h, "" if h == 1 else "s"), "callback_data": "rd|d|%s|%d" % (partes[2], h)})
                if len(linha) == 3:
                    linhas.append(linha)
                    linha = []
            linhas.append([{"text": "✖ Cancelar", "callback_data": "rd|x"}])
            _responder_cb(cb, pessoa)
            enviar(admin(), "📤 <b>Por quanto tempo</b> as dicas vão para <b>%s</b>?\n<i>Ou digite: <code>/passardicas %s 90 minutos</code></i>" % (_esc(pessoa), _esc(pessoa.split()[0])), linhas)
            return
        if partes[1] == "d":
            try:
                h = int(partes[3])
            except Exception:  # noqa
                h = 0
            if h not in HORAS:
                _responder_cb(cb, "Tempo inválido", True)
                return
            ate = _rep_iniciar(est, partes[2], pessoa, h * 60)
            _responder_cb(cb, "Pronto")
            _trocar_teclado(msg, None)
            enviar(admin(), "✅ <b>Pronto!</b> Por <b>%s</b> (até %s) as dicas vão para <b>%s</b>, com o botão 🚀 Criar promoção.\n\nPara voltar antes: /voltardicas" % (_tempo_txt(h * 60), _hora(ate), _esc(pessoa)))
            return
        _responder_cb(cb, "Botão inválido", True)
        return
    if partes[:2] == ["cp", "x"]:
        _responder_cb(cb, "Já foi conferida.")
        return
    if partes[0] != "cp" or len(partes) != 3 or not partes[2].isdigit():
        _responder_cb(cb, "Botão antigo", True)
        return
    if chat != str(admin()) and not rep_ok:
        _responder_cb(cb, "O seu período de dicas terminou.", True)
        return
    canal, pid = partes[1], partes[2]
    feitas = est.d.setdefault("dicas_criadas", {})
    chave = "%s:%s" % (canal, pid)
    if chave in feitas and feitas[chave].get("ok"):
        _responder_cb(cb, "Essa promoção já foi criada.", True)
        return
    _responder_cb(cb, "Conferindo preço, cupom e estoque…")
    _trocar_teclado(msg, [[{"text": "⏳ Conferindo e criando…", "callback_data": "cp|x|0"}]])
    quem = (cb.get("from") or {}).get("first_name") or ""
    log("dicas: %s tocou em Criar promoção (%s)" % (quem or chat, chave))
    try:
        ok, texto = criar(canal, int(pid))
    except Exception as e:  # noqa
        ok, texto = False, "⚠️ Não consegui criar: %s" % _esc(str(e)[:300])
    feitas[chave] = {"ok": ok, "t": int(time.time())}
    if len(feitas) > 500:
        for k, _ in sorted(feitas.items(), key=lambda x: x[1]["t"])[:100]:
            del feitas[k]
    if ok:
        _trocar_teclado(msg, [[{"text": "✅ Promoção criada", "callback_data": "cp|x|0"}]])
    else:
        _trocar_teclado(msg, [[{"text": "🔁 Tentar de novo", "callback_data": cb.get("data")}]])
    enviar(chat, texto, responder_a=msg.get("message_id"))
    if chat != str(admin()):                  # você fica sabendo o que a outra pessoa criou
        enviar(admin(), "ℹ️ <b>%s</b> tocou em Criar promoção:\n%s" % (_esc(quem or "Outra pessoa"), texto))
