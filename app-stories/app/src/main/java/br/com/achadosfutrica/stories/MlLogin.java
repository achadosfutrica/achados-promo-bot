package br.com.achadosfutrica.stories;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

/**
 * 1.18: ícone "Entrar no ML". Você entra UMA vez na sua conta do Mercado Livre aqui dentro;
 * a página invisível que adiciona os cupons usa esse mesmo login. Para sair, é só voltar.
 */
public class MlLogin extends Activity {
    WebView w;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        w = new WebView(this);
        MlWeb.configurar(w);
        w.setWebViewClient(new WebViewClient());
        setContentView(w);
        w.loadUrl(MlCupom.URL_ML);
        Toast.makeText(this, "Entre na sua conta do ML. Quando aparecer a página de cupons, é só voltar.", Toast.LENGTH_LONG).show();
    }

    @Override protected void onPause() {
        super.onPause();
        try { CookieManager.getInstance().flush(); } catch (Exception ignored) { }
    }

    @Override public void onBackPressed() {
        if (w != null && w.canGoBack() && !String.valueOf(w.getUrl()).contains("/cupons")) { w.goBack(); return; }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        try { if (w != null) w.destroy(); } catch (Exception ignored) { }
        super.onDestroy();
    }
}
