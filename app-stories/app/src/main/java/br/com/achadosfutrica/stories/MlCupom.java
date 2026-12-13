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
        Postador sv = Postador.eu;
        if (sv == null) { Toast.makeText(a, "Ative o serviço Stories Achados (acessibilidade) para adicionar cupom ML.", Toast.LENGTH_LONG).show(); return; }
        sv.hMl.post(() -> sv.ml().rodar(cods));   // 1.18: em segundo plano, sem abrir o ML
    }

    /** começa a adicionar os códigos (auto = veio da fila do robô, sem toque) */
    static boolean iniciar(Context c, List<String> cods, boolean auto) {
        copiar(c, cods.get(0));
        p(c).edit().putString("fila", android.text.TextUtils.join(",", cods)).putLong("em", System.currentTimeMillis())
                .putInt("etapa", 0).putLong("etapaEm", 0).putBoolean("abriu", false).putBoolean("auto", auto).apply();
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(URL_ML));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { c.startActivity(i); return true; } catch (Exception e) { return false; }
    }

    // ---------- fila do robô (worker) ----------
    static final String FILA = Main.BASE + "/mlq/";
    static final String K = "886b604dc91efece903f5472";

    static String get(String url) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            if (c.getResponseCode() != 200) return null;
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
            return o.toString("UTF-8");
        } catch (Exception e) {
            return null;
        } finally { if (c != null) c.disconnect(); }
    }

    static List<String> pendentes() {
        List<String> l = new ArrayList<>();
        String r = get(FILA + "pend?v=2&k=" + K);
        if (r == null) return l;
        try {
            org.json.JSONArray a = new org.json.JSONArray(r);
            for (int i = 0; i < a.length() && l.size() < 5; i++) {
                String k = a.optString(i).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_-]", "");
                if (k.length() >= 3) l.add(k);
            }
        } catch (Exception ignored) { }
        return l;
    }

    /** 1.36: fila com a loja de cada código: {código, "ml"|"shopee"} */
    static List<String[]> pendentes3() {
        List<String[]> l = new ArrayList<>();
        String r = get(FILA + "pend?v=3&k=" + K);
        if (r == null) return l;
        try {
            org.json.JSONArray a = new org.json.JSONArray(r);
            for (int i = 0; i < a.length() && l.size() < 5; i++) {
                org.json.JSONObject o = a.optJSONObject(i);
                String k = (o == null ? a.optString(i) : o.optString("c")).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_-]", "");
                String lj = o == null ? "ml" : o.optString("l", "ml");
                if (k.length() >= 3) l.add(new String[]{k, "shopee".equals(lj) ? "shopee" : "ml"});
            }
        } catch (Exception ignored) { }
        return l;
    }

    static void informar(String cod, boolean ok, String motivo) {
        new Thread(() -> {
            try {
                get(FILA + "res?k=" + K + "&c=" + java.net.URLEncoder.encode(cod, "UTF-8") + "&ok=" + (ok ? "1" : "0")
                        + "&m=" + java.net.URLEncoder.encode(motivo == null ? "" : motivo, "UTF-8"));
            } catch (Exception ignored) { }
        }).start();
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
