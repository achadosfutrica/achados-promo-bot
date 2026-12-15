"""13/12: botão "🚀 Criar promoção" nos avisos "Cadastro pode ter achado" do @Achadosfutricamonitorabot.

Os toques nos botões desse bot são lidos pelo Apps Script; por isso aqui o botão é de LINK: abre uma página
do worker stories-achados que só anota o pedido (canal + post). A cada minuto o robô de promoções busca os
pedidos e faz exatamente o mesmo que o botão do bot de dicas: relê o post e passa pelas conferências de
sempre (preço da loja, esgotado, cupom esgotado/desconhecido) antes de mandar para um robô do rodízio.
A resposta volta no próprio aviso (pelo token do monitora; não mexe nos botões que o Apps Script lê).
"""
import json
import os
import time
import urllib.request

BASE = "https://stories-achados.oscarcarvalho47.workers.dev"
K = "886b604dc91efece903f5472"


def _tg(token, metodo, dados):
    req = urllib.request.Request("https://api.telegram.org/bot%s/%s" % (token, metodo), data=json.dumps(dados).encode(),
                                 headers={"Content-Type": "application/json"}, method="POST")
    with urllib.request.urlopen(req, timeout=20) as r:
        return json.loads(r.read().decode() or "{}")


def _url(canal, pid, mid):
    return "%s/cp?k=%s&c=%s&p=%s&m=%s" % (BASE, K, canal, pid, mid)


def colocar_botao(token, chat, mid, canal, pid, texto="🚀 Criar promoção"):
    try:
        _tg(token, "editMessageReplyMarkup", {"chat_id": chat, "message_id": mid,
                                              "reply_markup": {"inline_keyboard": [[{"text": texto, "url": _url(canal, pid, mid)}]]}})
    except Exception:  # noqa
        pass


def atender(est, log, criar):
    token, chat = os.environ.get("BOT_MONITOR_TOKEN", ""), os.environ.get("CHAT_MONITOR_ID", "")
    if not token or not chat:
        return
    try:
        # 15/12: o Cloudflare recusava (403) o "Python-urllib" padrão -> a fila do botão nunca era lida
        rq = urllib.request.Request(BASE + "/cp/pend?k=" + K, headers={"User-Agent": "Mozilla/5.0 (achados-promo-bot)"})
        with urllib.request.urlopen(rq, timeout=15) as r:
            pend = json.loads(r.read().decode() or "[]")
    except Exception as e:  # noqa
        log("aviso: fila do Criar promocao (monitora): %r" % e)
        return
    feitas = est.d.setdefault("dicas_criadas", {})            # mesma lista do bot de dicas: nunca cria 2x
    for x in pend:
        canal, pid, mid = str(x.get("canal") or ""), int(x.get("pid") or 0), int(x.get("m") or 0)
        if not canal or not pid:
            continue
        chave = "%s:%s" % (canal, pid)
        if (feitas.get(chave) or {}).get("ok"):
            ok, texto = True, "ℹ️ Essa promoção já foi criada."
        else:
            log("monitora: Criar promocao pedido (%s)" % chave)
            try:
                ok, texto = criar(canal, pid)
            except Exception as e:  # noqa
                ok, texto = False, "⚠️ Não consegui criar: %s" % str(e)[:300]
            feitas[chave] = {"ok": ok, "t": int(time.time())}
        try:
            d = {"chat_id": chat, "text": texto, "parse_mode": "HTML", "disable_web_page_preview": True}
            if mid:
                d["reply_to_message_id"] = mid
                d["allow_sending_without_reply"] = True
            _tg(token, "sendMessage", d)
        except Exception as e:  # noqa
            log("aviso: resposta do Criar promocao (monitora): %r" % e)
        if mid:
            if ok:
                try:
                    _tg(token, "editMessageReplyMarkup", {"chat_id": chat, "message_id": mid, "reply_markup": {"inline_keyboard": []}})
                except Exception:  # noqa
                    pass
            else:
                colocar_botao(token, chat, mid, canal, pid, "🔁 Tentar de novo")
