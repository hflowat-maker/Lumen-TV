package app.lumen.salon;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;

/**
 * Relais invisible : le service de télécommande de la télé ouvre salon://open/<appli>,
 * et on lance l'appli demandée (Android interdit à un service de le faire lui-même).
 */
public final class LaunchActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        open(getIntent());
        finish();
        overridePendingTransition(0, 0);
    }

    private void open(Intent intent) {
        Uri u = intent == null ? null : intent.getData();
        String pkg = u == null ? null : u.getLastPathSegment();
        if (pkg == null || !pkg.matches("[A-Za-z0-9._]+")) return;
        PackageManager pm = getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        if (i == null) return;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (RuntimeException ignored) {
        }
    }
}
