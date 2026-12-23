"""23/12: preço À VISTA (Pix) da Amazon, lido direto na página do produto.

O Divulgador lê na Amazon o preço PARCELADO (ex.: "Total R$ 3.623,13 sem juros") e não o à vista
com desconto Pix (R$ 3.079,66). A regra do Oscar é: na Amazon vale o preço do Pix. Então, antes da
trava de valor, o robô abre a página e pega o preço à vista. Se a Amazon não abrir (captcha/bloqueio),
devolve 0 e o robô segue como antes.
"""
import re
import urllib.request

_UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
       "Chrome/124.0 Safari/537.36")
_PRECO = r"R\$\s*(?:&nbsp;)?\s*([0-9]{1,3}(?:\.[0-9]{3})*|[0-9]+),([0-9]{2})"


def _f(i, c):
    return float(i.replace(".", "") + "." + c)


def _asin(link):
    m = re.search(r"/(?:dp|gp/product|gp/aw/d)/([A-Z0-9]{10})", link or "", re.I)
    return m.group(1).upper() if m else None


def preco_html(html):
    """Preço à vista da página (0 se não achar)."""
    h = html or ""
    # 1) quadro "À vista - com desconto R$ 3.079,66"
    m = re.search(r"[ÀA]\s*vista(?:(?!Parcelado).){0,400}?" + _PRECO, h, re.S | re.I)
    if m:
        return _f(m.group(1), m.group(2))
    # 2) preço principal (priceToPay / corePrice): o que a página mostra em destaque
    for ancora in ("priceToPay", "apex-pricetopay", "corePriceDisplay_desktop", "corePrice_feature_div", "apex_desktop"):
        i = h.find(ancora)
        if i >= 0:
            m = re.search(r'a-offscreen">\s*' + _PRECO, h[i:i + 4000])
            if m:
                return _f(m.group(1), m.group(2))
    return 0.0


def preco_pix(link, timeout=20):
    asin = _asin(link)
    if not asin:
        return 0.0
    req = urllib.request.Request("https://www.amazon.com.br/dp/%s" % asin, headers={
        "User-Agent": _UA, "Accept-Language": "pt-BR,pt;q=0.9", "Accept": "text/html"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            html = r.read().decode("utf-8", "ignore")
    except Exception:  # noqa
        return 0.0
    v = 0.0 if ("captcha" in html.lower() and "priceToPay" not in html) else preco_html(html)
    if not v:
        v = preco_html(_html_navegador(asin))      # a Amazon barra leitura simples: abre no Chrome invisivel
    return v


def _html_navegador(asin, espera=25):
    """Abre a pagina no mesmo Chrome invisivel do robo (lojas_extra) e devolve o HTML ('' se nao deu)."""
    try:
        from . import lojas_extra as L
    except Exception:  # noqa
        import promo_bot.lojas_extra as L
    import concurrent.futures

    def abrir():
        pg = None
        try:
            pg = L._navegador().new_page(user_agent="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                                         "(KHTML, like Gecko) Chrome/131.0 Safari/537.36", locale="pt-BR")
            pg.goto("https://www.amazon.com.br/dp/%s" % asin, wait_until="domcontentloaded", timeout=espera * 1000)
            try:
                pg.wait_for_selector("#corePriceDisplay_desktop_feature_div, #corePrice_feature_div, .priceToPay", timeout=8000)
            except Exception:  # noqa
                pass
            return pg.content()
        except Exception:  # noqa
            return ""
        finally:
            if pg is not None:
                try:
                    pg.close()
                except Exception:  # noqa
                    pass
    try:
        if "x" not in L._NAV:
            import atexit
            L._NAV["x"] = concurrent.futures.ThreadPoolExecutor(max_workers=1)
            atexit.register(L._fechar_navegador)
        return L._NAV["x"].submit(abrir).result(timeout=espera * 3 + 20) or ""
    except Exception:  # noqa
        return ""


if __name__ == "__main__":
    import sys
    for a in sys.argv[1:]:
        print(a, "->", preco_pix(a))
        try:
            req = urllib.request.Request("https://www.amazon.com.br/dp/%s" % _asin(a), headers={
                "User-Agent": _UA, "Accept-Language": "pt-BR,pt;q=0.9", "Accept": "text/html"})
            with urllib.request.urlopen(req, timeout=20) as r:
                h = r.read().decode("utf-8", "ignore")
                print("  diag: http", r.status, "tam", len(h), "captcha", "captcha" in h.lower(),
                      "priceToPay", "priceToPay" in h, "vista", len(re.findall(r"[ÀA]\s*vista", h)))
                for m in list(re.finditer(r"[ÀA]\s*vista", h))[:3]:
                    print("  trecho:", re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", h[m.start():m.start() + 600]))[:200])
        except Exception as e:  # noqa
            print("  diag: erro", repr(e)[:200])
        h = _html_navegador(_asin(a))
        print("  navegador: tam", len(h), "captcha", "captcha" in h.lower(), "priceToPay", "priceToPay" in h, "preco", preco_html(h))
        for pat in (r"vista", r"priceToPay", r"corePriceDisplay_desktop", r"Parcelado", r"3\.079", r"3\.623"):
            for m in list(re.finditer(pat, h, re.I))[:3]:
                print("  [%s] %d:" % (pat, m.start()), re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " | ", h[max(0, m.start() - 150):m.start() + 500]))[:330])
