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
    if "captcha" in html.lower()[:20000] and "priceToPay" not in html:
        return 0.0
    return preco_html(html)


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
