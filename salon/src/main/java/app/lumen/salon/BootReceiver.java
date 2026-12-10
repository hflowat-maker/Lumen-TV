package app.lumen.salon;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Relance Salon au démarrage de la télé et après une mise à jour. */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        SalonService.start(context);
    }
}
