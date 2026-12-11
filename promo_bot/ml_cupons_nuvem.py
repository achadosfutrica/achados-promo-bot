"""Mercado Livre na nuvem (11/12) - PEÇA NOVA, não mexe em nada do promo-bot.

Roda só pelo workflow ml-cupons.yml (GitHub Actions), acionado pelo @AchadosFutricaBot
(Z_ML_Cupons.gs) ou à mão em Actions > ml-cupons > Run workflow.

Modos:
  verificar  -> SÓ LEITURA: abre a página de cupons com a sua sessão, confere se está logado e se acha
                o campo do código. Não adiciona nada. Manda o diagnóstico no Telegram.
  adicionar  -> cola o(s) código(s) em mercadolivre.com.br/cupons e confirma. Se falhar:
                "⚠️ Não consegui adicionar o cupom XXX no ML – motivo".
  link       -> gera o seu link de afiliado no linkbuilder do ML para cada link e manda no Telegram.

NÃO usa a sessão do Telegram (TG_SESSION): duas conexões com a mesma sessão derrubam o promo-bot.
Os avisos saem pelo token do bot (Bot API), que não interfere no webhook do robô.

Secrets usados: ML_COOKIES (JSON exportado do navegador), TG_BOT_TOKEN, TG_CHAT_ADMIN.
"""
import json
import os
import re
import sys
import time
import urllib.parse
import urllib.request

URL_CUPONS = "https://www.mercadolivre.com.br/cupons?source_page=mperfil"
URL_LINKBUILDER = "https://www.mercadolivre.com.br/afiliados/linkbuilder"
UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")

RE_OK = re.compile(r"(cupom (foi )?(adicionado|ativado|aplicado|salvo)|adicionamos|ativamos|pronto|j[aá] (est[aá]|pode usar))", re.I)
RE_JA = re.compile(r"(j[aá] (foi )?(adicionad|ativad|utilizad|usad|tem|possui)|j[aá] est[aá] na sua conta)", re.I)
RE_ERRO = re.compile(r"(inv[aá]lid|n[aã]o (existe|encontr|[eé] v[aá]lid|est[aá] dispon|pode)|expirad|esgotad|encerrad|venceu|"
                     r"limite|indispon|n[aã]o foi poss[ií]vel|tente novamente|ocorreu um erro|n[aã]o se aplica|"
                     r"n[aã]o [eé] poss[ií]vel|n[aã]o atende)", re.I)


def log(m):
    print(time.strftime("%H:%M:%S"), m, flush=True)


def esc(s):
    return str(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def telegram(texto):
    tok, chat = os.environ.get("TG_BOT_TOKEN", "").strip(), os.environ.get("TG_CHAT_ADMIN", "").strip()
    if not tok or not chat:
        log("Telegram não configurado (TG_BOT_TOKEN/TG_CHAT_ADMIN). Mensagem: " + texto)
        return
    dados = urllib.parse.urlencode({"chat_id": chat, "text": texto[:4000], "parse_mode": "HTML",
                                    "disable_web_page_preview": "true"}).encode()
    try:
        urllib.request.urlopen("https://api.telegram.org/bot%s/sendMessage" % tok, dados, timeout=20).read()
    except Exception as e:  # noqa
        log("aviso: Telegram falhou: %s" % e)


def codigos_de(txt):
    out = []
    for k in re.split(r"[\s,;]+", str(txt or "").upper()):
        k = re.sub(r"[^A-Z0-9_\-]", "", k)
        if 3 <= len(k) <= 40 and k not in out:
            out.append(k)
    return out[:10]


# ---------- cookies exportados (Cookie-Editor / EditThisCookie / Playwright) ----------
def cookies_playwright(bruto):
    bruto = (bruto or "").strip()
    if not bruto:
        raise ValueError("secret ML_COOKIES vazio")
    j = json.loads(bruto)
    if isinstance(j, dict) and "cookies" in j:      # storage_state do Playwright
        j = j["cookies"]
    mapa_ss = {"no_restriction": "None", "none": "None", "lax": "Lax", "strict": "Strict", "unspecified": "Lax"}
    out = []
    for c in j:
        dom = c.get("domain") or ""
        if not re.search(r"mercadoli(vre|bre)\.com|mercadopago\.com", dom):
            continue
        x = {"name": c["name"], "value": c["value"], "domain": dom, "path": c.get("path") or "/",
             "secure": bool(c.get("secure", True)), "httpOnly": bool(c.get("httpOnly", False))}
        exp = c.get("expirationDate", c.get("expires"))
        if exp and float(exp) > 0:
            x["expires"] = float(exp)
        ss = mapa_ss.get(str(c.get("sameSite", "")).lower())
        if ss:
            x["sameSite"] = ss
            if ss == "None":
                x["secure"] = True
        out.append(x)
    if not out:
        raise ValueError("ML_COOKIES não tem cookies do mercadolivre.com.br")
    return out


def abrir(pw):
    nav = pw.chromium.launch(headless=True, args=["--disable-blink-features=AutomationControlled"])
    ctx = nav.new_context(user_agent=UA, locale="pt-BR", timezone_id="America/Sao_Paulo",
                          viewport={"width": 1280, "height": 900})
    ctx.add_init_script("Object.defineProperty(navigator,'webdriver',{get:()=>undefined})")
    ctx.add_cookies(cookies_playwright(os.environ.get("ML_COOKIES", "")))
    return nav, ctx


def texto_pagina(page):
    try:
        return re.sub(r"\s+", " ", page.inner_text("body", timeout=5000))
    except Exception:  # noqa
        return ""


def logado(page):
    url = page.url
    if re.search(r"/(jms|login|registration|hub/login)|lgz", url):
        return False
    t = texto_pagina(page)
    if re.search(r"(Entre|Crie a sua conta|Ingresse|Fa[cç]a login|Entrar na sua conta)", t) and not re.search(r"(Meus cupons|Minhas compras|Sair)", t):
        return False
    return True


SEL_INPUT = ["input[placeholder*='ódigo' i]", "input[placeholder*='odigo' i]", "input[placeholder*='cupom' i]",
             "input[name*='code' i]", "input[name*='coupon' i]", "input[id*='code' i]", "input[id*='coupon' i]",
             "input[type='text']", "input:not([type])", "input[type='search']"]
RE_BOTAO_ABRIR = re.compile(r"^(adicionar|inserir|resgatar|ativar)( (um |o )?(novo )?cupom| c[oó]digo)?$", re.I)
RE_BOTAO_OK = re.compile(r"^(adicionar|aplicar|ativar|resgatar|confirmar|salvar|usar|continuar)( cupom)?$", re.I)


def achar_input(page):
    for s in SEL_INPUT:
        loc = page.locator(s)
        try:
            n = loc.count()
        except Exception:  # noqa
            continue
        for i in range(min(n, 5)):
            el = loc.nth(i)
            try:
                if el.is_visible() and el.is_enabled():
                    return el, s
            except Exception:  # noqa
                pass
    return None, ""


def clicar_botao(page, regex):
    for papel in ("button", "link"):
        loc = page.get_by_role(papel, name=regex)
        try:
            for i in range(min(loc.count(), 5)):
                el = loc.nth(i)
                if el.is_visible() and el.is_enabled():
                    el.click(timeout=5000)
                    return True
        except Exception:  # noqa
            pass
    return False


def preparar_campo(page):
    """Abre a página de cupons e deixa o campo do código visível. Devolve (input, diagnostico) ou (None, motivo)."""
    page.goto(URL_CUPONS, wait_until="domcontentloaded", timeout=45000)
    page.wait_for_timeout(3500)
    if not logado(page):
        return None, "sessão do ML expirou ou não está logada (troque o secret ML_COOKIES)"
    el, s = achar_input(page)
    if not el and clicar_botao(page, RE_BOTAO_ABRIR):
        page.wait_for_timeout(2000)
        el, s = achar_input(page)
    if not el:
        botoes = []
        try:
            botoes = [b.strip() for b in page.locator("button").all_inner_texts() if b.strip()][:15]
        except Exception:  # noqa
            pass
        return None, "não achei o campo do código na página (botões vistos: %s)" % ", ".join(botoes)
    return el, "campo achado (%s)" % s


def adicionar(page, codigo):
    el, diag = preparar_campo(page)
    if not el:
        return False, diag
    respostas = []

    def ouvir(resp):
        try:
            if re.search(r"coupon|cupo", resp.url, re.I) and resp.request.method in ("POST", "PUT"):
                corpo = ""
                try:
                    corpo = resp.text()[:400]
                except Exception:  # noqa
                    pass
                respostas.append((resp.status, corpo))
        except Exception:  # noqa
            pass
    page.on("response", ouvir)
    antes = texto_pagina(page)
    el.click()
    el.fill("")
    el.type(codigo, delay=60)
    page.wait_for_timeout(500)
    # o botão de confirmar é o que fica junto do campo (não o "Adicionar cupom" que abre o formulário)
    caixa = el.locator("xpath=ancestor::*[.//button][1]")
    if not (caixa.count() and clicar_botao(caixa.first, RE_BOTAO_OK)):
        el.press("Enter")
    page.wait_for_timeout(5000)
    depois = texto_pagina(page)
    novo = depois.replace(antes, " ") if antes and antes in depois else depois
    for st, corpo in respostas:                       # a resposta da própria API do ML é a mais confiável
        m = re.search(r'"(?:message|error_message|description|title)"\s*:\s*"([^"]{3,200})"', corpo)
        if 200 <= st < 300 and not (m and RE_ERRO.search(m.group(1))):
            return True, "adicionado"
        if st >= 400:
            return False, (m.group(1) if m else "o ML recusou (HTTP %s)" % st)
    if RE_JA.search(novo):
        return True, "já estava na sua conta"
    m = RE_ERRO.search(novo)
    if m:
        ini = max(0, m.start() - 60)
        return False, novo[ini:m.end() + 80].strip()
    if RE_OK.search(novo) or codigo in depois and codigo not in antes:
        return True, "adicionado"
    return False, "não vi confirmação do ML depois de colar o código"


def gerar_link(page, url):
    page.goto(URL_LINKBUILDER, wait_until="domcontentloaded", timeout=45000)
    page.wait_for_timeout(3500)
    if not logado(page):
        return None, "sessão do ML expirou (troque o secret ML_COOKIES)"
    campo = None
    for s in ("textarea", "input[placeholder*='link' i]", "input[placeholder*='URL' i]", "input[type='text']"):
        loc = page.locator(s)
        if loc.count() and loc.first.is_visible():
            campo = loc.first
            break
    if not campo:
        return None, "não achei o campo de link no linkbuilder"
    campo.fill(url)
    if not clicar_botao(page, re.compile(r"^gerar", re.I)):
        return None, "não achei o botão Gerar"
    page.wait_for_timeout(4000)
    m = re.search(r"https://(?:meli\.la|mercadolivre\.com/sec)/[A-Za-z0-9]+", texto_pagina(page))
    if not m:
        for s in ("textarea", "input"):
            for v in page.locator(s).evaluate_all("els => els.map(e => e.value)"):
                mm = re.search(r"https://(?:meli\.la|mercadolivre\.com/sec)/[A-Za-z0-9]+", v or "")
                if mm:
                    return mm.group(0), ""
        return None, "o linkbuilder não devolveu o link"
    return m.group(0), ""


def main():
    modo = (os.environ.get("MODO") or "verificar").strip().lower()
    itens = os.environ.get("ITENS", "")
    from playwright.sync_api import sync_playwright
    try:
        with sync_playwright() as pw:
            nav, ctx = abrir(pw)
            page = ctx.new_page()
            if modo == "verificar":
                el, diag = preparar_campo(page)
                log("verificar: " + diag)
                telegram(("🧪 <b>ML na nuvem – teste só leitura</b>\n" + ("✅ Logado e " if el else "❌ ") + esc(diag) +
                          "\n<i>Nada foi adicionado.</i>"))
                return 0 if el else 1
            if modo == "adicionar":
                cods = codigos_de(itens)
                if not cods:
                    log("nenhum código")
                    return 1
                falhas = 0
                for k in cods:
                    try:
                        ok, motivo = adicionar(page, k)
                    except Exception as e:  # noqa
                        ok, motivo = False, "erro no navegador: %s" % str(e)[:150]
                    log("%s: %s (%s)" % (k, "OK" if ok else "FALHOU", motivo))
                    if ok:
                        telegram("✅ Cupom <code>%s</code> adicionado na sua conta do ML (%s)." % (esc(k), esc(motivo)))
                    else:
                        falhas += 1
                        telegram("⚠️ Não consegui adicionar o cupom <code>%s</code> no ML – %s" % (esc(k), esc(motivo)))
                return 1 if falhas else 0
            if modo == "link":
                urls = re.findall(r"https?://\S+", itens)[:10]
                linhas = []
                for u in urls:
                    try:
                        lk, motivo = gerar_link(page, u)
                    except Exception as e:  # noqa
                        lk, motivo = None, "erro no navegador: %s" % str(e)[:150]
                    linhas.append(("✅ " + esc(lk)) if lk else ("⚠️ " + esc(u) + " – " + esc(motivo)))
                    linhas.append("   <i>de: " + esc(u[:120]) + "</i>")
                telegram("🔗 <b>Seus links de afiliado ML</b>\n" + "\n".join(linhas))
                return 0
            log("modo desconhecido: " + modo)
            return 1
    except Exception as e:  # noqa
        telegram("⚠️ Não consegui rodar o ML na nuvem – %s" % esc(str(e)[:200]))
        log("ERRO: %s" % e)
        return 1


if __name__ == "__main__":
    sys.exit(main())
