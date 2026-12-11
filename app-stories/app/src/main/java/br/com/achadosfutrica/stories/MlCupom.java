package br.com.achadosfutrica.stories;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 1.16 (11/12): cupom do Mercado Livre.
 * achadosstory://mlcupom/COD1,COD2 -> copia o 1º código, guarda a fila e abre a página de cupons do ML.
 * O serviço Postador (acessibilidade) cola o código e toca em "Adicionar" quando a página abre.
 * Não mexe em nada do Stories: é um caminho separado.
 */
public class MlCupom {
    static final String URL_ML = "https://www.mercadolivre.com.br/cupons?source_page=mperfil";
    static final long VALIDADE = 120000;   // 2 min para concluir cada código

    static SharedPreferences p(Context c) { return c.getSharedPreferences("mlcupom", Context.MODE_PRIVATE); }

    static boolean ehMl(Uri u) {
        return u != null && "achadosstory".equals(u.getScheme()) && "mlcupom".equals(u.getHost());
    }

    static List<String> codigos(Uri u) {
        List<String> l = new ArrayList<>();
        String s = u.getPath() == null ? "" : u.getPath();
        for (String k : s.toUpperCase(Locale.ROOT).split("[/,;\\s]+")) {
            k = k.replaceAll("[^A-Z0-9_-]", "");
            if (k.length() >= 3 && !l.contains(k) && l.size() < 5) l.add(k);
        }
        return l;
    }

    static void abrir(Activity a, Uri u) {
        List<String> cods = codigos(u);
        if (cods.isEmpty()) { Toast.makeText(a, "Cupom ML: nenhum código no link.", Toast.LENGTH_LONG).show(); return; }
        copiar(a, cods.get(0));
        p(a).edit().putString("fila", android.text.TextUtils.join(",", cods)).putLong("em", System.currentTimeMillis())
                .putInt("etapa", 0).putLong("etapaEm", 0).putBoolean("abriu", false).apply();
        Toast.makeText(a, "Cupom " + cods.get(0) + " copiado. Adicionando no Mercado Livre…", Toast.LENGTH_LONG).show();
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(URL_ML));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { a.startActivity(i); } catch (Exception e) {
            Toast.makeText(a, "Não consegui abrir o Mercado Livre. O código está copiado.", Toast.LENGTH_LONG).show();
        }
    }

    static void copiar(Context c, String t) {
        try {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("cupom", t));
        } catch (Exception ignored) { }
    }

    static boolean pacote(String pk) {
        return pk != null && (pk.startsWith("com.mercadolibre") || pk.equals("com.android.chrome")
                || pk.equals("com.sec.android.app.sbrowser") || pk.equals("com.google.android.webview"));
    }
}
