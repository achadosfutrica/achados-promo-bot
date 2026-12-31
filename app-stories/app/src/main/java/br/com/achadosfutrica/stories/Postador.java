package br.com.achadosfutrica.stories;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * Postagem automática de stories (1.14 · 10/12) — serviço de acessibilidade.
 * Só age no Instagram (packageNames no XML) e só enquanto a fila está rodando.
 * Cada passo procura o elemento pelo TEXTO primeiro; coordenada só como reserva, e só depois de confirmar
 * que o editor de Stories está aberto. Elemento não achado em 5 s = PARA a fila (nunca toca às cegas).
 * Botão de volume para baixo = PARAR a qualquer momento.
 */
public class Postador extends AccessibilityService {

    static volatile Postador eu;
    static final String IG = "com.instagram.android";
    static final String TEXTO_FIGURINHA = "CLIQUE AQUI PARA COMPRAR";

    final Handler h = new Handler(Looper.getMainLooper());
    final Random rnd = new Random();

    // fila
    final List<String[]> itens = new ArrayList<>();   // {id, link}
    int idx = 0, feitosNaRodada = 0, proximaPausa = 10;
    volatile boolean rodando = false;
    long geracao = 0;   // cada passo agendado carrega a geração; parar() invalida tudo que estava agendado
    String atualId = "", atualLink = "", diaInicio = "";

    static String status = "Parado.";

    // ---------- ciclo de vida ----------
    final Handler hMl = new Handler(Looper.getMainLooper());   // 1.22: separado, parar() da fila não mata os cupons ML
    @Override protected void onServiceConnected() { eu = this; hMl.postDelayed(this::mlLaco, 20000); AlarmeMl.agendar(this); }
    @Override public void onDestroy() { if (eu == this) eu = null; try { if (mlWeb != null) mlWeb.destruir(); } catch (Exception ignored) { } parar("Serviço desligado."); super.onDestroy(); }
    @Override public void onInterrupt() { }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        // 1.16: cupom do Mercado Livre (caminho separado do Stories)
        String pk = (e == null || e.getPackageName() == null) ? "" : e.getPackageName().toString();
        // 1.18: o cupom ML não usa mais o app do ML (página invisível MlWeb)
        // 1.36: aviso rápido (toast) da Shopee enquanto o celular aplica um cupom
        // 1.39: chegou notificação do Telegram (o robô avisa no mesmo instante em que o cupom entra na fila):
        // acorda e busca a fila AGORA, mesmo com o celular dormindo (antes: "o celular não pegou a tempo")
        if (e != null && e.getEventType() == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED && pk.startsWith("org.telegram")) {
            mlAcordar();
        }
        if (shopee != null && ShopeeCupom.PK.equals(pk) && e.getEventType() == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            try { for (CharSequence t : e.getText()) shopee.aviso(t); } catch (Exception ignored) { }
        }
        // 1.42: o aviso "Descarte a mídia existente…" do Instagram é um balão (toast), não fica na tela do app
        if (e != null && IG.equals(pk) && e.getEventType() == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            try {
                StringBuilder sb = new StringBuilder();
                for (CharSequence t : e.getText()) sb.append(t).append(' ');
                String t = sb.toString().toLowerCase(Locale.ROOT);
                if (t.contains("descart") || t.contains("discard")) descarteEm = System.currentTimeMillis();
            } catch (Exception ignored) { }
        }
        if (!rodando && IG.equals(pk) && !vendoEditor && (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || e.getEventType() == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)) {
            vendoEditor = true;                      // 1.44: no máximo 1 olhada a cada 0,9 s
            hEditor.postDelayed(this::olharEditor, 900);
        }
        if (!rodando) return;
        // checagem rápida de avisos de bloqueio/erro a cada mudança de tela do Instagram
        try {
            AccessibilityNodeInfo r = raiz();
            if (r != null) checarAvisos(r);
        } catch (Exception ignored) { }
    }

    @Override
    protected boolean onKeyEvent(KeyEvent ev) {
        if (rodando && ev.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN && ev.getAction() == KeyEvent.ACTION_DOWN) {
            parar("Parado pelo botão de volume.");
            return true;
        }
        return false;
    }

    // ---------- controle da fila ----------
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("fila", MODE_PRIVATE); }

    static String hoje() { return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()); }

    static int feitosHoje(Context c) {
        SharedPreferences p = prefs(c);
        return hoje().equals(p.getString("dia", "")) ? p.getInt("feitos", 0) : 0;
    }

    static Set<String> postados(Context c) { return new HashSet<>(prefs(c).getStringSet("postados", new HashSet<>())); }

    /** 1.22: mesmo produto (link) não é postado 2x no mesmo dia, mesmo vindo em artes diferentes */
    static String chaveLink(String l) {
        if (l == null) return "";
        String x = l.trim().toLowerCase(Locale.ROOT).replaceFirst("^https?://", "").replaceFirst("^www\\.", "");
        int q = x.indexOf('?'); if (q >= 0) x = x.substring(0, q);
        return x.replaceAll("/+$", "");
    }
    static Set<String> linksHoje(Context c) {
        SharedPreferences p = prefs(c);
        if (!hoje().equals(p.getString("links_dia", ""))) return new HashSet<>();
        return new HashSet<>(p.getStringSet("links", new HashSet<>()));
    }
    static void marcarLink(Context c, String link) {
        String k = chaveLink(link);
        if (k.isEmpty()) return;
        Set<String> s = linksHoje(c);
        s.add(k);
        prefs(c).edit().putStringSet("links", s).putString("links_dia", hoje()).apply();
    }

    void iniciar(List<String[]> lista) {
        if (rodando) return;
        itens.clear();
        Set<String> vistos = new HashSet<>();
        nums.clear();
        for (String[] it : lista) if (it.length > 2 && !it[2].isEmpty()) nums.put(it[0], it[2]);   // 1.43: para falar o Nº em vez do código
        prefs(this).edit().remove("parou_id").remove("parou_dia").apply();
        for (String[] it : lista) if (vistos.add(chaveLink(it[1]))) itens.add(it);   // 1.22: link repetido na fila entra 1 vez só
        idx = 0;
        feitosNaRodada = 0;
        diaInicio = hoje();
        proximaPausa = 8 + rnd.nextInt(5);   // pausa a cada 8–12
        rodando = true;
        geracao++;
        status("Começando: " + itens.size() + " stories na fila.");
        proximo();
    }

    void parar(String motivo) {
        boolean estava = rodando;
        String original = motivo;
        final String nova = novaDepois;   // 1.44: estava publicando a arte anterior para depois abrir esta
        novaDepois = null;
        if (estava && nova == null) motivo += ondeParou(motivo);
        rodando = false;
        geracao++;
        h.removeCallbacksAndMessages(null);
        status(motivo);
        if (estava && nova != null) {
            desmarcar(nova);                         // a nova não chegou a abrir
            toast("não consegui publicar sozinho o story anterior, que ficou aberto. Toque em \"Seus stories\" e depois abra o novo de novo.");
        } else if (estava) toast(comNumero(motivo, nums));
        if (estava && original.startsWith("Passo")) { try { enviarDiagnostico(original); } catch (Exception ignored) { } }
    }

    // ---------- 1.43: o app fala o Nº da arte e guarda onde parou ----------
    final java.util.Map<String, String> nums = new java.util.HashMap<>();

    static String comNumero(String s, java.util.Map<String, String> nums) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\bP\\d{3,12}\\b").matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String n = nums.get(m.group());
            m.appendReplacement(b, java.util.regex.Matcher.quoteReplacement(n == null ? m.group() : "Nº " + n));
        }
        m.appendTail(b);
        return b.toString();
    }

    /** guarda a arte em que a fila parou (só se ela ainda não foi postada) e diz se outro app estava na frente */
    String ondeParou(String motivo) {
        try {
            if (motivo.startsWith("Fila concluída") || idx >= itens.size()) return "";
            String id = itens.get(idx)[0];
            if (!postados(this).contains(id)) prefs(this).edit().putString("parou_id", id).putString("parou_dia", hoje()).apply();
            if (!motivo.startsWith("Passo")) return "";
            AccessibilityNodeInfo r = raiz();
            String pk = r == null || r.getPackageName() == null ? "" : r.getPackageName().toString();
            if (pk.isEmpty() || IG.equals(pk)) return "";
            String nome = pk;
            if (pk.startsWith("com.whatsapp")) nome = "WhatsApp";
            else if (pk.startsWith("org.telegram")) nome = "Telegram";
            else if (pk.contains("dialer") || pk.contains("incallui")) nome = "telefone (ligação)";
            return "\nMotivo: outro app estava na frente do Instagram: " + nome + ".";
        } catch (Exception e) { return ""; }
    }

    void status(String s) {
        s = comNumero(s, nums);
        String hr = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        status = hr + " · " + s;
    }

    void toast(String s) { h.post(() -> Toast.makeText(getApplicationContext(), "Stories Achados: " + s, Toast.LENGTH_LONG).show()); }

    int limiteHoje() { return prefs(this).getInt("limite", 30); }

    void proximo() {
        if (!rodando) return;
        if (idx >= itens.size()) { parar("Fila concluída: " + feitosNaRodada + " stories postados."); return; }
        if (!hoje().equals(diaInicio)) { parar("Virou o dia (00:00): a lista de ontem foi encerrada. Abra o app e escolha as de hoje."); return; }
        if (feitosHoje(this) >= limiteHoje()) { parar("Limite de hoje atingido (" + limiteHoje() + "). Mude em \"Limite por dia\"."); return; }
        if (feitosNaRodada > 0 && feitosNaRodada >= proximaPausa) {
            proximaPausa = feitosNaRodada + 8 + rnd.nextInt(5);
            long pausa = 60000 + rnd.nextInt(120000);   // 1–3 min
            status("Pausa de " + (pausa / 1000) + " s (ritmo humano). Próximo: " + itens.get(idx)[0]);
            depois(pausa, this::abrirAtual);
            return;
        }
        abrirAtual();
    }

    void abrirAtual() {
        if (!rodando) return;
        String[] it = itens.get(idx);
        if (postados(this).contains(it[0]) || linksHoje(this).contains(chaveLink(it[1]))) {   // já postada (id ou mesmo produto hoje) -> pula
            status("Pulando " + it[0] + " (já postada).");
            idx++;
            depois(500, this::proximo);
            return;
        }
        atualId = it[0];
        atualLink = it[1];
        abrirAtualJa(false);
    }

    void abrirAtualJa(boolean depoisDaTroca) {
        status("Abrindo " + atualId + " (" + (idx + 1) + "/" + itens.size() + ")…");
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("achadosstory://" + atualId + "?fila=1"));
            i.setPackage(getPackageName());
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            parar("Não consegui abrir " + atualId + ": " + e.getMessage());
            return;
        }
        // 0) o editor do Stories abriu COM A ARTE? (botão "Seus stories" ou campo de legenda)
        // 1.35: depois de trocar a conta, o Instagram está no início (que também tem "Seu story"): espera só o editor
        String[] editor = depoisDaTroca ? new String[]{"Seus stories", "Adicione uma legenda", "Add a caption"}
                : new String[]{"Seus stories", "Seu story", "Your story", "Adicione uma legenda", "Add a caption", "Amigos próximos", "Close friends"};
        esperar(editor, 30000,
                n -> depois(faixa(550, 850), () -> conferirContaFila(depoisDaTroca)),
                () -> parar("Passo 0 (" + atualId + "): o editor do Stories não abriu com a arte (câmera?). Fila parada.\nNa tela: " + textosVistos()));
    }

    /** 1.21: diagnóstico — o que o serviço está enxergando (para ajustar se o Instagram mudar) */
    String textosVistos() {
        AccessibilityNodeInfo r = raiz();
        if (r == null) return "(nenhuma janela)";
        StringBuilder sb = new StringBuilder(r.getPackageName() == null ? "?" : r.getPackageName().toString()).append(": ");
        java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
        q.add(r);
        int k = 0;
        while (!q.isEmpty() && k < 14) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            CharSequence t = n.getText() != null ? n.getText() : n.getContentDescription();
            if (t != null && t.length() > 0 && t.length() < 40) { sb.append(t).append(" | "); k++; }
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        return sb.toString();
    }

    // ---------- passos ----------
    void passoFigurinha() {
        status(atualId + " · passo 1: figurinhas");
        AccessibilityNodeInfo b = achar(raiz(), new String[]{"Figurinhas", "Figurinha", "Stickers", "Sticker"}, false);
        if (b != null) clicar(b);
        else tocarPct(0.91f, 0.15f);   // reserva (editor confirmado no passo 0)
        esperarLink(3500,
                n -> { clicar(n); depois(faixa(550, 850), this::passoUrl); },
                this::passoLinkBuscar);
    }

    /** 1.20: "Link" fora da área visível (tela dividida/bandeja pequena) -> procura "link" na busca da bandeja; depois tenta rolar */
    void passoLinkBuscar() {
        status(atualId + " · passo 2: procurando a figurinha Link");
        AccessibilityNodeInfo busca = null;
        for (AccessibilityNodeInfo n : editaveis(raiz())) { busca = n; break; }
        if (busca == null) {
            AccessibilityNodeInfo p = achar(raiz(), new String[]{"Pesquisar", "Search"}, false);
            if (p != null) { clicar(p); }
        }
        final AccessibilityNodeInfo b0 = busca;
        depois(faixa(500, 900), () -> {
            AccessibilityNodeInfo campo = b0;
            if (campo == null) for (AccessibilityNodeInfo n : editaveis(raiz())) { campo = n; break; }
            if (campo == null) { AccessibilityNodeInfo r0 = raiz(); if (r0 != null) { AccessibilityNodeInfo f = r0.findFocus(AccessibilityNodeInfo.FOCUS_INPUT); if (f != null && f.isEditable()) campo = f; } }
            if (campo != null) escrever(campo, "link");
            esperarLink(4000,
                    n -> { clicar(n); depois(faixa(550, 850), this::passoUrl); },
                    () -> {
                        rolarBandeja();
                        esperarLink(3000,
                                n -> { clicar(n); depois(faixa(550, 850), this::passoUrl); },
                                () -> parar("Passo 2 (" + atualId + "): não achei a figurinha \"Link\" (tela dividida? use o Instagram em tela cheia). Fila parada.\nNa tela: " + textosVistos()));
                    });
        });
    }

    /** 1.23: a figurinha "Link" da bandeja (texto OU descrição; curto; nunca "Ativar notificações" nem URL) */
    static AccessibilityNodeInfo acharLink(AccessibilityNodeInfo r) {
        if (r == null) return null;
        AccessibilityNodeInfo melhor = null;
        java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
        q.add(r);
        int vistos = 0;
        while (!q.isEmpty() && vistos++ < 3000) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            try {
                if (n.isVisibleToUser() && !n.isEditable()) {
                    for (CharSequence cs : new CharSequence[]{n.getText(), n.getContentDescription()}) {
                        if (cs == null) continue;
                        String x = cs.toString().trim().toLowerCase(Locale.ROOT);
                        if (x.equals("link") || x.equals("figurinha de link") || x.equals("link sticker")) return n;
                        if (melhor == null && x.length() <= 25 && x.contains("link") && !x.contains("http") && !x.contains("notific")
                                && !x.contains("adicionar") && !x.contains("compre") && !x.contains("clique")) melhor = n;
                    }
                }
                for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
            } catch (Exception ignored) { }
        }
        return melhor;
    }

    void esperarLink(long limite, Achou ok, Runnable falha) {
        final long g = geracao, fim = System.currentTimeMillis() + limite;
        Runnable t = new Runnable() {
            @Override public void run() {
                if (!rodando || g != geracao) return;
                AccessibilityNodeInfo r = raiz();
                if (r != null && IG.contentEquals(r.getPackageName() == null ? "" : r.getPackageName())) {
                    checarAvisos(r);
                    if (!rodando) return;
                    AccessibilityNodeInfo n = acharLink(r);
                    if (n != null) { ok.ok(n); return; }
                }
                if (System.currentTimeMillis() > fim) { falha.run(); return; }
                h.postDelayed(this, 300);
            }
        };
        h.postDelayed(t, 300);
    }

    /** 1.23: quando a fila para num passo, manda ao servidor o que o serviço viu (todas as janelas) para eu ajustar */
    void enviarDiagnostico(String motivo) {
        final StringBuilder sb = new StringBuilder();
        try {
            sb.append("v1.25 ").append(new SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(new Date())).append(" | ").append(motivo).append("\n");
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                AccessibilityNodeInfo r = w.getRoot();
                sb.append("== janela tipo=").append(w.getType()).append(" ativa=").append(w.isActive()).append(" pkg=")
                        .append(r == null ? "null" : r.getPackageName()).append("\n");
                if (r == null) continue;
                java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
                q.add(r);
                int k = 0;
                while (!q.isEmpty() && k++ < 500 && sb.length() < 55000) {
                    AccessibilityNodeInfo n = q.poll();
                    if (n == null) continue;
                    Rect b = new Rect();
                    n.getBoundsInScreen(b);
                    CharSequence t = n.getText(), d = n.getContentDescription();
                    String cls = n.getClassName() == null ? "" : n.getClassName().toString().replaceAll(".*\\.", "");
                    if (t != null || d != null || n.isClickable() || n.isEditable())
                        sb.append(cls).append(" t=").append(t).append(" d=").append(d).append(" c=").append(n.isClickable() ? 1 : 0)
                                .append(" v=").append(n.isVisibleToUser() ? 1 : 0).append(" e=").append(n.isEditable() ? 1 : 0)
                                .append(" ").append(b.toShortString()).append(" id=").append(n.getViewIdResourceName()).append("\n");
                    for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
                }
            }
        } catch (Exception e) { sb.append("erro ").append(e); }
        new Thread(() -> {
            java.net.HttpURLConnection c = null;
            try {
                c = (java.net.HttpURLConnection) new java.net.URL(Main.BASE + "/diag?k=" + MlCupom.K).openConnection();
                c.setDoOutput(true);
                c.setRequestMethod("POST");
                c.setConnectTimeout(8000);
                c.setReadTimeout(10000);
                c.getOutputStream().write(sb.toString().getBytes("UTF-8"));
                c.getResponseCode();
            } catch (Exception ignored) { } finally { if (c != null) c.disconnect(); }
        }).start();
    }

    void rolarBandeja() {
        AccessibilityNodeInfo r = raiz();
        if (r == null) return;
        java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
        q.add(r);
        while (!q.isEmpty()) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.isScrollable()) { n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); return; }
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
    }

    void passoUrl() { passoUrl(true); }

    void passoUrl(boolean tentarDeNovo) {
        status(atualId + " · passo 3: colando o link");
        esperar(new String[]{"Adicionar link", "Add link"}, tentarDeNovo ? 3500 : 5000,
                n -> {
                    List<AccessibilityNodeInfo> ed = editaveis(raiz());
                    if (ed.isEmpty()) { parar("Passo 3 (" + atualId + "): não achei o campo URL. Fila parada."); return; }
                    AccessibilityNodeInfo campoUrl = ed.get(0);
                    for (AccessibilityNodeInfo e : ed) {
                        String hh = ((e.getText() == null ? "" : e.getText()) + " " + (android.os.Build.VERSION.SDK_INT >= 26 && e.getHintText() != null ? e.getHintText() : "")).toLowerCase(Locale.ROOT);
                        if (hh.contains("exemplo") || hh.contains("http") || hh.contains("url")) { campoUrl = e; break; }
                    }
                    if (!escrever(campoUrl, atualLink)) { parar("Passo 3 (" + atualId + "): não consegui colar o link. Fila parada."); return; }
                    depois(faixa(3000, 4000), this::passoPersonalizar);   // o Instagram valida o link nesse tempo
                },
                () -> {
                    // a bandeja ainda aberta? toca de novo em "Link" (uma vez só)
                    AccessibilityNodeInfo l = tentarDeNovo ? acharLink(raiz()) : null;
                    if (l != null && achar(raiz(), new String[]{"Pesquisar", "Search"}, false) != null) {
                        tocarCentro(l);
                        depois(faixa(550, 850), () -> passoUrl(false));
                    } else parar("Passo 3 (" + atualId + "): a tela \"Adicionar link\" não abriu. Fila parada.\nNa tela: " + textosVistos());
                });
    }

    void tocarCentro(AccessibilityNodeInfo n) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.width() > 0 && r.height() > 0) tocar(r.exactCenterX(), r.exactCenterY());
    }

    void passoPersonalizar() {
        status(atualId + " · passo 4: texto da figurinha");
        AccessibilityNodeInfo p = achar(raiz(), new String[]{"Personalizar o texto da figurinha", "Customize sticker text"}, false);
        if (p != null) clicar(p);
        depois(faixa(500, 900), () -> {
            List<AccessibilityNodeInfo> ed = editaveis(raiz());
            AccessibilityNodeInfo campo = null;
            for (AccessibilityNodeInfo n : ed) {
                CharSequence t = n.getText();
                if (t == null || !t.toString().contains("://")) { campo = n; break; }   // o que NÃO é o da URL
            }
            if (campo == null) { parar("Passo 5 (" + atualId + "): não achei \"Texto da figurinha\". Fila parada."); return; }
            if (!escrever(campo, TEXTO_FIGURINHA)) { parar("Passo 5 (" + atualId + "): não consegui escrever o texto. Fila parada."); return; }
            depois(faixa(500, 800), this::passoConfirmar);
        });
    }

    void passoConfirmar() {
        status(atualId + " · passo 6: confirmando");
        // conferir que o link no campo é o do produto antes do ✓
        boolean linkOk = false;
        for (AccessibilityNodeInfo n : editaveis(raiz())) {
            CharSequence t = n.getText();
            if (t != null && semEsquema(t.toString()).equals(semEsquema(atualLink))) { linkOk = true; break; }
        }
        if (!linkOk) { parar("Passo 6 (" + atualId + "): o link no campo não confere com o do produto. Fila parada."); return; }
        tocarCheck(0);
    }

    /** 1.43 (30/12): o Instagram passou a chamar o botão ✓ de "@2131966478" (nome quebrado) e o toque reserva por % caía no
     *  campo da URL em tela dividida. Agora acha o ✓ pela linha do título "Adicionar link" e tenta até 3 vezes. */
    void tocarCheck(int tent) {
        AccessibilityNodeInfo r = raiz();
        AccessibilityNodeInfo ok = achar(r, new String[]{"Concluído", "Concluir", "Confirmar", "Salvar", "Done"}, true);
        if (ok == null) ok = botaoCheck(r);
        if (ok != null) { if (tent == 1) tocarCentro(ok); else clicar(ok); }   // 2ª tentativa: toque de verdade no centro
        else {
            AccessibilityNodeInfo tt = achar(r, new String[]{"Adicionar link", "Add link"}, true);
            Rect ja = areaIG();
            if (tt != null) {   // mesma altura do título, canto direito
                Rect b = new Rect();
                tt.getBoundsInScreen(b);
                tocar(ja.right - ja.width() * 0.072f, b.exactCenterY());
            } else tocarPct(0.93f, 0.17f);
        }
        esperarSumir(new String[]{"Adicionar link", "Add link"}, tent < 2 ? 3500 : 6000,
                () -> depois(faixa(500, 800), this::passoArrastar),
                () -> {
                    if (tent < 2) { status(atualId + " · passo 6: confirmando de novo (" + (tent + 2) + "/3)"); tocarCheck(tent + 1); }
                    else parar("Passo 6 (" + atualId + "): o Instagram não aceitou o link (\"Não foi possível concluir\"?). Fila parada.");
                });
    }

    /** o botão clicável à DIREITA do título "Adicionar link", na mesma linha (nunca um campo de texto) */
    AccessibilityNodeInfo botaoCheck(AccessibilityNodeInfo r) {
        AccessibilityNodeInfo tt = achar(r, new String[]{"Adicionar link", "Add link"}, true);
        if (tt == null) return null;
        Rect t = new Rect(), b = new Rect();
        tt.getBoundsInScreen(t);
        AccessibilityNodeInfo melhor = null;
        int dir = -1, k = 0;
        java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
        q.add(r);
        while (!q.isEmpty() && k++ < 3000) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            try {
                if (n.isClickable() && n.isVisibleToUser() && !n.isEditable()) {
                    n.getBoundsInScreen(b);
                    if (naLinhaDoTitulo(t.left, t.top, t.right, t.bottom, b.left, b.top, b.right, b.bottom) && b.centerX() > dir) { melhor = n; dir = b.centerX(); }
                }
                for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
            } catch (Exception ignored) { }
        }
        return melhor;
    }

    static boolean naLinhaDoTitulo(int tl, int tt, int tr, int tb, int l, int t, int r, int b) {
        int ht = tb - tt, cy = (t + b) / 2, ct = (tt + tb) / 2;
        return ht > 0 && r > l && b > t && l >= tr && Math.abs(cy - ct) <= ht / 2 && (b - t) <= ht * 4;
    }

    // 1.25 (medido no diagnóstico real do seu celular): depois do ✓ a figurinha aparece no MEIO da tela (~45%)
    // e o Instagram a descreve como "Figurinhas. Toque e mantenha pressionado para reposicionar...".
    // A área da arte (camera_photo_texture_view) vai de y=104 a y=2024; no padrão manual (Kit NIVEA) o centro
    // da figurinha fica a 84,4% da altura da arte, centralizada na horizontal.
    static final float FIG_ALVO_NA_ARTE = 0.893f;   // 1.27 (um pouco mais baixo): logo ABAIXO de "COMPRE PELO LINK"
    boolean diagFig = false;

    /** acha a figurinha de link já colocada; null = não achou (aí NÃO toca às cegas) */
    AccessibilityNodeInfo figNo() {
        AccessibilityNodeInfo r = raiz();
        if (r == null) return null;
        Rect ja = areaIG();
        AccessibilityNodeInfo quebrada = null;
        java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
        q.add(r);
        int k = 0;
        while (!q.isEmpty() && k++ < 3000) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            try {
                String d = n.getContentDescription() == null ? "" : n.getContentDescription().toString().toLowerCase(Locale.ROOT);
                String t = n.getText() == null ? "" : n.getText().toString().toUpperCase(Locale.ROOT);
                if (n.isVisibleToUser() && !n.isEditable() && (d.contains("reposicionar") || d.contains("reposition") || t.contains(TEXTO_FIGURINHA))) {
                    Rect b = new Rect();
                    n.getBoundsInScreen(b);
                    if (b.width() > 0 && b.height() > 0 && b.height() < ja.height() / 4) return n;
                }
                // 1.43: nome quebrado ("@2131..."): aceita só se for uma faixa larga e baixa no meio da arte (formato da figurinha)
                if (quebrada == null && d.matches("@\\d{6,}") && n.isVisibleToUser() && !n.isEditable()) {
                    Rect b = new Rect();
                    n.getBoundsInScreen(b);
                    if (formatoFigurinha(b.left - ja.left, b.top - ja.top, b.right - ja.left, b.bottom - ja.top, ja.width(), ja.height())) quebrada = n;
                }
                for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
            } catch (Exception ignored) { }
        }
        return quebrada;
    }

    static boolean formatoFigurinha(int l, int t, int r, int b, int w, int h) {
        int lg = r - l, al = b - t, cx = (l + r) / 2, cy = (t + b) / 2;
        return lg > w * 0.35f && lg < w * 0.98f && al > h * 0.015f && al < h * 0.13f && lg > al * 3
                && Math.abs(cx - w / 2) < w * 0.12f && cy > h * 0.25f && cy < h * 0.85f;
    }

    /** área da arte no editor (para posicionar igual em qualquer tela) */
    Rect areaArte() {
        Rect ja = areaIG();
        Rect a = new Rect(ja.left, ja.top + Math.round(ja.height() * 0.0445f), ja.right, ja.top + Math.round(ja.height() * 0.865f));
        AccessibilityNodeInfo r = raiz();
        if (r == null) return a;
        try {
            List<AccessibilityNodeInfo> l = r.findAccessibilityNodeInfosByViewId("com.instagram.android:id/camera_photo_texture_view");
            if (l != null) for (AccessibilityNodeInfo n : l) {
                Rect b = new Rect();
                n.getBoundsInScreen(b);
                if (b.width() > ja.width() / 2 && b.height() > ja.height() / 2) return b;
            }
        } catch (Exception ignored) { }
        return a;
    }

    void passoArrastar() { passoEstilo(0); }

    /** toque 1: texto preto · toque 2: ícone colorido (o seu padrão). Só toca se achou a figurinha. */
    void passoEstilo(int feitos) {
        if (feitos >= 2) { depois(faixa(550, 850), () -> passoMover(0)); return; }
        AccessibilityNodeInfo f = figNo();
        if (f == null) {
            if (!diagFig) { diagFig = true; try { enviarDiagnostico("info " + atualId + ": figurinha não achada para a cor"); } catch (Exception ignored) { } }
            parar("Passo 7 (" + atualId + "): não achei a figurinha de link para ajustar a cor. Fila parada (nada foi tocado às cegas).");
            return;
        }
        status(atualId + " · passo 7: cor da figurinha (" + (feitos + 1) + "/2)");
        Rect b = new Rect();
        f.getBoundsInScreen(b);
        tocar(b.exactCenterX() + (rnd.nextFloat() - 0.5f) * b.width() * 0.2f, b.exactCenterY() + (rnd.nextFloat() - 0.5f) * b.height() * 0.2f);
        depois(faixa(550, 850), () -> passoEstilo(feitos + 1));
    }

    // 1.29: medido no seu vídeo: "COMPRE PELO LINK" fica a ~72% da tela e a LIXEIRA do Instagram aparece a ~81%.
    // A figurinha vai com o centro a 77,5% (logo abaixo do texto), mas o "dedo" segura a parte de CIMA dela,
    // então o dedo solta a ~76% — longe da lixeira.
    static final float FIG_Y_TELA = 0.775f;

    void passoMover(int tentativa) {
        status(atualId + " · passo 7: posicionando a figurinha");
        AccessibilityNodeInfo f = figNo();
        if (f == null) { parar("Passo 7 (" + atualId + "): não achei a figurinha para posicionar. Fila parada."); return; }
        Rect b = new Rect();
        f.getBoundsInScreen(b);
        Rect ja = areaIG();   // 1.37: posição relativa à janela do Instagram (tela dividida)
        float x1 = ja.left + ja.width() * 0.5f + (rnd.nextFloat() - 0.5f) * 6;
        float y1 = ja.top + ja.height() * FIG_Y_TELA + (rnd.nextFloat() - 0.5f) * 4;
        float dx = x1 - b.exactCenterX(), dy = y1 - b.exactCenterY();
        if ((Math.abs(dy) < ja.height() * 0.008f && Math.abs(dx) < ja.width() * 0.015f) || tentativa >= 2) {
            depois(faixa(500, 900), this::passoPublicar);
            return;
        }
        float pega = Math.min(b.height() * 0.35f, ja.height() * 0.015f);   // segura acima do centro
        arrastarDevagar(b.exactCenterX(), b.exactCenterY() - pega, x1, y1 - pega);
        depois(faixa(1100, 1500), () -> passoMover(tentativa + 1));   // confere e corrige
    }

    /** segura 0,3 s (pega a figurinha), arrasta em ~0,9 s e solta parado — sem "arremessar" */
    @android.annotation.SuppressLint("NewApi")
    void arrastarDevagar(float x0, float y0, float x1, float y1) {
        if (android.os.Build.VERSION.SDK_INT < 26) { arrastar(x0, y0, x1, y1, 1100); return; }
        Path segura = new Path();
        segura.moveTo(x0, y0);
        segura.lineTo(x0 + 1, y0 + 1);
        GestureDescription.StrokeDescription s1 = new GestureDescription.StrokeDescription(segura, 0, 300, true);
        Path move = new Path();
        move.moveTo(x0 + 1, y0 + 1);
        float mx = (x0 + x1) / 2 + (rnd.nextFloat() - 0.5f) * 30;
        move.quadTo(mx, (y0 + y1) / 2, x1, y1);
        final GestureDescription.StrokeDescription s2 = s1.continueStroke(move, 0, 850 + rnd.nextInt(200), true);
        Path para = new Path();
        para.moveTo(x1, y1);
        para.lineTo(x1, y1 + 0.5f);
        final GestureDescription.StrokeDescription s3 = s2.continueStroke(para, 0, 250, false);
        dispatchGesture(new GestureDescription.Builder().addStroke(s1).build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) {
                dispatchGesture(new GestureDescription.Builder().addStroke(s2).build(), new GestureResultCallback() {
                    @Override public void onCompleted(GestureDescription g2) {
                        dispatchGesture(new GestureDescription.Builder().addStroke(s3).build(), null, null);
                    }
                }, null);
            }
        }, null);
    }

    void passoPublicar() { passoPublicar(0); }

    void passoPublicar(int tent) {
        status(atualId + " · passo 8: publicando");
        // 1.44: publicando a anterior, só vale o botão do EDITOR ("Seu story" também existe no início do Instagram)
        AccessibilityNodeInfo s = achar(raiz(), novaDepois != null ? new String[]{"Seus stories"} : new String[]{"Seus stories", "Seu story", "Your story"}, false);
        // 1.37: enquanto a figurinha termina de descer o Instagram esconde a barra de baixo -> espera até ~8 s
        if (s == null && tent < 20) { depois(400, () -> passoPublicar(tent + 1)); return; }
        if (s == null && novaDepois != null && temTexto(raiz(), "Perfil")) { fimAnterior(); return; }   // você mesmo já publicou: só abre a nova
        if (s == null) { parar("Passo 8 (" + atualId + "): não achei \"Seus stories\". Fila parada."); return; }
        clicar(s);
        // editor fecha → conta como postado → espera o envio (Instagram mostra o anel no avatar) antes do próximo
        esperarSumir(new String[]{"Seus stories", "Adicione uma legenda", "Add a caption"}, 10000,
                () -> {
                    marcarPostado(atualId);
                    marcarLink(this, atualLink);
                    if (novaDepois != null) { fimAnterior(); return; }   // 1.44
                    feitosNaRodada++;
                    idx++;
                    long envio = faixa(5000, 8000);
                    status(atualId + " postado ✅ (" + feitosHoje(this) + " hoje). Aguardando o envio " + (envio / 1000) + " s…");
                    depois(envio, this::proximo);
                },
                () -> parar("Passo 8 (" + atualId + "): o editor não fechou depois de \"Seus stories\". Fila parada."));
    }

    /** 1.15: post manual (botão do Telegram): só marca o id como postado, não conta no limite do automático */
    static void marcarManual(Context c, String id) {
        try {
            Set<String> s = postados(c);
            if (s.contains(id)) return;
            s.add(id);
            if (s.size() > 3000) s.clear();
            prefs(c).edit().putStringSet("postados", s).apply();
        } catch (Exception ignored) { }
    }

    void marcarPostado(String id) {
        SharedPreferences p = prefs(this);
        Set<String> s = postados(this);
        s.add(id);
        if (s.size() > 3000) s.clear();
        String d = hoje();
        int n = d.equals(p.getString("dia", "")) ? p.getInt("feitos", 0) : 0;
        p.edit().putStringSet("postados", s).putString("dia", d).putInt("feitos", n + (novaDepois != null ? 0 : 1)).putString("ultimo", id)
                .putString("horas", (d.equals(p.getString("horas_dia", "")) ? p.getString("horas", "") : "")
                        + id + "=" + new SimpleDateFormat("HH:mm", Locale.US).format(new Date()) + ",").putString("horas_dia", d).apply();
    }

    /** 1.43: hora em que o automático postou a arte hoje ("" se não souber) */
    static String horaPostada(Context c, String id) {
        SharedPreferences p = prefs(c);
        return hoje().equals(p.getString("horas_dia", "")) ? horaDe(p.getString("horas", ""), id) : "";
    }
    static String horaDe(String horas, String id) {
        String t = "," + horas;
        int i = t.lastIndexOf("," + id + "=");
        if (i < 0) return "";
        i += id.length() + 2;
        int f = t.indexOf(',', i);
        return f < 0 ? t.substring(i) : t.substring(i, f);
    }

    // ---------- 1.42: arte nova pelo botão enquanto o story anterior ainda está enviando ----------
    final Handler hEnvio = new Handler(Looper.getMainLooper());   // separado: parar() da fila não mexe nisto
    volatile String envioId = "";
    volatile long descarteEm = 0;
    static final String[] DESCARTE = {"Descarte a mídia", "Discard existing media", "descartar a mídia"};

    /** O app mandou a arte "id" sem fechar o Instagram. Se o Instagram recusar porque ainda está enviando o story
     *  anterior ("Descarte a mídia existente…"), espera e manda de novo (sem fechar). Até 40 s; depois abre "forcar". */
    void vigiarEnvioAnterior(String id, String anterior, Uri forcar) {
        hEnvio.removeCallbacksAndMessages(null);
        envioId = id;
        final long ini = System.currentTimeMillis(), fim = ini + 40000;
        hEnvio.postDelayed(new Runnable() {
            long ultimoEnvio = ini, editorDesde = 0;
            boolean avisou = false;
            int reenvios = 0;
            // 1.44: o editor que apareceu é o da arte ANTERIOR (não enviada) ou o da nova?
            boolean comparar = !anterior.isEmpty() && android.os.Build.VERSION.SDK_INT >= 30, comparando = false;
            int vezesAnterior = 0, naoSei = 0;
            long comparadoEm = 0, vistoDesde = 0;
            void resposta(int q) {
                comparando = false;
                comparadoEm = System.currentTimeMillis();
                if (!id.equals(envioId) || rodando) return;
                if (q == ArteTela.ANTERIOR) {
                    naoSei = 0;
                    if (++vezesAnterior >= 2) { envioId = ""; publicarAnterior(anterior, id, forcar); }   // viu 2 vezes: é ela mesmo
                } else if (q == ArteTela.NOVA) envioId = "";      // a nova abriu: nada a fazer
                else {
                    vezesAnterior = 0;
                    if (++naoSei >= 4) { comparar = false; editorDesde = 0; enviarInfo("nao reconheci a arte no editor (" + distVista + ") ant=" + anterior + " nova=" + id); }
                }
            }
            @Override public void run() {
                if (!id.equals(envioId) || rodando) return;
                if (trocandoConta) { envioId = ""; return; }   // conta errada: a troca reabre a arte nova
                long ag = System.currentTimeMillis();
                AccessibilityNodeInfo r = raiz();
                boolean ig = r != null && IG.contentEquals(r.getPackageName() == null ? "" : r.getPackageName());
                boolean recusou = (ag - descarteEm < 3500) || (ig && achar(r, DESCARTE, false) != null);
                boolean ed0 = ig && achar(r, new String[]{"Seus stories", "Adicione uma legenda", "Add a caption"}, false) != null;
                if (comparar && ed0 && ag <= fim) {
                    if (vistoDesde == 0) vistoDesde = ag;
                    if (!comparando && !vigiando && ag - vistoDesde > 1200 && ag - comparadoEm > 1100) {
                        comparando = true;
                        qualArte(anterior, id, this::resposta);
                    }
                    hEnvio.postDelayed(this, 300);
                    return;
                }
                if (!ed0) vistoDesde = 0;
                boolean editor = ed0 && ag - descarteEm > 1500;
                if (editor) {
                    if (editorDesde == 0) editorDesde = ag;
                    if (ag - editorDesde > 1500) { envioId = ""; return; }   // a arte nova abriu no editor
                } else editorDesde = 0;
                if (recusou && ag - ultimoEnvio > 4000) {
                    if (!avisou) { avisou = true; toastCurto("Stories Achados: o story anterior ainda está enviando. Já abro esta arte, aguarde…"); }
                    ultimoEnvio = ag;
                    reenvios++;
                    try { abrirLink(Uri.parse("achadosstory://" + id + "?fila=1")); } catch (Exception ignored) { }
                }
                if (ag > fim) {
                    envioId = "";
                    if (reenvios > 0 || !editor) abrirLink(forcar);   // não abriu: faz como antes (fecha e abre)
                    return;
                }
                hEnvio.postDelayed(this, 300);
            }
        }, 1200);
    }

    // ---------- 1.44: story anterior ficou aberto no editor, sem enviar -> publica e depois abre o novo ----------
    static final long PENDENTE_VALE = 6L * 3600000L;
    static volatile boolean editorAberto = false;   // a última tela vista do Instagram era o editor do Stories
    volatile boolean vendoEditor = false;
    final Handler hEditor = new Handler(Looper.getMainLooper());
    String novaDepois = null;
    Uri forcarDepois = null;
    String distVista = "";

    void olharEditor() {
        vendoEditor = false;
        if (rodando) return;
        try {
            if (System.currentTimeMillis() - Main.abertaEm(this) > PENDENTE_VALE) { editorAberto = false; return; }
            AccessibilityNodeInfo r = raiz();
            if (r == null || !IG.contentEquals(r.getPackageName() == null ? "" : r.getPackageName())) return;   // saiu do Instagram: vale o que viu por último
            if (temTexto(r, "Seus stories")) editorAberto = true;
            else if (editorAberto && temTexto(r, "Perfil")) editorAberto = false;   // voltou ao início: enviou ou descartou
        } catch (Exception ignored) { }
    }

    static boolean temTexto(AccessibilityNodeInfo r, String t) {
        if (r == null) return false;
        List<AccessibilityNodeInfo> l = r.findAccessibilityNodeInfosByText(t);
        if (l != null) for (AccessibilityNodeInfo n : l) if (n != null && n.isVisibleToUser()) return true;
        return false;
    }

    interface Qual { void r(int qual); }
    volatile boolean figurinhaNaTela = false;

    /** tira um print do editor e compara com os arquivos das duas artes (guardados pelo app) */
    @android.annotation.SuppressLint("NewApi")
    void qualArte(String anterior, String nova, Qual cb) {
        distVista = "sem print";
        final Rect a = areaArte();
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult s) {
                    new Thread(() -> {
                        int q = ArteTela.NAO_SEI;
                        boolean fig = false;
                        try {
                            android.hardware.HardwareBuffer hb = s.getHardwareBuffer();
                            android.graphics.Bitmap bm = android.graphics.Bitmap.wrapHardwareBuffer(hb, s.getColorSpace());
                            android.graphics.Bitmap c = bm.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                            hb.close();
                            android.graphics.Bitmap b1 = arquivoArte(anterior), b2 = arquivoArte(nova);
                            if (b1 == null || b2 == null) distVista = "sem arquivo: " + (b1 == null ? anterior : nova);
                            else {
                                int[] pt = pixels(c), p1 = pixels(b1), p2 = pixels(b2);
                                // a arte ocupa a largura toda; se a proporção for diferente, fica centralizada na vertical
                                float alt = a.width() * b1.getHeight() / (float) b1.getWidth(), topo = a.exactCenterY() - alt / 2;
                                float[] st = ArteTela.assinatura(pt, c.getWidth(), c.getHeight(), a.left, topo, a.right, topo + alt);
                                float[] s1 = ArteTela.assinatura(p1, b1.getWidth(), b1.getHeight(), 0, 0, b1.getWidth(), b1.getHeight());
                                float[] s2 = ArteTela.assinatura(p2, b2.getWidth(), b2.getHeight(), 0, 0, b2.getWidth(), b2.getHeight());
                                q = ArteTela.qual(st, s1, s2);
                                float br = ArteTela.brancoNovo(pt, c.getWidth(), c.getHeight(), a.left, topo, a.right, topo + alt, p1, b1.getWidth(), b1.getHeight());
                                fig = br > ArteTela.TEM_FIGURINHA;
                                distVista = String.format(Locale.US, "ant %.1f nova %.1f branco %.3f area %s", ArteTela.distancia(st, s1), ArteTela.distancia(st, s2), br, a.toShortString());
                            }
                        } catch (Throwable e) { distVista = "erro " + e; }
                        final int fq = q;
                        figurinhaNaTela = fig;
                        hEnvio.post(() -> cb.r(fq));
                    }).start();
                }
                @Override public void onFailure(int code) { distVista = "print falhou " + code; hEnvio.post(() -> cb.r(ArteTela.NAO_SEI)); }
            });
        } catch (Exception e) { distVista = "print erro " + e; hEnvio.post(() -> cb.r(ArteTela.NAO_SEI)); }
    }

    static int[] pixels(android.graphics.Bitmap b) {
        int[] p = new int[b.getWidth() * b.getHeight()];
        b.getPixels(p, 0, b.getWidth(), 0, 0, b.getWidth(), b.getHeight());
        return p;
    }

    android.graphics.Bitmap arquivoArte(String id) {
        for (String x : new String[]{".jpg", ".png"}) {
            java.io.File f = new java.io.File(getCacheDir(), "story_" + id + x);
            if (f.length() < 1000) continue;
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = 2;
            return android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
        }
        return null;
    }

    /** a arte anterior está NA TELA, no editor: usa os mesmos passos da fila para publicar só ela */
    void publicarAnterior(String anterior, String nova, Uri forcar) {
        if (rodando) return;
        String[] m = Main.ler(new java.io.File(getCacheDir(), "story_" + anterior + ".txt")).split("\n", 2);
        String link = m.length == 2 ? m[1].trim() : "";
        boolean fig = figurinhaNaTela || figNo() != null;
        if (!fig && link.isEmpty()) { enviarInfo("anterior sem figurinha e sem link: " + anterior); return; }
        itens.clear();
        itens.add(new String[]{anterior, link});
        nums.clear();
        idx = 0;
        feitosNaRodada = 0;
        diaInicio = hoje();
        atualId = anterior;
        atualLink = link;
        novaDepois = nova;
        forcarDepois = forcar;
        rodando = true;
        geracao++;
        toastCurto("Stories Achados: publicando o story anterior, que ficou aberto. Já abro o novo…");
        enviarInfo("publicando a anterior " + anterior + " antes de " + nova + " (" + distVista + ", figurinha " + fig + ")");
        if (fig) passoPublicar(); else passoFigurinha();
    }

    /** a anterior foi publicada: abre a nova sem fechar o Instagram (ele ainda está enviando) */
    void fimAnterior() {
        final String nova = novaDepois, feita = atualId;
        final Uri f = forcarDepois;
        novaDepois = null;
        rodando = false;
        geracao++;
        h.removeCallbacksAndMessages(null);
        editorAberto = false;
        status(feita + " publicada ✅ (estava aberta no Instagram). Abrindo " + nova + "…");
        enviarInfo("anterior " + feita + " publicada; abrindo " + nova);
        hEnvio.postDelayed(() -> {
            if (rodando) return;
            abrirLink(Uri.parse("achadosstory://" + nova + "?fila=1"));
            vigiarEnvioAnterior(nova, "", f);
        }, 3500);
    }

    void desmarcar(String id) {
        Set<String> s = postados(this);
        if (s.remove(id)) prefs(this).edit().putStringSet("postados", s).apply();
    }

    /** registro curto (só texto, sem print) para conferir de fora se o recurso funcionou */
    void enviarInfo(String msg) {
        final String t = "1.44 " + new SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(new Date()) + " | " + msg;
        new Thread(() -> {
            java.net.HttpURLConnection c = null;
            try {
                c = (java.net.HttpURLConnection) new java.net.URL(Main.BASE + "/diag?n=pend&k=" + MlCupom.K).openConnection();
                c.setDoOutput(true); c.setRequestMethod("POST"); c.setConnectTimeout(8000); c.setReadTimeout(10000);
                c.getOutputStream().write(t.getBytes("UTF-8"));
                c.getResponseCode();
            } catch (Exception ignored) { } finally { if (c != null) c.disconnect(); }
        }).start();
    }

    // ---------- avisos que param tudo ----------
    static final String[] AVISOS = {"Descartar foto", "Descarte a mídia", "Não foi possível concluir", "bloquead",
            "Tente novamente mais tarde", "Try again later", "Action blocked", "Couldn't complete"};

    void checarAvisos(AccessibilityNodeInfo r) {
        if (!IG.contentEquals(r.getPackageName() == null ? "" : r.getPackageName())) return;
        for (String a : AVISOS) {
            if (achar(r, new String[]{a}, false) != null) {
                parar("O Instagram mostrou \"" + a + "\" em " + atualId + ". Fila parada — só continue depois de conferir.");
                return;
            }
        }
    }

    // ---------- espera por elementos (sondagem a cada 300 ms) ----------
    interface Achou { void ok(AccessibilityNodeInfo n); }

    void esperar(String[] textos, long limite, Achou ok, Runnable falha) { esperar(textos, limite, false, ok, falha); }

    void esperar(String[] textos, long limite, boolean exato, Achou ok, Runnable falha) {
        final long g = geracao, fim = System.currentTimeMillis() + limite;
        Runnable t = new Runnable() {
            @Override public void run() {
                if (!rodando || g != geracao) return;
                AccessibilityNodeInfo r = raiz();
                if (r != null) {
                    checarAvisos(r);
                    if (!rodando) return;
                    AccessibilityNodeInfo n = IG.contentEquals(r.getPackageName() == null ? "" : r.getPackageName()) ? achar(r, textos, exato) : null;
                    if (n != null) { ok.ok(n); return; }
                }
                if (System.currentTimeMillis() > fim) { falha.run(); return; }
                h.postDelayed(this, 300);
            }
        };
        h.postDelayed(t, 300);
    }

    void esperarSumir(String[] textos, long limite, Runnable ok, Runnable falha) {
        final long g = geracao, fim = System.currentTimeMillis() + limite;
        Runnable t = new Runnable() {
            @Override public void run() {
                if (!rodando || g != geracao) return;
                AccessibilityNodeInfo r = raiz();
                if (r != null) { checarAvisos(r); if (!rodando) return; }
                boolean ainda = r != null && IG.contentEquals(r.getPackageName() == null ? "" : r.getPackageName()) && achar(r, textos, false) != null;
                if (!ainda) { ok.run(); return; }
                if (System.currentTimeMillis() > fim) { falha.run(); return; }
                h.postDelayed(this, 300);
            }
        };
        h.postDelayed(t, 400);
    }

    void depois(long ms, Runnable r) {
        final long g = geracao;
        h.postDelayed(() -> { if (rodando && g == geracao) r.run(); }, ms);
    }

    long faixa(int a, int b) { return a + rnd.nextInt(Math.max(1, b - a)); }

    // ---------- 1.16: cupom do Mercado Livre ----------
    long mlUltimo = 0;
    static final String[] ML_ABRIR = {"adicionar cupom", "inserir código", "inserir codigo", "ingresar código", "ingresar codigo",
            "tenho um código", "tenho um codigo", "adicionar código", "adicionar codigo", "resgatar cupom"};
    static final String[] ML_BOTAO = {"Adicionar", "Aplicar", "Resgatar", "Usar cupom", "Confirmar", "Agregar", "Ativar"};
    static final String[] ML_OK = {"cupom adicionado", "cupom ativado", "cupom aplicado", "adicionamos", "já tem esse cupom",
            "já tem este cupom", "ja tem esse cupom", "cupom resgatado"};
    static final String[] ML_ERRO = {"inválido", "invalido", "não existe", "nao existe", "expirou", "expirado", "esgotado",
            "não é válido", "nao e valido", "não está disponível", "nao esta disponivel", "não foi possível", "nao foi possivel"};

    void mlTentar() {
        long ag = System.currentTimeMillis();
        if (ag - mlUltimo < 600) return;
        mlUltimo = ag;
        SharedPreferences p = MlCupom.p(this);
        String fila = p.getString("fila", "");
        if (fila.isEmpty()) return;
        String[] cods = fila.split(",");
        String cod = cods[0];
        if (ag - p.getLong("em", 0) > MlCupom.VALIDADE) { mlProximo(p, cods, false, "tempo esgotado"); return; }
        AccessibilityNodeInfo r = raiz();
        if (r == null) return;
        int etapa = p.getInt("etapa", 0);
        if (etapa == 2) {
            if (achar(r, ML_OK, false) != null) { mlProximo(p, cods, true, ""); return; }
            AccessibilityNodeInfo er = achar(r, ML_ERRO, false);
            if (er != null) {
                CharSequence t = er.getText() != null ? er.getText() : er.getContentDescription();
                mlProximo(p, cods, false, t == null ? "recusado" : t.toString()); return;
            }
            if (ag - p.getLong("etapaEm", 0) > 15000) { mlProximo(p, cods, false, "sem confirmação do ML"); }
            return;
        }
        List<AccessibilityNodeInfo> ed = editaveis(r);
        if (etapa == 0) {
            AccessibilityNodeInfo campo = mlCampo(ed, p.getBoolean("abriu", false));
            if (campo != null) {
                if (escrever(campo, cod)) p.edit().putInt("etapa", 1).putLong("etapaEm", ag).apply();
                return;
            }
            if (ag - p.getLong("etapaEm", 0) > 3000) {
                AccessibilityNodeInfo ab = achar(r, ML_ABRIR, false);
                if (ab != null) { clicar(ab); p.edit().putLong("etapaEm", ag).putBoolean("abriu", true).apply(); }
            }
            return;
        }
        // etapa 1: código escrito -> toca no botão de confirmar
        if (ag - p.getLong("etapaEm", 0) < 800) return;
        AccessibilityNodeInfo bt = achar(r, ML_BOTAO, true);
        if (bt != null) { clicar(bt); p.edit().putInt("etapa", 2).putLong("etapaEm", ag).apply(); }
        else if (ag - p.getLong("etapaEm", 0) > 10000) mlProximo(p, cods, false, "não achei o botão de adicionar");
    }

    void toastCurto(String s) { h.post(() -> Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show()); }

    /** 1.18: a cada 60 s busca cupons ML novos do robô e adiciona numa página INVISÍVEL (não abre o app do ML) */
    MlWeb mlWeb;
    MlWeb ml() { if (mlWeb == null) mlWeb = new MlWeb(this); return mlWeb; }
    ShopeeCupom shopee;
    ShopeeCupom shp() { if (shopee == null) shopee = new ShopeeCupom(this); return shopee; }
    void mlLaco() {
        if (eu != this) return;
        // 1.38: busca a fila também com a TELA APAGADA (antes só com a tela ligada -> "o celular não pegou a tempo")
        hMl.postDelayed(this::mlLaco, telaLigada() ? 20000 : 45000);
        mlBuscar();
    }

    /** 1.39: acorda o celular (Doze) e busca a fila na hora: notificação do Telegram ou alarme do sistema */
    long ultimoAcordar = 0;
    void mlAcordar() {
        long ag = System.currentTimeMillis();
        if (ag - ultimoAcordar < 4000) return;
        ultimoAcordar = ag;
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            android.os.PowerManager.WakeLock w = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "stories:mlq");
            w.acquire(30000);   // segura o celular acordado enquanto busca (o MlWeb pega o dele se tiver cupom)
        } catch (Exception ignored) { }
        hMl.post(this::mlBuscar);
        hMl.postDelayed(this::mlBuscar, 12000);   // a fila pode chegar alguns segundos depois da notificação
    }

    void mlBuscar() {
        if (eu != this) return;
        try {
            MlCupom.p(this).edit().remove("fila").apply();   // limpa trabalho antigo da 1.17
            if (ml().ocupado() || shp().ocupado()) return;
            new Thread(() -> {
                List<String[]> cods = MlCupom.pendentes3();
                if (cods.isEmpty()) return;
                List<String> ml = new ArrayList<>(), sh = new ArrayList<>();
                for (String[] c : cods) ("shopee".equals(c[1]) ? sh : ml).add(c[0]);
                if (!ml.isEmpty()) hMl.post(() -> ml().rodar(ml));
                if (!sh.isEmpty()) hMl.post(() -> shp().rodar(sh));   // 1.36: cupom Shopee (Meus Cupons -> Inserir código)
            }).start();
        } catch (Exception ignored) { }
    }

    boolean telaLigada() {
        try { return ((android.os.PowerManager) getSystemService(POWER_SERVICE)).isInteractive(); } catch (Exception e) { return false; }
    }

    boolean telaLivre() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            return pm.isInteractive() && !km.isKeyguardLocked();
        } catch (Exception e) { return false; }
    }

    /** campo do código: nunca a barra de endereço nem a busca de produtos */
    static AccessibilityNodeInfo mlCampo(List<AccessibilityNodeInfo> ed, boolean abriu) {
        AccessibilityNodeInfo generico = null;
        for (AccessibilityNodeInfo n : ed) {
            String id = n.getViewIdResourceName() == null ? "" : n.getViewIdResourceName().toLowerCase(Locale.ROOT);
            String t = ((n.getText() == null ? "" : n.getText()) + " " + (android.os.Build.VERSION.SDK_INT >= 26 && n.getHintText() != null ? n.getHintText() : "") + " "
                    + (n.getContentDescription() == null ? "" : n.getContentDescription())).toLowerCase(Locale.ROOT);
            if (id.contains("url") || id.contains("location") || id.contains("search") || id.contains("omnibox")
                    || t.contains("buscar") || t.contains("pesquis") || t.contains("search") || t.contains("http")) continue;
            if (t.contains("cód") || t.contains("codigo") || t.contains("cupom") || t.contains("cupón")) return n;
            if (generico == null) generico = n;
        }
        return abriu ? generico : null;
    }

    void mlProximo(SharedPreferences p, String[] cods, boolean ok, String motivo) {
        String cod = cods[0];
        toastCurto(ok ? "✅ Cupom " + cod + " adicionado no ML" : "⚠️ Celular não conseguiu adicionar o cupom " + cod + " no ML");
        MlCupom.informar(cod, ok, motivo);
        StringBuilder resto = new StringBuilder();
        for (int i = 1; i < cods.length; i++) { if (resto.length() > 0) resto.append(","); resto.append(cods[i]); }
        if (resto.length() == 0) {
            boolean auto = p.getBoolean("auto", false);
            p.edit().remove("fila").remove("abriu").remove("auto").apply();
            if (auto) h.postDelayed(() -> { try { performGlobalAction(GLOBAL_ACTION_BACK); } catch (Exception ignored) { } }, 1500);   // volta ao que você estava usando
            return;
        }
        String prox = resto.toString().split(",")[0];
        MlCupom.copiar(this, prox);
        p.edit().putString("fila", resto.toString()).putLong("em", System.currentTimeMillis()).putInt("etapa", 0).putLong("etapaEm", 0).putBoolean("abriu", false).apply();
        // recarrega a página de cupons para o próximo código
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(MlCupom.URL_ML));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception ignored) { }
    }

    // ---------- leitura da tela ----------
    AccessibilityNodeInfo raiz() {
        // 1.21: procura a janela do Instagram entre todas (a janela "ativa" pode ser outra: aviso "Copiado", teclado, tela dividida)
        try {
            AccessibilityNodeInfo a = getRootInActiveWindow();
            if (a != null && IG.contentEquals(a.getPackageName() == null ? "" : a.getPackageName())) return a;
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r != null && IG.contentEquals(r.getPackageName() == null ? "" : r.getPackageName())) return r;
            }
            return a;
        } catch (Exception e) { return null; }
    }

    /** procura por texto OU descrição (sem diferenciar maiúsculas). exato = texto inteiro igual. */
    static AccessibilityNodeInfo achar(AccessibilityNodeInfo n, String[] alvos, boolean exato) {
        if (n == null) return null;
        try {
            String t = n.getText() == null ? "" : n.getText().toString().trim().toLowerCase(Locale.ROOT);
            String d = n.getContentDescription() == null ? "" : n.getContentDescription().toString().trim().toLowerCase(Locale.ROOT);
            if (android.os.Build.VERSION.SDK_INT >= 26 && n.getHintText() != null) d = d + " " + n.getHintText().toString().trim().toLowerCase(Locale.ROOT);
            if (n.isVisibleToUser()) for (String a : alvos) {   // 1.22: só o que está de fato na tela
                String x = a.toLowerCase(Locale.ROOT);
                if (exato ? (t.equals(x) || d.trim().equals(x)) : (t.contains(x) || d.contains(x))) return n;
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo r = achar(n.getChild(i), alvos, exato);
                if (r != null) return r;
            }
        } catch (Exception ignored) { }
        return null;
    }

    static List<AccessibilityNodeInfo> editaveis(AccessibilityNodeInfo n) {
        List<AccessibilityNodeInfo> l = new ArrayList<>();
        if (n == null || !IG.contentEquals(n.getPackageName() == null ? "" : n.getPackageName())) return l;   // 1.22: só escreve dentro do Instagram
        juntarEditaveis(n, l);
        return l;
    }

    static void juntarEditaveis(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> l) {
        if (n == null) return;
        try {
            if (n.isEditable()) l.add(n);
            for (int i = 0; i < n.getChildCount(); i++) juntarEditaveis(n.getChild(i), l);
        } catch (Exception ignored) { }
    }

    static String semEsquema(String s) { return s.trim().replaceFirst("^https?://", "").replaceAll("/+$", ""); }

    // ---------- 1.35: conta do Instagram sempre @achadosfutrica ----------
    // Só troca quando a foto em "Seus stories" (editor do Stories) NÃO é a do Achados Futrica (logo roxo/azul).
    static final String CONTA = "achadosfutrica";
    volatile boolean trocandoConta = false, vigiando = false;
    final Handler hConta = new Handler(Looper.getMainLooper());   // separado: parar() da fila não mata a troca
    String corVista = "";

    void abrirLink(Uri u) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, u);
            i.setPackage(getPackageName());
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception ignored) { }
    }

    /** botão "Seus stories" do editor do Stories */
    AccessibilityNodeInfo botaoSeusStories(AccessibilityNodeInfo r) {
        if (r == null || !IG.contentEquals(r.getPackageName() == null ? "" : r.getPackageName())) return null;
        return achar(r, new String[]{"Seus stories", "Your story"}, true);
    }

    /** post pelo botão (fora da fila): espera o editor abrir e confere a foto */
    void vigiarConta(Uri volta) {
        if (vigiando || trocandoConta || rodando) return;
        vigiando = true;
        final long fim = System.currentTimeMillis() + 30000;
        hConta.postDelayed(new Runnable() {
            @Override public void run() {
                if (System.currentTimeMillis() > fim) { vigiando = false; return; }
                AccessibilityNodeInfo b = botaoSeusStories(raiz());
                if (b == null) { hConta.postDelayed(this, 400); return; }
                hConta.postDelayed(() -> fotoDaConta(3, tipo -> {
                    vigiando = false;
                    if (tipo == 2) garantirConta(() -> abrirLink(volta));   // não é o Futrica: troca e reabre
                    else if (tipo == 0) enviarDiagnostico("conta: nao deu para ver a foto (" + corVista + ")");
                    // tipo 1 = Futrica: não faz nada
                }), 700);
            }
        }, 600);
    }

    /** fila: editor aberto -> confere a foto antes das figurinhas */
    void conferirContaFila(boolean depoisDaTroca) {
        if (!rodando) return;
        final long g = geracao;
        fotoDaConta(3, tipo -> {
            if (!rodando || g != geracao) return;
            if (tipo == 2 && !depoisDaTroca) {
                status("Conta errada no Instagram: trocando para " + CONTA + "…");
                garantirConta(() -> { if (rodando && g == geracao) abrirAtualJa(true); });
            } else passoFigurinha();
        });
    }

    interface Tipo { void r(int tipo); }   // 0 = não deu para ver, 1 = Futrica, 2 = outra conta

    /** tira um print e olha a cor média da foto redonda à esquerda de "Seus stories" */
    void fotoDaConta(int tentativas, Tipo cb) {
        AccessibilityNodeInfo bt = botaoSeusStories(raiz());
        if (bt == null || android.os.Build.VERSION.SDK_INT < 30) { cb.r(0); return; }
        Rect b = new Rect();
        bt.getBoundsInScreen(b);
        final int cx = b.left + Math.round(b.width() * 0.21f), cy = b.centerY(), rad = Math.max(6, Math.round(b.width() * 0.045f));
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult s) {
                    int tipo = 0;
                    try {
                        android.hardware.HardwareBuffer hb = s.getHardwareBuffer();
                        android.graphics.Bitmap bm = android.graphics.Bitmap.wrapHardwareBuffer(hb, s.getColorSpace());
                        android.graphics.Bitmap c = bm.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                        hb.close();
                        long R = 0, G = 0, B = 0, n = 0;
                        for (int x = cx - rad; x <= cx + rad; x++) for (int y = cy - rad; y <= cy + rad; y++) {
                            if ((x - cx) * (x - cx) + (y - cy) * (y - cy) > rad * rad || x < 0 || y < 0 || x >= c.getWidth() || y >= c.getHeight()) continue;
                            int p = c.getPixel(x, y);
                            R += (p >> 16) & 255; G += (p >> 8) & 255; B += p & 255; n++;
                        }
                        if (n > 20) {
                            int r = (int) (R / n), gg = (int) (G / n), bb = (int) (B / n);
                            corVista = r + "," + gg + "," + bb;
                            int mx = Math.max(r, Math.max(gg, bb)), mn = Math.min(r, Math.min(gg, bb));
                            if (bb > r + 25 && bb > gg + 40) tipo = 1;          // logo roxo/azul do Achados Futrica
                            else if (mx - mn >= 20) tipo = 2;                   // foto colorida de outra conta
                            else tipo = 0;                                      // cinza: foto ainda carregando
                        }
                    } catch (Exception e) { corVista = "erro " + e; }
                    if (tipo == 0 && tentativas > 1) { hConta.postDelayed(() -> fotoDaConta(tentativas - 1, cb), 600); return; }
                    cb.r(tipo);
                }
                @Override public void onFailure(int code) {
                    corVista = "print falhou " + code;
                    if (tentativas > 1) hConta.postDelayed(() -> fotoDaConta(tentativas - 1, cb), 600);
                    else cb.r(0);
                }
            });
        } catch (Exception e) { corVista = "print erro " + e; cb.r(0); }
    }

    /** abre o Instagram, segura o botão do perfil (lista de contas) e toca em achadosfutrica. Depois chama "depois".
     *  Se algo não aparecer a tempo, segue assim mesmo (nunca trava a postagem) e manda o diagnóstico. */
    void garantirConta(Runnable depois) {
        if (trocandoConta) return;   // toque repetido enquanto já está trocando
        trocandoConta = true;
        final long fim = System.currentTimeMillis() + 15000;
        final boolean[] feito = {false};
        final Runnable acabar = () -> {
            if (feito[0]) return;
            feito[0] = true;
            trocandoConta = false;
            hConta.removeCallbacksAndMessages(null);
            depois.run();
        };
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(IG);
            if (i == null) { acabar.run(); return; }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);   // sai do editor e vai ao início
            startActivity(i);
        } catch (Exception e) { acabar.run(); return; }
        final String[] ADD = {"Adicionar conta", "Add Instagram account", "Add account"};
        hConta.postDelayed(new Runnable() {
            int fase = 0;
            long t0 = 0;
            @Override public void run() {
                if (feito[0]) return;
                long ag = System.currentTimeMillis();
                AccessibilityNodeInfo r = raiz();
                boolean ig = r != null && IG.contentEquals(r.getPackageName() == null ? "" : r.getPackageName());
                if (ag > fim) { enviarDiagnostico("conta: tempo esgotado na fase " + fase); acabar.run(); return; }
                if (fase == 0) {                       // 1) aba do perfil (canto de baixo) -> segurar
                    AccessibilityNodeInfo p = ig ? abaPerfil(r) : null;
                    if (p != null) { segurar(p); fase = 1; t0 = ag; hConta.postDelayed(this, 900); return; }
                } else if (fase == 1) {                // 2) lista de contas aberta -> tocar em achadosfutrica
                    AccessibilityNodeInfo add = ig ? achar(r, ADD, false) : null;
                    AccessibilityNodeInfo c = ig ? achar(r, new String[]{CONTA}, true) : null;
                    if (add != null && c != null) { clicar(c); fase = 2; hConta.postDelayed(this, 1800); return; }
                    if (ag - t0 > 4000) { enviarDiagnostico("conta: a lista de contas nao abriu"); acabar.run(); return; }
                } else {                               // 3) se a lista ainda está aberta (já era essa conta), fecha
                    AccessibilityNodeInfo add = ig ? achar(r, ADD, false) : null;
                    if (add != null) performGlobalAction(GLOBAL_ACTION_BACK);
                    hConta.postDelayed(acabar, add != null ? 700 : 200);
                    return;
                }
                hConta.postDelayed(this, 300);
            }
        }, 1200);
    }

    /** botão do perfil na barra de baixo do Instagram ("Perfil"/"Profile") */
    AccessibilityNodeInfo abaPerfil(AccessibilityNodeInfo r) {
        Rect ja = areaIG();   // 1.37: tela dividida
        java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
        q.add(r);
        int k = 0;
        while (!q.isEmpty() && k++ < 2000) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            try {
                String d = n.getContentDescription() == null ? "" : n.getContentDescription().toString().trim().toLowerCase(Locale.ROOT);
                if ((d.equals("perfil") || d.equals("profile")) && n.isVisibleToUser()) {
                    Rect b = new Rect();
                    n.getBoundsInScreen(b);
                    if (b.centerY() > ja.top + ja.height() * 0.8f) return n;
                }
                for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
            } catch (Exception ignored) { }
        }
        return null;
    }

    /** toque longo no centro do elemento */
    void segurar(AccessibilityNodeInfo n) {
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        Path p = new Path();
        p.moveTo(b.exactCenterX(), b.exactCenterY());
        dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 900)).build(), null, null);
    }

    // ---------- ações ----------
    boolean escrever(AccessibilityNodeInfo campo, String texto) {
        try {
            campo.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            Bundle b = new Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, texto);
            if (campo.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) return true;
            return campo.performAction(AccessibilityNodeInfo.ACTION_PASTE);   // reserva: o app já copiou o link
        } catch (Exception e) {
            return false;
        }
    }

    void clicar(AccessibilityNodeInfo n) {
        // 1.22: toca no PRÓPRIO elemento achado (antes subia até um "pai" clicável, que na bandeja de figurinhas
        // podia ser outro item -> tocava em "Ativar notificações" em vez de "Link")
        if (n.isClickable() && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        DisplayMetrics dm = tela();
        if (r.width() <= 0 || r.height() <= 0 || r.centerX() < 0 || r.centerY() < 0 || r.centerX() > dm.widthPixels || r.centerY() > dm.heightPixels) {
            AccessibilityNodeInfo c = n.getParent();
            for (int i = 0; i < 2 && c != null && !c.isClickable(); i++) c = c.getParent();
            if (c != null && c.isClickable()) c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            return;
        }
        // toque dentro do botão, com pequena variação (não sempre no mesmo pixel)
        tocar(r.exactCenterX() + (rnd.nextFloat() - 0.5f) * r.width() * 0.3f,
                r.exactCenterY() + (rnd.nextFloat() - 0.5f) * r.height() * 0.3f);
    }

    /** 1.37: área da janela do Instagram na tela (em tela dividida ele ocupa só uma parte). Sem janela -> tela inteira. */
    Rect areaIG() {
        DisplayMetrics dm = tela();
        Rect cheia = new Rect(0, 0, dm.widthPixels, dm.heightPixels);
        try {
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null || !IG.contentEquals(r.getPackageName() == null ? "" : r.getPackageName())) continue;
                Rect b = new Rect();
                w.getBoundsInScreen(b);
                if (b.width() > dm.widthPixels / 4 && b.height() > dm.heightPixels / 4) return b;
            }
        } catch (Exception ignored) { }
        return cheia;
    }

    DisplayMetrics tela() {
        DisplayMetrics dm = new DisplayMetrics();
        try { ((WindowManager) getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm); }
        catch (Exception e) { dm = getResources().getDisplayMetrics(); }
        return dm;
    }

    void tocarPct(float px, float py) {
        Rect a = areaIG();   // 1.37: % da janela do Instagram (tela dividida), não da tela inteira
        tocar(a.left + a.width() * (px + (rnd.nextFloat() - 0.5f) * 0.02f), a.top + a.height() * (py + (rnd.nextFloat() - 0.5f) * 0.01f));
    }

    void tocar(float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 60 + rnd.nextInt(60))).build(), null, null);
    }

    void arrastar(float x0, float y0, float x1, float y1, long dur) {
        Path p = new Path();
        p.moveTo(x0, y0);
        float mx = (x0 + x1) / 2 + (rnd.nextFloat() - 0.5f) * 40, my = (y0 + y1) / 2;
        p.quadTo(mx, my, x1, y1);   // caminho levemente curvo, como um dedo
        dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, dur)).build(), null, null);
    }
}
