package br.com.achadosfutrica.stories;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.net.UnknownHostException;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.List;

/**
 * Stories Achados 1.44 (31/12)
 *  - Story anterior ABERTO e não enviado (vídeo 31/12 10:46): ao tocar em "Postar no Stories" de outra arte, o
 *    Instagram voltava para o editor da anterior e ficava parado (o app achava que era a nova). Agora o app olha a
 *    tela, reconhece qual arte está ali, publica a ANTERIOR (põe a figurinha de link se faltar) e depois abre a NOVA.
 *    Nunca reabre a anterior: só publica se ela estiver na tela (a 1.40/1.41 repostavam o que já tinha saído).
 *
 * Stories Achados 1.42 (24/12)
 *  - Story anterior ainda ENVIANDO quando você toca em "Postar no Stories" de outra arte: o app fechava o
 *    Instagram (para limpar o editor antigo) e isso matava o envio do story anterior; ou o Instagram dizia
 *    "Descarte a mídia existente antes de importar outra". Agora, se a arte anterior foi aberta há menos de
 *    5 min, o app NÃO fecha o Instagram: manda a nova pelo caminho oficial e, se o Instagram ainda estiver
 *    enviando a anterior, espera e tenta de novo sozinho (até 40 s). O envio anterior termina normalmente.
 *    Só se mesmo assim não abrir, faz como antes (fecha e abre).
 *  - (1.40/1.41 desfeitas: elas repostavam a arte anterior, que já tinha sido postada.)
 *
 * Stories Achados 1.6 (08/12)
 *  - "precisa tocar 2 vezes": a 1.5 tirou todo aviso na tela enquanto baixava a arte (só avisava
 *    se desse erro). Quando o worker demorava alguns segundos para gerar/entregar a arte, a tela
 *    ficava parada (sem nada visível, só o "Copiado" do link) e a pessoa achava que não tinha
 *    funcionado, voltava pro Telegram e tocava de novo — aí sim abria na hora, porque a arte já
 *    tinha sido baixada em segundo plano pelo primeiro toque. Agora: 1) mostra um aviso curto
 *    ("Preparando o Stories…") assim que começa a baixar, para a pessoa saber que está
 *    funcionando e não tocar de novo; 2) se mesmo assim tocar de novo enquanto a primeira
 *    ainda está baixando a MESMA arte, não baixa tudo de novo (só reforça o aviso) — evita
 *    dois downloads ao mesmo tempo brigando pelo mesmo arquivo.
 *
 * Stories Achados 1.14 (10/12)
 *  - Postagem automática em fila (tela do ícone = Fila; serviço de acessibilidade = Postador).
 *    Quando a arte vem da fila (achadosstory://ID?fila=1), o app NÃO fecha o Instagram (fecharia o envio
 *    do story anterior). O botão "Postar no Stories" do Telegram continua igual.
 *
 * Stories Achados 1.13 (09/12) — revisão linha a linha
 *  - Download: as cópias do app gravavam no MESMO arquivo temporário (story_<id>.tmp) ao mesmo tempo e uma
 *    estragava a outra (o servidor via 3 downloads por toque). Agora cada download tem o seu temporário e a
 *    arte pronta nunca é apagada/trocada (o Instagram pode estar lendo).
 *  - Link: era copiado 3 vezes por toque (3 avisos "Copiado."). Agora 1 vez.
 *  - (No servidor: a página do link não abre mais o app pela 2ª vez quando o Telegram já abriu.)
 *
 * Stories Achados 1.12 (09/12)
 *  - Vídeo 12:39 (P20488): 1º toque mostrou "Preparando" 2x, "Copiado." e o Instagram NÃO abriu; 2º toque
 *    nada; só o 3º abriu. Causa: a 2ª entrega do mesmo toque FECHAVA o Instagram (killBackgroundProcesses)
 *    que a 1ª tinha acabado de abrir. Agora o Instagram só é fechado 1 vez por post (15 s): a entrega
 *    repetida nunca fecha o Instagram. E a trava de repetição caiu de 8 s para 4 s (o 2º toque de
 *    verdade, se precisar, funciona).
 *
 * Stories Achados 1.11 (09/12)
 *  - "Descarte a mídia existente" / câmera: o servidor e o vídeo confirmaram que CADA toque abre o app
 *    2 vezes (o Telegram passa pelo navegador, que entrega o link em dobro). As duas cópias mandavam a arte
 *    ao Instagram. Agora, na hora de mandar, se a mesma arte já foi mandada nos últimos 8 s,
 *    a entrega repetida só se fecha (o vigia da 1ª cópia ainda pode tentar de novo). A 1ª cópia nunca é bloqueada (diferente da 1.8, que travava na entrada).
 *
 * Stories Achados 1.10 (09/12)
 *  - Câmera em vez da arte quando o Instagram ainda estava enviando o Stories anterior: agora a arte vai
 *    pelo caminho OFICIAL da Meta (com.instagram.share.ADD_TO_STORY + ID do app "Histórias de Achados
 *    Futrica" 1184200434028513), feito para funcionar com o Instagram já aberto. Se o Instagram não
 *    aceitar esse caminho, usa o de antes automaticamente.
 *
 * Stories Achados 1.9 (09/12): volta EXATAMENTE ao código da 1.7 (a 1.8 travou: não abria o Instagram).
 *
 * Stories Achados 1.7 (09/12)
 *  - "Unable to resolve host": a internet do celular piscou e as 3 tentativas (2 s no total) acabavam.
 *    Agora são até 7 tentativas em ~15 s, e o erro sai em português.
 *  - "Preparando o Stories…" ficava por cima do Instagram (era um aviso do Android, que continua
 *    na tela depois que o app sai). Agora é um selo dentro da própria tela do app: some sozinho
 *    no instante em que o Instagram abre.
 *
 * Stories Achados 1.6 (09/12)
 *  - "voltava pro Telegram só com o Copiado, tinha que tocar 2-3 vezes": na 1.5 o Instagram era
 *    fechado só 0,4 s antes de abrir, e às vezes o fechamento derrubava o Instagram que acabava de abrir.
 *    Agora o fechamento acontece logo no toque, e o Instagram só abre 1 s depois (sem corrida).
 *  - Vigia: se 4 s depois o Instagram não apareceu por cima, o app tenta de novo sozinho
 *    (2ª vez igual, 3ª vez pelo compartilhar só do Instagram). Não precisa mais tocar de novo.
 *  - Aviso "Preparando" curto (não fica em cima do Instagram).
 *
 * Stories Achados 1.5 (07/12)
 *  - Arte não carregava (editor preto só com a figurinha) / "Descarte a mídia existente": o Instagram
 *    guardava na memória o Stories anterior. Agora o app encerra o Instagram que ficou em segundo plano
 *    antes de mandar a arte — o mesmo que fechar e abrir o Instagram, que era o que resolvia.
 *
 * Stories Achados 1.4 (07/12)
 *  - "abria a câmera em vez da arte" quando o Instagram já estava aberto: agora o Instagram é
 *    aberto do zero (nova tarefa, limpa a anterior) — igual a fechar e abrir o app, sem precisar fazer isso.
 *  - Segundo toque com o app ainda aberto era ignorado: agora trata onNewIntent.
 *  - Link copiado assim que o servidor responde (antes de terminar de baixar a arte) e copiado de novo antes de abrir o Instagram.
 *  - Sem avisos na tela (o "Link copiado / Figurinha Link → colar" ficava em cima dos botões). Só aparece aviso se der erro.
 *
 * Stories Achados 1.3 (04/12)
 * Recebe o link do botão "📲 Postar no Stories", copia o link da promoção e abre o
 * Instagram DIRETO no editor do Stories com a arte.
 *
 * Correções da 1.3:
 *  - "abria só a câmera, sem a arte": a 1.2 caía no ADD_TO_STORY sem código da Meta quando a
 *    tela de Stories do Instagram tinha outro nome. Agora o app PROCURA no Instagram instalado a
 *    tela de Stories que aceita imagem (vale para qualquer versão) e manda a arte para ela.
 *    Se não achar, abre o compartilhar já com a arte — nunca a câmera vazia.
 *  - "às vezes não abria": download com 3 tentativas, arte guardada no celular por 3 dias
 *    (tocar de novo abre na hora), um arquivo por arte (não é sobrescrito enquanto o Instagram
 *    ainda lê) e tipo da imagem certo (JPEG ou PNG).
 */
public class Main extends Activity {
    static final String BASE = "https://stories-achados.oscarcarvalho47.workers.dev";
    static final String IG = "com.instagram.android";
    static final String AUTH = "br.com.achadosfutrica.stories.files";
    static final String FB_APP_ID = "1184200434028513";   // app "Histórias de Achados Futrica" (Meta for Developers)

    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean foi = false;
    private String baixandoId = null;   // 08/12: id que já está baixando (evita 2 downloads da mesma arte ao mesmo tempo)
    private long mortoEm = 0;           // 1.6: quando o Instagram em segundo plano foi fechado
    private boolean naFrente = false;   // 1.6: esta tela ainda está na frente (o Instagram não apareceu)
    private int tentativa = 0;
    private File fA; private String tA, lA;

    @Override protected void onResume() { super.onResume(); naFrente = true; }
    @Override protected void onPause() { super.onPause(); naFrente = false; }
    @Override protected void onStop() { super.onStop(); if (foi) { ui.removeCallbacksAndMessages(null); finish(); } }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        processar(getIntent());
    }

    @Override
    protected void onNewIntent(Intent it) {
        super.onNewIntent(it);
        setIntent(it);
        processar(it);
    }

    void processar(Intent it) {
        // 1.16: cupom do Mercado Livre (caminho separado; não mexe no Stories)
        if (it != null && MlCupom.ehMl(it.getData())) { MlCupom.abrir(this, it.getData()); finish(); return; }
        final String id = pegarId(it != null ? it.getData() : null);
        if (id == null) { abrirConfiguracao(); return; }
        if (!temInstagram()) { aviso("O Instagram não está instalado."); finish(); return; }

        if (id.equals(baixandoId)) {
            // 08/12: já está baixando esta mesma arte (toque repetido enquanto espera) — só reforça o aviso, não baixa de novo
            return;
        }
        Uri dado = it != null ? it.getData() : null;
        // 1.35: quando o Stories abrir, o serviço olha a foto em "Seus stories". Se NÃO for a do Achados Futrica,
        // troca a conta para achadosfutrica e reabre este mesmo link (conta=1). Se for a do Futrica, não faz nada.
        boolean contaOk = dado != null && ("1".equals(dado.getQueryParameter("conta")) || "1".equals(dado.getQueryParameter("fila")));
        if (!contaOk && dado != null && Postador.eu != null) Postador.eu.vigiarConta(dado.buildUpon().appendQueryParameter("conta", "1").build());
        foi = false;
        tentativa = 0;
        // 1.6: fecha já o Instagram que ficou em segundo plano (Stories antigo na memória), bem antes de abrir
        // 1.12: fecha só 1 vez por post. A entrega repetida do mesmo toque NÃO fecha o Instagram que a 1ª abriu.
        boolean fechar = true;
        boolean forcar = dado != null && "1".equals(dado.getQueryParameter("forcar"));   // 1.42: a espera não deu certo -> fecha e abre
        boolean daFila = dado != null && "1".equals(dado.getQueryParameter("fila"));
        if (daFila) fechar = false;   // 1.14: fila não fecha o Instagram
        else {
            Postador.marcarManual(this, id);   // 1.15: postagem manual pelo botão conta como já postada na lista do dia
            // 1.33: avisa o robô para FIXAR este template no Telegram de quem tocou (o link /s abre o app direto, sem passar pelo servidor)
            final String uq = dado != null ? dado.getQueryParameter("u") : null;
            if (uq != null && uq.matches("-?\\d+")) {
                new Thread(() -> {
                    try {
                        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(BASE + "/fx/" + Uri.encode(id) + "?u=" + uq).openConnection();
                        c.setConnectTimeout(10000); c.setReadTimeout(10000);
                        c.getResponseCode(); c.disconnect();
                    } catch (Exception ignored) { }
                }).start();
            }
        }
        // 1.34: o Instagram acabou de ser aberto pelo serviço só para trocar a conta: não fecha (a troca fica salva)
        if (dado != null && "1".equals(dado.getQueryParameter("conta"))) fechar = false;
        // 1.42: a arte anterior do botão foi aberta há pouco (pode estar ENVIANDO): não fecha o Instagram, senão o envio morre.
        // O serviço vigia: se o Instagram disser "Descarte a mídia existente", espera e manda de novo sozinho.
        // 1.44: ou o editor do Instagram ficou aberto com uma arte ainda não enviada (até 6 h) -> publica essa antes
        boolean esperarEnvio = false;
        final String anterior = abertaId().isEmpty() ? ultimoManualId() : abertaId();
        boolean recente = !id.equals(ultimoManualId()) && System.currentTimeMillis() - ultimoManualEm() < 5 * 60000L;
        boolean pendente = !anterior.isEmpty() && !id.equals(anterior) && Postador.editorAberto && System.currentTimeMillis() - abertaEm(this) < Postador.PENDENTE_VALE;
        if (fechar && !forcar && !daFila && (recente || pendente)
                && Postador.eu != null && !Postador.eu.rodando && dado != null) {
            fechar = false;
            esperarEnvio = true;
        }
        if (!daFila) marcarManualAgora(id);
        marcarAberta(id);
        if (esperarEnvio) Postador.eu.vigiarEnvioAnterior(id, id.equals(anterior) ? "" : anterior, dado.buildUpon().appendQueryParameter("forcar", "1").build());
        try {
            android.content.SharedPreferences sp = getSharedPreferences("envio", MODE_PRIVATE);
            synchronized (Main.class) {
                long ag = System.currentTimeMillis();
                if (!forcar && id.equals(sp.getString("fechouId", "")) && ag - sp.getLong("fechouEm", 0) < 15000) fechar = false;
                else sp.edit().putString("fechouId", id).putLong("fechouEm", ag).commit();
            }
        } catch (Exception ignored) { }
        if (fechar) {
            try { ((ActivityManager) getSystemService(ACTIVITY_SERVICE)).killBackgroundProcesses(IG); } catch (Exception ignored) { }
            mortoEm = System.currentTimeMillis();
            Postador.editorAberto = false;
        } else {
            mortoEm = 0;   // não espera nada
        }

        limparAntigos();
        final File meta = new File(getCacheDir(), "story_" + id + ".txt");   // linha 1: tipo, linha 2: link
        String[] m = ler(meta).split("\n", 2);
        if (m.length == 2) {
            File arte = new File(getCacheDir(), "story_" + id + ext(m[0]));
            if (arte.length() > 1000) { abrir(arte, m[0], m[1]); return; }    // já baixada: abre na hora
        }
        baixandoId = id;
        selo("Preparando o Stories…");   // 08/12: sem isso, a tela ficava parada e parecia travado
        new Thread(() -> {
            String erro = "";
            boolean semNet = false;
            for (int t = 1; t <= 7; t++) {
                try {
                    String[] r = baixar(BASE + "/i/" + id, getCacheDir(), "story_" + id,
                            lk -> ui.post(() -> copiar(lk)));                // copia o link já ao receber a resposta
                    escrever(meta, r[0] + "\n" + r[1]);
                    final File arte = new File(r[2]);
                    ui.post(() -> { baixandoId = null; abrir(arte, r[0], r[1]); });
                    return;
                } catch (Exception e) {
                    erro = String.valueOf(e.getMessage());
                    semNet = e instanceof UnknownHostException || e instanceof java.net.ConnectException
                            || e instanceof java.net.SocketTimeoutException;
                    if (t == 3) ui.post(() -> selo("Internet lenta, tentando de novo…"));
                    try { Thread.sleep(Math.min(700L * t, 3000L)); } catch (InterruptedException ignored) { }
                }
            }
            final String msg = semNet ? "Sem internet no celular agora. Confira a conexão e toque de novo."
                    : "Não consegui baixar a arte (" + erro + "). Toque de novo.";
            ui.post(() -> { baixandoId = null; aviso(msg); finish(); });
        }).start();
    }

    // 1.42: última arte aberta pelo botão (para saber se o Instagram pode estar enviando o story dela)
    String ultimoManualId() { return getSharedPreferences("envio", MODE_PRIVATE).getString("manualId", ""); }
    long ultimoManualEm() { return getSharedPreferences("envio", MODE_PRIVATE).getLong("manualEm", 0); }
    void marcarManualAgora(String id) {
        android.content.SharedPreferences sp = getSharedPreferences("envio", MODE_PRIVATE);
        if (id.equals(sp.getString("manualId", "")) && System.currentTimeMillis() - sp.getLong("manualEm", 0) < 15000) return;   // entrega repetida do mesmo toque
        sp.edit().putString("manualId", id).putLong("manualEm", System.currentTimeMillis()).apply();
    }

    // 1.44: última arte mandada ao editor do Instagram (pelo botão ou pela fila)
    String abertaId() { return getSharedPreferences("envio", MODE_PRIVATE).getString("abertaId", ""); }
    static long abertaEm(android.content.Context c) { return c.getSharedPreferences("envio", MODE_PRIVATE).getLong("abertaEm", 0); }
    void marcarAberta(String id) {
        getSharedPreferences("envio", MODE_PRIVATE).edit().putString("abertaId", id).putLong("abertaEm", System.currentTimeMillis()).apply();
    }

    interface AoLink { void link(String l); }

    static String copiado = "";
    static long copiadoEm = 0;
    void copiar(String link) {
        if (link == null || link.isEmpty()) return;
        long ag = System.currentTimeMillis();
        if (link.equals(copiado) && ag - copiadoEm < 10000) return;   // 1.13: 1 "Copiado." por toque
        copiado = link; copiadoEm = ag;
        try {
            ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("link", link));
        } catch (Exception ignored) { }
    }

    // ---------- abrir o Instagram ----------
    void abrir(File f, String tipo, String link) {
        if (foi) return;
        foi = true;
        copiar(link);
        fA = f; tA = tipo; lA = link;
        long espera = Math.max(0, 1000 - (System.currentTimeMillis() - mortoEm));   // 1 s depois do fechamento
        ui.postDelayed(this::enviar, espera);
    }

    /** abre o Instagram e vigia: se ele não aparecer por cima em 4 s, tenta de novo (até 3 vezes). */
    void enviar() {
        tentativa++;
        pulou = false;
        boolean ok = enviar(fA, tA, lA, tentativa >= 3);
        if (pulou) { finish(); return; }
        if (!ok) { aviso("O Instagram não abriu. Atualize o Instagram e tente de novo."); finish(); return; }
        ui.postDelayed(() -> {
            if (!naFrente || isFinishing()) return;          // o Instagram apareceu: esta tela já saiu
            if (tentativa < 3) enviar();
            else { aviso("O Instagram não abriu. Toque de novo em Postar no Stories."); finish(); }
        }, 4000);
    }

    private boolean pulou = false;   // 1.11: esta entrega era repetida e não mandou nada

    boolean enviar(File f, String tipo, String link, boolean soCompartilhar) {
        // 1.11: outra cópia (o mesmo toque entregue em dobro) já mandou esta arte há menos de 20 s → não manda de novo
        try {
            android.content.SharedPreferences sp = getSharedPreferences("envio", MODE_PRIVATE);
            String chave = f.getName();
            long agora = System.currentTimeMillis();
            synchronized (Main.class) {
                // tentativa > 1 = o vigia desta mesma cópia tentando de novo: pode mandar
                if (tentativa <= 1 && chave.equals(sp.getString("arq", "")) && agora - sp.getLong("em", 0) < 4000) {
                    pulou = true;
                    return true;   // a 1ª entrega já mandou; o Instagram segue com ela
                }
                sp.edit().putString("arq", chave).putLong("em", agora).commit();
            }
        } catch (Exception ignored) { }
        copiar(link);
        Uri uri;
        try {
            uri = FileProvider.getUriForFile(this, AUTH, f);
        } catch (Exception e) {
            aviso("Erro na arte: " + e.getMessage()); finish(); return true;
        }
        grantUriPermission(IG, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);

        Intent base = new Intent(Intent.ACTION_SEND);
        base.setType(tipo);
        base.putExtra(Intent.EXTRA_STREAM, uri);
        base.setClipData(ClipData.newRawUri("arte", uri));
        base.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        boolean ok = false;
        // 0) caminho OFICIAL da Meta para o Stories (funciona com o Instagram já aberto)
        if (!soCompartilhar) {
            try {
                Intent o = new Intent("com.instagram.share.ADD_TO_STORY");
                o.setPackage(IG);
                o.setDataAndType(uri, tipo);
                o.putExtra("source_application", FB_APP_ID);
                o.putExtra("com.instagram.platform.extra.APPLICATION_ID", FB_APP_ID);
                o.setClipData(ClipData.newRawUri("arte", uri));
                o.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                if (getPackageManager().resolveActivity(o, 0) != null) {
                    startActivity(o);
                    ok = true;
                }
            } catch (Exception ignored) { }
        }
        // 1) a tela de Stories do Instagram instalado (achada pelo nome, qualquer versão)
        ActivityInfo story = (ok || soCompartilhar) ? null : telaStories(base);
        if (story != null) {
            try {
                Intent i = new Intent(base);
                i.setClassName(story.packageName, story.name);
                // abre o Instagram do zero: se ele estava aberto na câmera, não reaproveita aquela tela
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                startActivity(i);
                ok = true;
            } catch (Exception ignored) { }
        }
        // 2) sem tela de Stories: compartilhar só com o Instagram, já com a arte (nunca câmera vazia)
        if (!ok) {
            try {
                Intent i = new Intent(base);
                i.setPackage(IG);
                Intent ch = Intent.createChooser(i, "Escolha Stories");
                ch.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(ch);
                ok = true;
            } catch (Exception ignored) { }
        }
        return ok;
    }

    ActivityInfo telaStories(Intent base) {
        try {
            Intent q = new Intent(base);
            q.setPackage(IG);
            List<ResolveInfo> l = getPackageManager().queryIntentActivities(q, PackageManager.MATCH_DEFAULT_ONLY);
            ActivityInfo achou = null;
            for (ResolveInfo r : l) {
                String n = r.activityInfo.name.toLowerCase();
                if (!n.contains("stor")) continue;                       // story / stories
                if (n.endsWith(".storysharehandleractivity")) return r.activityInfo;   // a de sempre
                if (achou == null) achou = r.activityInfo;
            }
            return achou;
        } catch (Exception e) {
            return null;
        }
    }

    // ---------- utilidades ----------
    static String pegarId(Uri u) {
        if (u == null) return null;
        List<String> seg = u.getPathSegments();
        String id = null;
        if ("achadosstory".equals(u.getScheme())) {
            id = (u.getHost() != null && !u.getHost().isEmpty() && !"s".equals(u.getHost())) ? u.getHost()
                    : (seg.isEmpty() ? null : seg.get(seg.size() - 1));
        } else if (seg.size() >= 2 && ("s".equals(seg.get(0)) || "m".equals(seg.get(0)))) {
            id = seg.get(1);
        }
        return (id != null && id.matches("[A-Za-z0-9_-]{1,40}")) ? id : null;
    }

    static String ext(String tipo) { return "image/png".equals(tipo) ? ".png" : ".jpg"; }

    /** baixa num temporário e renomeia no fim: nunca fica arquivo pela metade. Devolve {tipo, link, caminho}. */
    static String[] baixar(String s, File dir, String nome, AoLink aoLink) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(s).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(12000);
        int code = c.getResponseCode();
        if (code != 200) throw new Exception("HTTP " + code);
        String ct = c.getContentType() == null ? "" : c.getContentType();
        String tipo = ct.contains("png") ? "image/png" : "image/jpeg";
        String link = c.getHeaderField("x-link");
        link = link == null ? "" : URLDecoder.decode(link, "UTF-8").replace("\n", "");
        if (aoLink != null && !link.isEmpty()) aoLink.link(link);
        File dest = new File(dir, nome + ext(tipo)), tmp = new File(dir, nome + "." + System.nanoTime() + ".tmp");
        long tot = 0;
        try (InputStream in = c.getInputStream(); FileOutputStream o = new FileOutputStream(tmp)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) { o.write(buf, 0, n); tot += n; }
        }
        if (tot < 1000) { tmp.delete(); throw new Exception("arte vazia"); }
        synchronized (Main.class) {
            if (dest.length() > 1000) tmp.delete();               // já existe pronta (outra cópia baixou): usa ela
            else if (!tmp.renameTo(dest)) { tmp.delete(); throw new Exception("não salvou a arte"); }
        }
        return new String[]{tipo, link.replace("\n", ""), dest.getAbsolutePath()};
    }

    void limparAntigos() {
        try {
            long lim = System.currentTimeMillis() - 3L * 86400000L;
            File[] fs = getCacheDir().listFiles();
            if (fs != null) for (File f : fs) if (f.getName().startsWith("story") && f.lastModified() < lim) f.delete();
        } catch (Exception ignored) { }
    }

    static void escrever(File f, String s) {
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(s.getBytes("UTF-8")); } catch (Exception ignored) { }
    }

    static String ler(File f) {
        if (!f.exists()) return "";
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 4000)];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, "UTF-8") : "";
        } catch (Exception e) { return ""; }
    }

    boolean temInstagram() {
        try { getPackageManager().getPackageInfo(IG, 0); return true; } catch (Exception e) { return false; }
    }

    void abrirConfiguracao() {
        aviso("Pronto! Ative \"Abrir links compatíveis\" e toque em 📲 Postar no Stories no Telegram.");
        try {
            startActivity(new Intent(Build.VERSION.SDK_INT >= 31 ? Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS
                    : Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        } catch (Exception ignored) { }
        finish();
    }

    /** selo dentro da tela do app (some quando o Instagram abre por cima; não é aviso do Android) */
    void selo(String s) {
        try {
            TextView tv = new TextView(this);
            tv.setText(s);
            tv.setTextColor(Color.WHITE);
            tv.setTextSize(15);
            int p = (int) (14 * getResources().getDisplayMetrics().density);
            tv.setPadding(p * 2, p, p * 2, p);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xE6140A2E);
            bg.setCornerRadius(p * 2);
            tv.setBackground(bg);
            FrameLayout f = new FrameLayout(this);
            f.addView(tv, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            setContentView(f);
        } catch (Exception ignored) { }
    }

    void avisoCurto(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_SHORT).show();
    }

    void aviso(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show();
    }
}
