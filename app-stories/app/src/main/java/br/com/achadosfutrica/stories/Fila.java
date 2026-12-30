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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Tela do app (ícone): postagem automática em fila. O botão do Telegram continua igual (Main). */
public class Fila extends Activity {

    final Handler ui = new Handler(Looper.getMainLooper());
    TextView tvServico, tvLista, tvStatus;
    EditText etLimite, etDesde;
    LinearLayout caixaLista;
    /** itens do dia: {id, link, n, nome, valor, postado} */
    final List<String[]> lista = new ArrayList<>();
    final List<CheckBox> marcas = new ArrayList<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        pedirSemEconomia();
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

        titulo(l, "2) Lista de hoje (00:00 às 23:59)");
        texto(l, "Marque quais templates postar. Ela posta só as marcadas, na ordem do Nº. ✅ = já postada hoje pelo automático.");
        etLimite = campo(l, "Limite por dia (stories):", String.valueOf(Postador.prefs(this).getInt("limite", 30)));
        botao(l, "🔄 Atualizar lista de hoje", v -> buscar());
        LinearLayout linha = new LinearLayout(this);
        botaoEm(linha, "Marcar todas", v -> marcar(-1));
        botaoEm(linha, "Desmarcar", v -> { for (CheckBox c : marcas) c.setChecked(false); contar(); });
        l.addView(linha);
        etDesde = campo(l, "Mostrar a partir do Nº:", "");
        botao(l, "Mostrar do Nº em diante", v -> mostrarDesde(num(etDesde, 1, 1, 9999)));
        tvLista = texto(l, "Carregando…");
        caixaLista = new LinearLayout(this);
        caixaLista.setOrientation(LinearLayout.VERTICAL);
        l.addView(caixaLista);
        botao(l, "▶️ Postar as marcadas", v -> iniciar());
        botao(l, "■ Parar", v -> { if (Postador.eu != null) Postador.eu.parar("Parado por você."); });

        titulo(l, "Situação");
        tvStatus = texto(l, "");

        ScrollView s = new ScrollView(this);
        s.addView(l);
        setContentView(s);
        atualizar();
        buscar();
    }

    void atualizar() {
        boolean on = Postador.eu != null;
        tvServico.setText(on ? "✅ Postagem automática ATIVADA na acessibilidade." : "❌ Acessibilidade ainda desligada (passo 1b).");
        tvServico.setTextColor(on ? 0xFF7CFC9A : 0xFFFF8A8A);
        tvStatus.setText(Postador.status + "\nHoje: " + Postador.feitosHoje(this) + " postados pelo automático." + resumo());
        ui.postDelayed(this::atualizar, 1000);
    }

    // ---------- 1.43: quais foram postadas, onde parou e quais faltam ----------
    String resumoTxt = "", resumoChave = "";

    String resumo() {
        try {
            if (lista.isEmpty() || lista.size() != marcas.size()) return "";
            android.content.SharedPreferences sp = Postador.prefs(this);
            Set<String> ja = Postador.postados(this), lk = Postador.linksHoje(this);
            String parou = Postador.hoje().equals(sp.getString("parou_dia", "")) ? sp.getString("parou_id", "") : "";
            StringBuilder mk = new StringBuilder();
            for (CheckBox c : marcas) mk.append(c.isChecked() ? '1' : '0');
            String chave = lista.size() + "|" + ja.size() + "|" + lk.size() + "|" + parou + "|" + mk;
            if (chave.equals(resumoChave)) return resumoTxt;
            List<String> feitas = new ArrayList<>(), faltam = new ArrayList<>();
            String nParou = "";
            for (int i = 0; i < lista.size(); i++) {
                String[] it = lista.get(i);
                CheckBox cb = marcas.get(i);
                String nome = it[2].isEmpty() ? it[0] : it[2];
                if (ja.contains(it[0]) || "1".equals(it[5])) {
                    feitas.add(nome);
                    if (cb.isChecked()) cb.setChecked(false);   // já saiu: desmarca
                    if (cb.getText().toString().indexOf('✅') < 0) { cb.setText(marcaPostada(it[0], true) + cb.getText()); cb.setTextColor(0xFFFFFFFF); }
                } else if (lk.contains(Postador.chaveLink(it[1]))) {   // mesmo produto já saiu hoje em outra arte: o robô pula
                    if (cb.isChecked()) cb.setChecked(false);
                    if (cb.getText().toString().indexOf('✅') < 0) cb.setText(marcaPostada(it[0], false) + cb.getText());
                } else {
                    if (cb.isChecked()) faltam.add(nome);
                    if (it[0].equals(parou)) nParou = nome;
                }
            }
            resumoTxt = montarResumo(feitas, nParou, faltam);
            contar();
            mk.setLength(0);
            for (CheckBox c : marcas) mk.append(c.isChecked() ? '1' : '0');
            resumoChave = lista.size() + "|" + ja.size() + "|" + lk.size() + "|" + parou + "|" + mk;
            return resumoTxt;
        } catch (Exception e) { return ""; }
    }

    /** "✅ POSTADA 14:52 · " na frente do Nº */
    String marcaPostada(String id, boolean ela) {
        if (!ela) return "✅ PRODUTO JÁ POSTADO EM OUTRA ARTE · ";
        String h = Postador.horaPostada(this, id);
        return "✅ POSTADA" + (h.isEmpty() ? "" : " " + h) + " · ";
    }

    static String montarResumo(List<String> feitas, String parou, List<String> faltam) {
        return "\n\n✅ Já postadas hoje (" + feitas.size() + "): " + (feitas.isEmpty() ? "nenhuma" : "Nº " + android.text.TextUtils.join(", ", feitas))
                + (parou.isEmpty() ? "" : "\n\n⛔ Parou no Nº " + parou + " (essa NÃO foi postada)")
                + "\n\n⏳ Marcadas que faltam (" + faltam.size() + "): " + (faltam.isEmpty() ? "nenhuma" : "Nº " + android.text.TextUtils.join(", ", faltam));
    }

    @Override protected void onDestroy() { ui.removeCallbacksAndMessages(null); super.onDestroy(); }

    // 1.20: guarda o que você marcou (e o "a partir do Nº") para não perder ao sair do app ou mudar a tela dividida
    @Override protected void onPause() { super.onPause(); salvarMarcas(); }

    void salvarMarcas() {
        if (lista.isEmpty() || lista.size() != marcas.size()) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < marcas.size(); i++) if (marcas.get(i).isChecked()) sb.append(lista.get(i)[0]).append(',');
        Postador.prefs(this).edit().putString("ui3_dia", hojeIso()).putString("ui3_marcas", sb.toString())
                .putString("ui3_desde", etDesde == null ? "" : etDesde.getText().toString()).putBoolean("ui3_salvo", true).apply();
    }

    /** depois de buscar: devolve as marcas e o filtro salvos hoje (novos templates que chegaram depois do Nº entram marcados) */
    void restaurarMarcas() {
        android.content.SharedPreferences sp = Postador.prefs(this);
        if (!sp.getBoolean("ui3_salvo", false) || !hojeIso().equals(sp.getString("ui3_dia", ""))) return;
        String desdeTxt = sp.getString("ui3_desde", "");
        if (etDesde != null && etDesde.getText().toString().isEmpty()) etDesde.setText(desdeTxt);
        int desde = numero(desdeTxt);
        String sel = "," + sp.getString("ui3_marcas", "");
        int maxSalvo = 0;
        for (String[] it : lista) if (sel.contains("," + it[0] + ",")) maxSalvo = Math.max(maxSalvo, numero(it[2]));
        Set<String> ja = Postador.postados(this), lk = Postador.linksHoje(this);
        for (int i = 0; i < marcas.size(); i++) {
            String[] it = lista.get(i);
            int n = numero(it[2]);
            boolean antes = desde > 0 && n < desde;
            boolean feito = (ja.contains(it[0]) || lk.contains(Postador.chaveLink(it[1]))) || "1".equals(it[5]);
            boolean novo = false;   // 1.29: nunca marca sozinho
            marcas.get(i).setChecked(!antes && !feito && (sel.contains("," + it[0] + ",") || novo));
            marcas.get(i).setVisibility(antes ? android.view.View.GONE : android.view.View.VISIBLE);
        }
        contar();
    }

    static String hojeIso() { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()); }

    static int numero(String n) { try { return Integer.parseInt(n.trim()); } catch (Exception e) { return 0; } }

    void buscar() {
        final String dia = hojeIso();
        tvLista.setText("Buscando a lista de hoje…");
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(Main.BASE + "/lista?h=26&dia=" + dia).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(15000);
                InputStream in = c.getInputStream();
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                JSONArray a = new JSONArray(o.toString("UTF-8"));
                List<String[]> l = new ArrayList<>();
                List<String> vistos = new ArrayList<>();
                for (int i = 0; i < a.length(); i++) {
                    JSONObject x = a.getJSONObject(i);
                    String id = x.optString("id"), link = x.optString("link");
                    if (id.isEmpty() || link.isEmpty() || vistos.contains(id)) continue;
                    vistos.add(id);
                    l.add(new String[]{id, link, x.optString("n"), x.optString("nome"), x.optString("valor"), x.optBoolean("postado") ? "1" : ""});
                }
                // ordem do Nº; sem Nº ficam no fim, na ordem de chegada
                final List<String[]> ord = new ArrayList<>(l);
                Collections.sort(ord, (p, q) -> {
                    int a1 = numero(p[2]), b1 = numero(q[2]);
                    if (a1 == 0 && b1 == 0) return l.indexOf(p) - l.indexOf(q);
                    if (a1 == 0) return 1;
                    if (b1 == 0) return -1;
                    return a1 - b1;
                });
                ui.post(() -> mostrar(ord, dia));
            } catch (Exception e) {
                ui.post(() -> tvLista.setText("Não consegui buscar: " + e.getMessage() + "\nToque em \"Atualizar lista de hoje\"."));
            }
        }).start();
    }

    void mostrar(List<String[]> l, String dia) {
        lista.clear();
        lista.addAll(l);
        marcas.clear();
        caixaLista.removeAllViews();
        Set<String> ja = Postador.postados(this), lk = Postador.linksHoje(this);
        for (String[] it : l) {
            CheckBox cb = new CheckBox(this);
            boolean feito = (ja.contains(it[0]) || lk.contains(Postador.chaveLink(it[1]))) || "1".equals(it[5]);
            String rot = (feito ? marcaPostada(it[0], ja.contains(it[0]) || "1".equals(it[5])) : "") + (it[2].isEmpty() ? it[0] : "Nº " + it[2])
                    + (it[4].isEmpty() ? "" : " · " + it[4])
                    + (it[3].isEmpty() ? "" : "\n" + it[3]);
            cb.setText(rot);
            cb.setTextColor(feito ? 0xFFFFFFFF : 0xFF9A9AB0);
            cb.setChecked(false);   // 1.28: começa tudo DESMARCADO — só posta o que você marcar
            try { cb.setButtonTintList(android.content.res.ColorStateList.valueOf(0xFF39D98A)); } catch (Exception ignored) { }
            cb.setPadding(0, dp(6), 0, dp(6));
            cb.setOnCheckedChangeListener((bv, on) -> { pintar(bv, on); contar(); });
            marcas.add(cb);
            caixaLista.addView(cb);
        }
        if (l.isEmpty()) tvLista.setText("Nenhum template hoje (" + dia.substring(8) + "/" + dia.substring(5, 7) + ") ainda.");
        else { contar(); restaurarMarcas(); }
    }

    /** desde = -1: todas as não postadas; senão, as não postadas com Nº >= desde */
    void marcar(int desde) {
        Set<String> ja = Postador.postados(this), lk = Postador.linksHoje(this);
        for (int i = 0; i < marcas.size(); i++) {
            String[] it = lista.get(i);
            boolean antes = desde > 0 && numero(it[2]) < desde;   // 1.19: do Nº em diante, esconde os anteriores
            boolean ok = !(ja.contains(it[0]) || lk.contains(Postador.chaveLink(it[1]))) && !"1".equals(it[5]) && !antes;
            marcas.get(i).setChecked(ok);
            marcas.get(i).setVisibility(antes ? android.view.View.GONE : android.view.View.VISIBLE);
        }
        contar();
        salvarMarcas();
    }

    /** 1.28: marcado = verde e "VAI POSTAR"; desmarcado = cinza */
    void pintar(android.widget.CompoundButton b, boolean on) {
        String t = b.getText().toString().replace("▶ VAI POSTAR · ", "");
        b.setText(on ? "▶ VAI POSTAR · " + t : t);
        b.setTextColor(on ? 0xFF39D98A : t.startsWith("✅ POSTADA") ? 0xFFFFFFFF : 0xFF9A9AB0);
    }

    /** 1.29: só ESCONDE os anteriores ao Nº; não marca nada (você marca o que quiser) */
    void mostrarDesde(int desde) {
        for (int i = 0; i < marcas.size(); i++) {
            boolean antes = numero(lista.get(i)[2]) < desde;
            if (antes) marcas.get(i).setChecked(false);
            marcas.get(i).setVisibility(antes ? android.view.View.GONE : android.view.View.VISIBLE);
        }
        contar();
        salvarMarcas();
    }

    void contar() {
        int m = 0;
        for (CheckBox c : marcas) if (c.isChecked()) m++;
        int ps = 0;
        for (CheckBox c : marcas) if (c.getText().toString().startsWith("✅ POSTADA")) ps++;
        tvLista.setText(lista.size() + " templates hoje · ✅ " + ps + " já postados · " + m + " marcados para postar.");
    }

    void iniciar() {
        if (Postador.eu == null) { tvLista.setText("Ligue a acessibilidade primeiro (passo 1)."); return; }
        if (Postador.eu.rodando) { tvLista.setText("Já está rodando."); return; }
        List<String[]> fila = new ArrayList<>();
        for (int i = 0; i < marcas.size(); i++)
            if (marcas.get(i).isChecked()) fila.add(new String[]{lista.get(i)[0], lista.get(i)[1], lista.get(i)[2]});
        if (fila.isEmpty()) { tvLista.setText("Marque pelo menos um template."); return; }
        Postador.prefs(this).edit().putInt("limite", num(etLimite, 30, 1, 300)).apply();
        Postador.eu.iniciar(fila);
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

    void botaoEm(LinearLayout l, String s, View.OnClickListener c) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(c);
        l.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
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

    /** 1.39: tira o app da economia de bateria (Doze), senão o celular dormindo não busca os cupons a tempo */
    void pedirSemEconomia() {
        try {
            if (android.os.Build.VERSION.SDK_INT < 23) return;
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm.isIgnoringBatteryOptimizations(getPackageName())) return;
            android.content.Intent i = new android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception ignored) { }
    }
}
