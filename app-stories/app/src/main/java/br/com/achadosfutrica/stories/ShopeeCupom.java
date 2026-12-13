package br.com.achadosfutrica.stories;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 1.36 (13/12): cupom da Shopee aplicado pelo celular.
 * Abre https://s.shopee.com.br/3qNn0AwQvy no app da Shopee ("Meus Cupons"), toca em "Inserir código",
 * escreve o código e confirma. Lê a resposta (tela e aviso rápido/toast):
 *   resgatado -> ok · esgotado -> avisa na hora · erro/sem resposta -> avisa (o robô manda os códigos para copiar).
 * Depois volta para o app em que você estava. Não mexe no Stories nem no cupom ML.
 */
public class ShopeeCupom {
    static final String PK = "com.shopee.br";
    static final String URL = "https://s.shopee.com.br/3qNn0AwQvy";
    static final long POR_CODIGO = 35000;
    static final long PASSO = 700;
    static final String[] BOTOES = {"resgatar", "salvar", "confirmar", "aplicar", "adicionar", "enviar", "usar", "ok"};
    static final String[] OKS = {"resgatado", "resgatou", "cupom salvo", "salvo com sucesso", "adicionado", "com sucesso", "já possui", "ja possui", "já resgat", "ja resgat", "já foi resgatado", "ja foi resgatado", "já tem", "ja tem"};
    static final String[] ESG = {"esgotad", "esgotou", "acabou", "limite", "indisponível", "indisponivel", "não há mais", "nao ha mais", "todos os cupons foram"};
    static final String[] ERS = {"inválido", "invalido", "não existe", "nao existe", "expirad", "não encontrado", "nao encontrado", "incorreto", "não é válido", "nao e valido", "não pode", "nao pode", "não foi possível", "nao foi possivel", "tente novamente", "não está disponível", "nao esta disponivel"};

    final Postador sv;
    final Handler h = new Handler(Looper.getMainLooper());
    final List<String> fila = new ArrayList<>();
    String atual = null;
    long inicio = 0, etapaEm = 0, limite = 0;
    int etapa = 0, geracao = 0;
    String base = "";
    volatile String toast = "";

    ShopeeCupom(Postador s) { sv = s; }

    boolean ocupado() { return atual != null || !fila.isEmpty(); }

    void rodar(List<String> cods) {
        for (String c : cods) if (!fila.contains(c) && !c.equals(atual)) fila.add(c);
        if (limite == 0) limite = System.currentTimeMillis() + 240000;    // a fila espera no máximo 4 min (ex.: Stories postando)
        if (atual == null) h.post(this::proximo);
    }

    /** aviso rápido (toast) da Shopee: chega pelo onAccessibilityEvent */
    void aviso(CharSequence t) { if (atual != null && t != null) toast = toast + " " + t.toString().toLowerCase(Locale.ROOT); }

    void proximo() {
        if (fila.isEmpty()) { atual = null; limite = 0; voltar(0); return; }
        if (!sv.telaLivre()) { falharTodos("celular bloqueado"); return; }
        if (sv.rodando) {                                    // Stories postando: espera um pouco (sem atrapalhar)
            if (System.currentTimeMillis() > limite) { falharTodos("celular ocupado postando os stories"); return; }
            h.postDelayed(this::proximo, 5000);
            return;
        }
        atual = fila.remove(0);
        inicio = System.currentTimeMillis();
        etapa = 0; etapaEm = inicio; base = ""; toast = "";
        final int g = ++geracao;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(URL));
            i.setPackage(PK);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            sv.startActivity(i);
        } catch (Exception e) { terminar(false, "app da Shopee não encontrado"); return; }
        h.postDelayed(() -> passo(g), 2000);
    }

    void falharTodos(String m) {
        List<String> l = new ArrayList<>(fila);
        fila.clear();
        for (String c : l) MlCupom.informar(c, false, m);
        atual = null; limite = 0;
    }

    void terminar(boolean ok, String motivo) {
        String cod = atual;
        geracao++;
        if (cod != null) {
            if (!ok) diag(cod, motivo);
            MlCupom.informar(cod, ok, motivo);
        }
        atual = null;
        h.postDelayed(this::proximo, 1200);
    }

    AccessibilityNodeInfo raiz() {
        try {
            AccessibilityNodeInfo a = sv.getRootInActiveWindow();
            if (a != null && PK.contentEquals(a.getPackageName() == null ? "" : a.getPackageName())) return a;
            for (android.view.accessibility.AccessibilityWindowInfo w : sv.getWindows()) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r != null && PK.contentEquals(r.getPackageName() == null ? "" : r.getPackageName())) return r;
            }
        } catch (Exception ignored) { }
        return null;
    }

    static void textos(AccessibilityNodeInfo n, StringBuilder sb, int prof) {
        if (n == null || prof > 40) return;
        try {
            if (n.isVisibleToUser()) {
                if (n.getText() != null) sb.append(n.getText()).append(" | ");
                else if (n.getContentDescription() != null) sb.append(n.getContentDescription()).append(" | ");
            }
            for (int i = 0; i < n.getChildCount(); i++) textos(n.getChild(i), sb, prof + 1);
        } catch (Exception ignored) { }
    }

    static String texto(AccessibilityNodeInfo r) { StringBuilder sb = new StringBuilder(); textos(r, sb, 0); return sb.toString().toLowerCase(Locale.ROOT); }

    static int conta(String t, String p) { return t.split(java.util.regex.Pattern.quote(p), -1).length - 1; }

    /** palavra que apareceu agora (não estava na tela antes de confirmar) */
    String novo(String agora, String[] lista) {
        for (String p : lista) if (conta(agora, p) > conta(base, p)) {
            int k = agora.lastIndexOf(p);
            return agora.substring(Math.max(0, k - 50), Math.min(agora.length(), k + 70)).replace(" | ", " ").trim();
        }
        return null;
    }

    static AccessibilityNodeInfo campo(AccessibilityNodeInfo n) {
        if (n == null) return null;
        try {
            if (n.isEditable() && n.isVisibleToUser()) {
                String id = n.getViewIdResourceName() == null ? "" : n.getViewIdResourceName().toLowerCase(Locale.ROOT);
                if (!id.contains("search")) return n;
            }
            for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo r = campo(n.getChild(i)); if (r != null) return r; }
        } catch (Exception ignored) { }
        return null;
    }

    static AccessibilityNodeInfo botaoEm(AccessibilityNodeInfo n, AccessibilityNodeInfo fora, boolean comUsar) {
        if (n == null) return null;
        try {
            String t = ((n.getText() == null ? "" : n.getText()) + "").trim().toLowerCase(Locale.ROOT);
            String d = ((n.getContentDescription() == null ? "" : n.getContentDescription()) + "").trim().toLowerCase(Locale.ROOT);
            if (n.isVisibleToUser() && n.isEnabled() && !n.equals(fora) && !n.isEditable())
                for (String b : BOTOES) if ((comUsar || !b.equals("usar")) && (t.equals(b) || d.equals(b))) return n;
            for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo r = botaoEm(n.getChild(i), fora, comUsar); if (r != null) return r; }
        } catch (Exception ignored) { }
        return null;
    }

    /** botão de confirmar: primeiro perto do campo (até 5 níveis acima), depois na tela inteira (sem "Usar" dos cartões) */
    static AccessibilityNodeInfo botao(AccessibilityNodeInfo r, AccessibilityNodeInfo ed) {
        AccessibilityNodeInfo c = ed;
        for (int i = 0; i < 5 && c != null; i++) {
            c = c.getParent();
            AccessibilityNodeInfo b = botaoEm(c, ed, true);
            if (b != null) return b;
        }
        return botaoEm(r, ed, false);
    }

    void passo(int g) {
        if (g != geracao || atual == null) return;
        long ag = System.currentTimeMillis();
        if (ag - inicio > POR_CODIGO) { terminar(false, etapa == 0 ? "não achei o campo Inserir código" : etapa == 1 ? "não achei o botão de confirmar" : "sem resposta da Shopee"); return; }
        AccessibilityNodeInfo r = raiz();
        if (r == null) { h.postDelayed(() -> passo(g), PASSO); return; }
        try {
            if (etapa == 2) {
                String t = texto(r) + " " + toast;
                String m;
                if ((m = novo(t, ESG)) != null) { terminar(false, "esgotado: " + m); return; }
                if ((m = novo(t, OKS)) != null) { terminar(true, ""); return; }
                if ((m = novo(t, ERS)) != null) { terminar(false, m); return; }
                if (ag - etapaEm > 10000) { terminar(false, "sem resposta da Shopee"); return; }
            } else {
                AccessibilityNodeInfo ed = campo(r);
                if (ed == null) {
                    AccessibilityNodeInfo ins = Postador.achar(r, new String[]{"Inserir código", "Inserir codigo", "Adicionar código"}, false);
                    if (ins != null && ag - etapaEm > 1500) { sv.clicar(ins); etapaEm = ag; }
                } else if (etapa == 0 || !atual.equalsIgnoreCase(String.valueOf(ed.getText()).trim())) {
                    Bundle b = new Bundle();
                    b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, atual);
                    ed.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                    ed.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
                    etapa = 1; etapaEm = ag;
                } else if (ag - etapaEm > 700) {
                    AccessibilityNodeInfo bt = botao(r, ed);
                    if (bt != null) {
                        base = texto(r) + " " + toast;
                        toast = "";
                        sv.clicar(bt);
                        etapa = 2; etapaEm = ag;
                    }
                }
            }
        } catch (Exception ignored) { }
        h.postDelayed(() -> passo(g), PASSO);
    }

    /** volta para o app em que você estava (o app da Shopee foi aberto numa tarefa nova) */
    void voltar(int n) {
        if (n > 4 || atual != null) return;
        if (raiz() == null) return;
        try { sv.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK); } catch (Exception ignored) { }
        h.postDelayed(() -> voltar(n + 1), 600);
    }

    /** o que estava na tela quando falhou (para ajustar com a tela real da Shopee) */
    void diag(String cod, String motivo) {
        AccessibilityNodeInfo r = raiz();
        final String corpo = "cod=" + cod + " motivo=" + motivo + " etapa=" + etapa + "\ntoast=" + toast + "\nantes=" + base + "\nagora=" + (r == null ? "(sem tela da Shopee)" : texto(r));
        new Thread(() -> {
            java.net.HttpURLConnection c = null;
            try {
                c = (java.net.HttpURLConnection) new java.net.URL(Main.BASE + "/diag?n=shp&k=" + MlCupom.K).openConnection();
                c.setDoOutput(true); c.setRequestMethod("POST"); c.setConnectTimeout(8000); c.setReadTimeout(10000);
                c.getOutputStream().write(corpo.substring(0, Math.min(corpo.length(), 6000)).getBytes("UTF-8"));
                c.getResponseCode();
            } catch (Exception ignored) { } finally { if (c != null) c.disconnect(); }
        }).start();
    }
}
