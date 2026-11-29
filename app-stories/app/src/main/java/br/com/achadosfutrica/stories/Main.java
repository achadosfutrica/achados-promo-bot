package br.com.achadosfutrica.stories;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

/**
 * Stories Achados: recebe o link do botão "📲 Postar no Stories" do Telegram,
 * copia o link da promoção e abre o Instagram direto no Stories com a arte.
 */
public class Main extends Activity {
    static final String BASE = "https://stories-achados.oscarcarvalho47.workers.dev";
    static final String IG = "com.instagram.android";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String id = pegarId(getIntent() != null ? getIntent().getData() : null);
        if (id == null) {
            aviso("Pronto! Ative \"Abrir links compatíveis\" e depois toque em 📲 Postar no Stories no Telegram.");
            try {
                if (Build.VERSION.SDK_INT >= 31) {
                    startActivity(new Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:" + getPackageName())));
                } else {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                }
            } catch (Exception ignored) { }
            finish();
            return;
        }
        final String fid = id;
        new Thread(() -> {
            try {
                // 1 pedido só: arte + link (cabeçalho x-link)
                HttpURLConnection c = (HttpURLConnection) new URL(BASE + "/i/" + fid).openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(15000);
                int code = c.getResponseCode();
                if (code != 200) throw new Exception("HTTP " + code);
                String link = c.getHeaderField("x-link");
                link = link == null ? "" : java.net.URLDecoder.decode(link, "UTF-8");
                String tipo = c.getContentType() != null && c.getContentType().contains("jpeg") ? "image/jpeg" : "image/png";
                File f = new File(getCacheDir(), tipo.equals("image/jpeg") ? "story.jpg" : "story.png");
                InputStream in = c.getInputStream();
                FileOutputStream o = new FileOutputStream(f);
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                o.close();
                in.close();
                final String l = link;
                runOnUiThread(() -> abrir(f, l, "", tipo));
            } catch (Exception e) {
                final String msg = e.getMessage();
                runOnUiThread(() -> { aviso("Não consegui baixar a arte: " + msg); finish(); });
            }
        }).start();
    }

    static String pegarId(Uri u) {
        if (u == null) return null;
        List<String> seg = u.getPathSegments();
        String id = null;
        if ("achadosstory".equals(u.getScheme())) {
            id = (u.getHost() != null && !u.getHost().isEmpty() && !"s".equals(u.getHost())) ? u.getHost()
                    : (seg.isEmpty() ? null : seg.get(seg.size() - 1));
        } else if (seg.size() >= 2 && "s".equals(seg.get(0))) {
            id = seg.get(1);
        }
        return (id != null && id.matches("[A-Za-z0-9_-]{1,40}")) ? id : null;
    }

    static byte[] baixar(String s) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(s).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        int code = c.getResponseCode();
        if (code != 200) throw new Exception("HTTP " + code);
        InputStream in = c.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toByteArray();
    }

    void abrir(File f, String link, String fb, String tipo) {
        try {
            if (link != null && !link.isEmpty()) {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("link", link));
            }
            Uri uri = FileProvider.getUriForFile(this, "br.com.achadosfutrica.stories.files", f);
            grantUriPermission(IG, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            boolean foi = false;
            // 1) a mesma tela que o "Compartilhar -> Instagram -> Stories" abre (não precisa de código da Meta)
            try {
                Intent s1 = new Intent(Intent.ACTION_SEND);
                s1.setType(tipo);
                s1.putExtra(Intent.EXTRA_STREAM, uri);
                s1.setClipData(ClipData.newRawUri("arte", uri));
                s1.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                s1.setClassName(IG, "com.instagram.share.handleractivity.StoryShareHandlerActivity");
                startActivity(s1);
                foi = true;
            } catch (Exception ignored) { }
            // 2) caminho oficial do Instagram (ADD_TO_STORY)
            if (!foi) {
                Intent i = new Intent("com.instagram.share.ADD_TO_STORY");
                i.setDataAndType(uri, tipo);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                i.setPackage(IG);
                if (fb != null && !fb.isEmpty()) i.putExtra("source_application", fb);
                if (link != null && !link.isEmpty()) i.putExtra("content_url", link);
                startActivity(i);
            }
            aviso("Link copiado ✅  Figurinha Link → colar");
        } catch (Exception e) {
            aviso("O Instagram não abriu: " + e.getMessage());
        }
        finish();
    }

    void aviso(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show();
    }
}
