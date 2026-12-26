"""26/12: anuncio com VARIAS OPCOES (ex.: TV 50/55/65/75/85"). O titulo da loja traz uma opcao (75") mas o
preco do post e de outra (50"). Aqui o robo le as opcoes e o preco de cada uma, para corrigir o nome.
Shopee: abre a pagina no Chrome invisivel do robo e le a API que a propria pagina chama (pdp/get_pc)."""
import json
import re
import sys


def _ids_shopee(url):
    m = re.search(r"-i\.(\d+)\.(\d+)", url) or re.search(r"/product/(\d+)/(\d+)", url)
    return (m.group(1), m.group(2)) if m else (None, None)


def shopee_opcoes(link, espera=25):
    """[(nome_da_opcao, preco_pix_float)] ou [] se nao deu."""
    try:
        from . import lojas_extra as L
    except Exception:  # noqa
        import promo_bot.lojas_extra as L
    import concurrent.futures
    achados = []

    def abrir():
        pg = None
        try:
            pg = L._navegador().new_page(locale="pt-BR", user_agent="Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36")
            def resp(r):
                try:
                    if "/api/v4/pdp/get" in r.url or "/api/v4/item/get" in r.url:
                        achados.append(r.json())
                except Exception:  # noqa
                    pass
            pg.on("response", resp)
            pg.goto(link, wait_until="domcontentloaded", timeout=espera * 1000)
            pg.wait_for_timeout(6000)
            return pg.url, pg.content()
        except Exception as e:  # noqa
            return "erro " + repr(e)[:150], ""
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
        url_final, html = L._NAV["x"].submit(abrir).result(timeout=espera * 3 + 30)
    except Exception as e:  # noqa
        url_final, html = "erro " + repr(e)[:100], ""
    ops = []
    for j in achados:
        d = (j or {}).get("data") or {}
        item = d.get("item") or d
        for m in item.get("models") or []:
            p = m.get("price") or (m.get("price_info") or {}).get("price")
            if p:
                ops.append((m.get("name") or "", float(p) / 100000.0))
    return ops, url_final, html


if __name__ == "__main__":
    for a in sys.argv[1:]:
        ops, u, h = shopee_opcoes(a)
        print(a, "->", u[:150])
        print("  opcoes:", ops)
        print("  html:", len(h), "login" in h.lower(), "captcha" in h.lower(), re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", h))[:300])
