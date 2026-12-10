package br.com.achadosfutrica.stories;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Tela do app (ícone): postagem automática em fila. O botão do Telegram continua igual (Main). */
public class Fila extends Activity {

    final Handler ui = new Handler(Looper.getMainLooper());
    TextView tvServico, tvLista, tvStatus;
    EditText etHoras, etLimite;
    CheckBox cbPular;
    final List<String[]> lista = new ArrayList<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        int p = dp(16);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(p, p, p, p);
        l.setBackgroundColor(0xFF140A2E);

        titulo(l, "📲 Stories Achados — postagem automática");
        texto(l, "Posta os stories da fila sozinho: abre a arte, coloca a figurinha de link \"CLIQUE AQUI PARA COMPRAR\" abaixo de \"COMPRE PELO LINK\" e publica em \"Seus stories\".\n\n"
                + "⚠️ Automação é contra os Termos do Instagram. O app usa esperas variadas, pausas e limite por dia, e para no primeiro aviso, mas o risco de bloqueio temporário não é zero.\n\n"
                + "🛑 Para parar a qualquer momento: botão de VOLUME PARA BAIXO, ou \"Parar\" aqui.");

        titulo(l, "1) Permissões (uma vez só)");
        texto(l, "a) Configurações restritas: na tela que abrir, toque nos 3 pontinhos ⋮ (em cima, à direita) → \"Permitir configurações restritas\".");
        botao(l, "Abrir: liberar configurações restritas", v -> abrir(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))));
        texto(l, "b) Acessibilidade → Apps instalados → \"Stories Achados – Postagem automática\" → ligar.");
        botao(l, "Abrir: acessibilidade", v -> abrir(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        tvServico = texto(l, "");

        titulo(l, "2) Fila");
        etHoras = campo(l, "Artes das últimas (horas):", "3");
        etLimite = campo(l, "Limite por dia (stories):", String.valueOf(Postador.prefs(this).getInt("limite", 30)));
        cbPular = new CheckBox(this);
        cbPular.setText("Pular as que já postei pelo automático");
        cbPular.setTextColor(Color.WHITE);
        cbPular.setChecked(true);
        l.addView(cbPular);
        botao(l, "🔄 Buscar artes", v -> buscar());
        tvLista = texto(l, "Toque em \"Buscar artes\".");
        botao(l, "▶️ Iniciar postagem automática", v -> iniciar());
        botao(l, "■ Parar", v -> { if (Postador.eu != null) Postador.eu.parar("Parado por você."); });

        titulo(l, "Situação");
        tvStatus = texto(l, "");

        ScrollView s = new ScrollView(this);
        s.addView(l);
        setContentView(s);
        atualizar();
    }

    void atualizar() {
        boolean on = Postador.eu != null;
        tvServico.setText(on ? "✅ Postagem automática ATIVADA na acessibilidade." : "❌ Acessibilidade ainda desligada (passo 1b).");
        tvServico.setTextColor(on ? 0xFF7CFC9A : 0xFFFF8A8A);
        tvStatus.setText(Postador.status + "\nHoje: " + Postador.feitosHoje(this) + " postados pelo automático.");
        ui.postDelayed(this::atualizar, 1000);
    }

    @Override protected void onDestroy() { ui.removeCallbacksAndMessages(null); super.onDestroy(); }

    void buscar() {
        int horas = num(etHoras, 3, 1, 72);
        tvLista.setText("Buscando…");
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(Main.BASE + "/lista?h=" + horas).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(15000);
                InputStream in = c.getInputStream();
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                JSONArray a = new JSONArray(o.toString("UTF-8"));
                Set<String> ja = Postador.postados(this);
                List<String[]> l = new ArrayList<>();
                int pulados = 0;
                for (int i = 0; i < a.length(); i++) {
                    JSONObject x = a.getJSONObject(i);
                    String id = x.optString("id"), link = x.optString("link");
                    if (id.isEmpty() || link.isEmpty()) continue;
                    if (cbPular.isChecked() && ja.contains(id)) { pulados++; continue; }
                    l.add(new String[]{id, link});
                }
                final int pl = pulados;
                ui.post(() -> {
                    lista.clear();
                    lista.addAll(l);
                    tvLista.setText(l.isEmpty() ? "Nenhuma arte nova nas últimas " + horas + " h" + (pl > 0 ? " (" + pl + " já postadas)." : ".")
                            : l.size() + " artes na fila (de " + l.get(0)[0] + " a " + l.get(l.size() - 1)[0] + ")"
                            + (pl > 0 ? ", " + pl + " já postadas puladas." : "."));
                });
            } catch (Exception e) {
                ui.post(() -> tvLista.setText("Não consegui buscar: " + e.getMessage()));
            }
        }).start();
    }

    void iniciar() {
        if (Postador.eu == null) { tvLista.setText("Ligue a acessibilidade primeiro (passo 1)."); return; }
        if (lista.isEmpty()) { tvLista.setText("Busque as artes primeiro."); return; }
        if (Postador.eu.rodando) { tvLista.setText("Já está rodando."); return; }
        Postador.prefs(this).edit().putInt("limite", num(etLimite, 30, 1, 300)).apply();
        Postador.eu.iniciar(new ArrayList<>(lista));
    }

    // ---------- interface simples ----------
    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    int num(EditText e, int pad, int min, int max) {
        try { return Math.max(min, Math.min(max, Integer.parseInt(e.getText().toString().trim()))); }
        catch (Exception x) { return pad; }
    }

    void abrir(Intent i) { try { startActivity(i); } catch (Exception ignored) { } }

    void titulo(LinearLayout l, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(Color.WHITE);
        t.setTextSize(18);
        t.setPadding(0, dp(14), 0, dp(6));
        t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        l.addView(t);
    }

    TextView texto(LinearLayout l, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(0xFFDDDDEE);
        t.setTextSize(14);
        t.setPadding(0, dp(4), 0, dp(4));
        l.addView(t);
        return t;
    }

    void botao(LinearLayout l, String s, View.OnClickListener c) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(c);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        l.addView(b, lp);
    }

    EditText campo(LinearLayout l, String rotulo, String valor) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = new TextView(this);
        t.setText(rotulo);
        t.setTextColor(Color.WHITE);
        EditText e = new EditText(this);
        e.setText(valor);
        e.setTextColor(Color.WHITE);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setMinWidth(dp(70));
        r.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        r.addView(e);
        l.addView(r);
        return e;
    }
}
