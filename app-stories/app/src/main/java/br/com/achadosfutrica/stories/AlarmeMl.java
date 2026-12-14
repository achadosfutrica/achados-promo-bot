package br.com.achadosfutrica.stories;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/** 1.39: alarme do sistema que acorda o celular mesmo em repouso (Doze) para buscar a fila de cupons.
 *  O Handler sozinho para quando o celular dorme com a tela apagada. */
public class AlarmeMl extends BroadcastReceiver {
    static final long INTERVALO = 60000;

    static void agendar(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            Intent i = new Intent(c, AlarmeMl.class);
            PendingIntent pi = PendingIntent.getBroadcast(c, 7, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            long quando = SystemClock.elapsedRealtime() + INTERVALO;
            if (android.os.Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, quando, pi);
            else am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, quando, pi);
        } catch (Exception ignored) { }
    }

    @Override public void onReceive(Context c, Intent i) {
        Postador p = Postador.eu;
        if (p == null) return;            // serviço desligado: não reagenda
        p.mlAcordar();
        agendar(c);
    }
}
