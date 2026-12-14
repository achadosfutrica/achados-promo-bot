package br.com.achadosfutrica.stories;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 1.18 (12/12): cupom do Mercado Livre 100% em segundo plano.
 * Uma página do ML INVISÍVEL (janela transparente do serviço de acessibilidade, que não recebe toque)
 * cola o código e toca em "Adicionar". Não abre o app do ML nem o navegador; você continua no que estava.
 * Login: uma única vez pelo ícone "Entrar no ML" (MlLogin), que usa o mesmo armazenamento de cookies.
 */
public class MlWeb {
    static final long POR_CODIGO = 45000;    // tempo máximo por código
    static final long PASSO = 1500;

    final Context ctx;
    final Handler h = new Handler(Looper.getMainLooper());
    WebView w;
    WindowManager wm;
    final List<String> fila = new ArrayList<>();
    String atual = null;
    long inicio = 0;
    int etapa = 0;            // 0 = achar campo/abrir, 1 = clicou adicionar (esperando resposta)
    long etapaEm = 0;
    int geracao = 0;
    boolean carregou = false;
    boolean diagEnviado = false;

    MlWeb(Context c) { ctx = c; }

    boolean ocupado() { return atual != null || !fila.isEmpty(); }

    /** adiciona os códigos na fila invisível */
    void rodar(List<String> cods) {
        for (String c : cods) if (!fila.contains(c) && !c.equals(atual)) fila.add(c);
        if (atual == null) h.post(this::proximo);
    }

    @SuppressLint("SetJavaScriptEnabled")
    static void configurar(WebView v) {
        WebSettings s = v.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        // aparece para o ML como o Chrome do celular (sem a marca "wv" do WebView)
        s.setUserAgentString(s.getUserAgentString().replace("; wv", "").replace(" Version/4.0", ""));
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(v, true);
    }

    void criar() {
        if (w != null) return;
        w = new WebView(ctx);
        configurar(w);
        w.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) { carregou = true; }
        });
        wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                720, 1400,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = -10000;   // fora da tela
        lp.y = 0;
        lp.alpha = 0f;
        w.setAlpha(0f);
        try { wm.addView(w, lp); } catch (Exception e) { w = null; }
    }

    void destruir() {
        try { if (w != null && wm != null) wm.removeView(w); } catch (Exception ignored) { }
        try { if (w != null) w.destroy(); } catch (Exception ignored) { }
        w = null;
    }

    void proximo() {
        if (fila.isEmpty()) {
            atual = null;
            acordar(false);
            try { CookieManager.getInstance().flush(); } catch (Exception ignored) { }
            h.postDelayed(() -> { if (atual == null) destruir(); }, 3000);
            return;
        }
        atual = fila.remove(0);
        acordar(true);
        criar();
        if (w == null) { terminar(false, "não consegui criar a página invisível"); return; }
        try { w.onResume(); w.resumeTimers(); } catch (Exception ignored) { }   // 1.38: página ativa mesmo com a tela apagada
        inicio = System.currentTimeMillis();
        etapa = 0;
        etapaEm = inicio;
        carregou = false;
        final int g = ++geracao;
        w.loadUrl(MlCupom.URL_ML);
        h.postDelayed(() -> passo(g), 3000);
        // 1.38: vigia. Se a página travar (o passo só continuava quando a página respondia), encerra o código
        // com aviso em vez de ficar parado para sempre ("o celular não respondeu") e recria a página.
        h.postDelayed(() -> { if (g == geracao && atual != null) { travou = true; terminar(false, "a página do ML travou (o celular estava ocupado ou com a tela apagada)"); } }, POR_CODIGO + 10000);
    }

    boolean travou = false;
    android.os.PowerManager.WakeLock wl;

    /** 1.38: mantém o processador acordado só enquanto aplica os cupons (tela apagada) */
    void acordar(boolean sim) {
        try {
            if (sim) {
                if (wl == null) {
                    wl = ((android.os.PowerManager) ctx.getSystemService(Context.POWER_SERVICE)).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "stories:mlcupom");
                    wl.setReferenceCounted(false);
                }
                wl.acquire(5 * 60 * 1000L);
            } else if (wl != null && wl.isHeld()) wl.release();
        } catch (Exception ignored) { }
    }

    /** 1.31: diagnóstico da página do ML (campos, botões e texto) para eu ajustar com dado real */
    static final String JS_DIAG = "(function(){try{var o={u:location.href,t:document.title};"
            + "o.inputs=[].slice.call(document.querySelectorAll('input,textarea')).slice(0,30).map(function(e){var r=e.getBoundingClientRect();return [e.type,e.name,e.id,e.placeholder,e.getAttribute('aria-label'),Math.round(r.top),Math.round(r.width)].join('|');});"
            + "o.botoes=[].slice.call(document.querySelectorAll('button,a,[role=button]')).map(function(e){return (e.innerText||e.getAttribute('aria-label')||'').trim().replace(/\\s+/g,' ').slice(0,50);}).filter(function(x){return x;}).slice(0,60);"
            + "var cp=document.getElementById('textfield-default');if(cp){o.valor=cp.value;var cx=cp;for(var u=0;u<6&&cx.parentElement;u++)cx=cx.parentElement;o.perto=cx.outerHTML.replace(/<svg[\\s\\S]*?<\\/svg>/g,'').slice(0,3000);}"
            + "o.antes=(window.__futB||'').slice(0,1500);o.texto=(document.body&&document.body.innerText||'').slice(0,4000);"
            + "return JSON.stringify(o);}catch(e){return 'erro '+e;}})()";

    void enviarDiag(String cod, boolean ok, String motivo, Runnable depois0) {
        if (w == null) { depois0.run(); return; }
        final boolean[] foi = {false};        // 1.38: se a página não responder em 8 s, segue sem o diagnóstico
        final Runnable depois = () -> { if (!foi[0]) { foi[0] = true; depois0.run(); } };
        h.postDelayed(depois, 8000);
        try {
            w.evaluateJavascript(JS_DIAG, r -> {
                final String corpo = "cod=" + cod + " ok=" + ok + " motivo=" + motivo + "\n" + r;
                new Thread(() -> {
                    java.net.HttpURLConnection c = null;
                    try {
                        c = (java.net.HttpURLConnection) new java.net.URL(Main.BASE + "/diag?n=ml&k=" + MlCupom.K).openConnection();
                        c.setDoOutput(true); c.setRequestMethod("POST"); c.setConnectTimeout(8000); c.setReadTimeout(10000);
                        c.getOutputStream().write(corpo.getBytes("UTF-8"));
                        c.getResponseCode();
                    } catch (Exception ignored) { } finally { if (c != null) c.disconnect(); }
                }).start();
                h.post(depois);
            });
        } catch (Exception e) { depois.run(); }
    }

    void terminar(boolean ok, String motivo) {
        if (travou) {                         // 1.38: página travada -> sem diagnóstico (ele também ficaria preso); recria a página
            travou = false;
            diagEnviado = true;
            destruir();
        }
        if (atual != null && !diagEnviado) {
            diagEnviado = true;
            geracao++;   // para o laço de passos enquanto o diagnóstico sai
            final boolean ok2 = ok; final String m2 = motivo;
            enviarDiag(atual, ok, motivo, () -> { terminar(ok2, m2); });
            return;
        }
        diagEnviado = false;
        String cod = atual;
        geracao++;
        if (cod != null) {
            if (!ok) toast("⚠️ Celular não conseguiu adicionar o cupom " + cod + " no ML");
            MlCupom.informar(cod, ok, motivo);
        }
        atual = null;
        h.postDelayed(this::proximo, 800);
    }

    void toast(String s) { h.post(() -> { try { Toast.makeText(ctx, s, Toast.LENGTH_LONG).show(); } catch (Exception ignored) { } }); }

    void passo(int g) {
        if (g != geracao || atual == null || w == null) return;
        long ag = System.currentTimeMillis();
        if (ag - inicio > POR_CODIGO) { terminar(false, etapa == 0 ? "não achei o campo do cupom" : "sem confirmação do ML"); return; }
        if (!carregou) { h.postDelayed(() -> passo(g), PASSO); return; }
        String js = JS.replace("__COD__", atual).replace("__ETAPA__", String.valueOf(etapa));
        try {
            w.evaluateJavascript(js, r -> {
                if (g != geracao) return;
                String s = r == null ? "" : r.replace("\"", "");
                if (s.equals("ok?")) { terminar(false, "o ML aceitou o código mas não confirmou; confira no app do ML"); return; }
                if (s.startsWith("ok")) { terminar(true, ""); return; }
                if (s.startsWith("erro:")) { terminar(false, s.substring(5)); return; }
                if (s.equals("login")) { terminar(false, "ML pediu login: abra o ícone Entrar no ML"); return; }
                if (s.equals("clicou")) { etapa = 1; etapaEm = System.currentTimeMillis(); }
                if (etapa == 1 && System.currentTimeMillis() - etapaEm > 15000) { terminar(false, "sem confirmação do ML"); return; }
                h.postDelayed(() -> passo(g), PASSO);
            });
        } catch (Exception e) { terminar(false, "erro na página invisível"); }
    }

    /* Roda dentro da página do ML. Devolve: ok | erro:<texto> | login | clicou | esperando */
    /* 1.32 — feito com a página REAL (diagnóstico de 12/12): campo id="textfield-default", aria-label "Inserir código do cupom".
       Só toca em botões DENTRO da caixa do campo (antes tocava em "Ativar" de outros cupons da lista = falso "adicionado").
       Devolve: ok | erro:<texto> | login | clicou | esperando */
    static final String JS = "(function(){try{"
            + "var cod='__COD__',etapa=__ETAPA__;"
            + "var url=location.href.toLowerCase();"
            + "if(url.indexOf('/login')>=0||url.indexOf('/jms/')>=0||url.indexOf('lgz')>=0)return 'login';"
            + "var txt=(document.body&&document.body.innerText||'').toLowerCase();"
            + "function n(t,p){return t.split(p).length-1;}var base=window.__futB||'';"
            + "var oks=['cupom adicionado','adicionado com sucesso','cupom aplicado','cupom salvo','você já tem esse cupom','voce ja tem esse cupom','já tem este cupom','ja tem este cupom','já adicionou','ja adicionou','cupom já foi adicionado','cupom ja foi adicionado'];"
            + "var ers=['inválido','invalido','não existe','nao existe','expirou','expirado','esgotad','não é válido','nao e valido','não está disponível','nao esta disponivel','não foi possível','nao foi possivel','atingiu o limite','não encontramos','nao encontramos','incorreto','não pode','nao pode'];"
            + "if(etapa==1){for(var i=0;i<oks.length;i++)if(n(txt,oks[i])>n(base,oks[i]))return 'ok';"
            + "for(var j=0;j<ers.length;j++){if(n(txt,ers[j])>n(base,ers[j])){var k=txt.lastIndexOf(ers[j]);return 'erro:'+txt.substr(Math.max(0,k-50),110).replace(/\\s+/g,' ');}}"
            + "var cv=document.getElementById('textfield-default');if(cv&&cv.value===''&&window.__futT&&Date.now()-window.__futT>4000)return 'ok?';"
            + "return 'esperando';}"
            + "function vis(e){var r=e.getBoundingClientRect();return r.width>0&&r.height>0&&!e.disabled&&e.getAttribute('aria-disabled')!='true';}"
            + "var campo=document.getElementById('textfield-default');"
            + "if(!campo||!vis(campo)){campo=null;var ins=[].slice.call(document.querySelectorAll('input'));for(var a=0;a<ins.length;a++){var l=((ins[a].placeholder||'')+' '+(ins[a].getAttribute('aria-label')||'')).toLowerCase();if(l.indexOf('código do cupom')>=0||l.indexOf('codigo do cupom')>=0||l.indexOf('inserir código')>=0){if(vis(ins[a])){campo=ins[a];break;}}}}"
            + "if(!campo){var ab=[].slice.call(document.querySelectorAll('button,a,[role=button]'));for(var b=0;b<ab.length;b++){var tb=(ab[b].innerText||'').trim().toLowerCase();if(tb=='inserir código'||tb=='inserir codigo'){ab[b].click();return 'esperando';}}return 'esperando';}"
            + "var set=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set;"
            + "if(campo.value!==cod){campo.focus();set.call(campo,cod);campo.dispatchEvent(new Event('input',{bubbles:true}));campo.dispatchEvent(new Event('change',{bubbles:true}));return 'esperando';}"
            + "var caixa=campo,bt=null;"
            + "for(var up=0;up<6&&caixa.parentElement&&!bt;up++){caixa=caixa.parentElement;var cs=[].slice.call(caixa.querySelectorAll('button,[role=button],input[type=submit]'));"
            + "for(var c=0;c<cs.length;c++){var x=cs[c];var tx=((x.innerText||x.value||x.getAttribute('aria-label')||'')+'').trim().toLowerCase();"
            + "if(!vis(x)||tx.indexOf('ativar')>=0||tx.indexOf('conferir')>=0||tx.indexOf('filtrar')>=0||tx.indexOf('limpar')>=0)continue;bt=x;break;}}"
            + "window.__futB=txt;window.__futT=Date.now();"
            + "if(bt){bt.click();return 'clicou';}"
            + "var ev={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true};campo.dispatchEvent(new KeyboardEvent('keydown',ev));campo.dispatchEvent(new KeyboardEvent('keypress',ev));campo.dispatchEvent(new KeyboardEvent('keyup',ev));"
            + "if(campo.form){if(campo.form.requestSubmit)campo.form.requestSubmit();else campo.form.submit();}"
            + "return 'clicou';"
            + "}catch(err){return 'esperando';}})()";
}
