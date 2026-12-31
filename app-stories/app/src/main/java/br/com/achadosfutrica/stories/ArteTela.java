package br.com.achadosfutrica.stories;

/**
 * 1.44: diz se a arte que está no editor do Instagram é a ANTERIOR ou a NOVA, comparando o print da tela com os
 * arquivos das duas artes. Só compara o miolo (foto e textos do produto): o fundo roxo é igual em todas, e as bordas
 * têm botões do Instagram, figurinha e legenda por cima. Java puro (testado fora do celular).
 */
final class ArteTela {
    static final int NAO_SEI = 0, ANTERIOR = 1, NOVA = 2;
    static final int COLS = 26, LINS = 36;
    static final float U0 = 0.10f, U1 = 0.80f, V0 = 0.09f, V1 = 0.70f;   // miolo da arte
    static final float IGUAL = 14f;      // até aqui é a mesma arte
    static final float FOLGA = 1.8f;     // a outra precisa estar pelo menos isto mais longe

    private ArteTela() { }

    /** média de cor por quadradinho do miolo. A imagem inteira da arte ocupa o retângulo (l,t,r,b) de px. */
    static float[] assinatura(int[] px, int w, int h, float l, float t, float r, float b) {
        float[] s = new float[COLS * LINS * 3];
        float lw = r - l, lh = b - t;
        int k = 0;
        for (int j = 0; j < LINS; j++) for (int i = 0; i < COLS; i++) {
            long R = 0, G = 0, B = 0;
            int n = 0;
            for (int a = 0; a < 6; a++) for (int c = 0; c < 6; c++) {
                float u = U0 + (U1 - U0) * (i + (c + 0.5f) / 6f) / COLS, v = V0 + (V1 - V0) * (j + (a + 0.5f) / 6f) / LINS;
                int x = Math.round(l + u * lw), y = Math.round(t + v * lh);
                if (x < 0 || y < 0 || x >= w || y >= h) continue;
                int p = px[y * w + x];
                R += (p >> 16) & 255; G += (p >> 8) & 255; B += p & 255; n++;
            }
            if (n == 0) return null;
            s[k++] = R / (float) n; s[k++] = G / (float) n; s[k++] = B / (float) n;
        }
        return s;
    }

    static float distancia(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) return 999f;
        float s = 0;
        for (int i = 0; i < a.length; i++) s += Math.abs(a[i] - b[i]);
        return s / a.length;
    }

    /** a tela inteira de uma cor só (arte ainda carregando) não serve para comparar */
    static boolean vazia(float[] s) {
        if (s == null) return true;
        float mn = 999, mx = -1;
        for (float x : s) { mn = Math.min(mn, x); mx = Math.max(mx, x); }
        return mx - mn < 40;
    }

    /** parte da tela que ficou quase branca onde a arte não é (a figurinha de link "CLIQUE AQUI PARA COMPRAR" é uma faixa branca) */
    static float brancoNovo(int[] tela, int tw, int th, float l, float t, float r, float b, int[] arte, int aw, int ah) {
        int n = 0, tot = 0;
        for (int j = 0; j < 260; j++) for (int i = 0; i < 140; i++) {
            float u = U0 + (U1 - U0) * (i + 0.5f) / 140f, v = 0.10f + 0.84f * (j + 0.5f) / 260f;
            int x = Math.round(l + u * (r - l)), y = Math.round(t + v * (b - t));
            int ax = Math.round(u * (aw - 1)), ay = Math.round(v * (ah - 1));
            if (x < 0 || y < 0 || x >= tw || y >= th) continue;
            tot++;
            if (claro(tela[y * tw + x]) && !claro(arte[ay * aw + ax])) n++;
        }
        return tot == 0 ? 0 : n / (float) tot;
    }
    static boolean claro(int p) { return ((p >> 16) & 255) > 215 && ((p >> 8) & 255) > 215 && (p & 255) > 215; }
    static final float TEM_FIGURINHA = 0.018f;

    static int qual(float[] tela, float[] anterior, float[] nova) {
        if (vazia(tela) || anterior == null || nova == null) return NAO_SEI;
        float da = distancia(tela, anterior), dn = distancia(tela, nova);
        if (da <= IGUAL && dn >= da * FOLGA && dn - da > 3f) return ANTERIOR;
        if (dn <= IGUAL && da >= dn * FOLGA && da - dn > 3f) return NOVA;
        return NAO_SEI;
    }
}
