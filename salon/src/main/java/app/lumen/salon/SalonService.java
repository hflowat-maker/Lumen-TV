package app.lumen.salon;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.lumen.salon.core.AtvRemote;
import app.lumen.salon.core.ClientIdentity;
import app.lumen.salon.core.MdnsResponder;
import app.lumen.salon.core.MiniHttp;

/**
 * Tourne en permanence sur la télé : sert la page de télécommande (port 8765),
 * répond au nom salon.local et relaie les commandes au service de télécommande de Google TV.
 */
public final class SalonService extends Service {
    public static final int HTTP_PORT = 8765;
    public static final String HOST_NAME = "salon";
    private static final String CHANNEL = "salon";

    static volatile SalonService running;

    volatile ClientIdentity identity;
    volatile AtvRemote remote;
    volatile String problem = "";
    volatile boolean httpOk, mdnsOk;

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private MiniHttp http;
    private MdnsResponder mdns;
    private WifiManager.MulticastLock multicastLock;
    private ConnectivityManager.NetworkCallback netCallback;

    public static void start(Context ctx) {
        Intent i = new Intent(ctx, SalonService.class);
        try {
            ctx.startForegroundService(i);
        } catch (RuntimeException e) {
            // Démarrage refusé en arrière-plan : il se fera à l'ouverture de l'appli.
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = this;
        goForeground();
        bg.execute(this::init);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        running = null;
        if (netCallback != null) {
            try {
                ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(netCallback);
            } catch (RuntimeException ignored) {
            }
        }
        if (http != null) http.stop();
        if (mdns != null) mdns.stop();
        if (remote != null) remote.shutdown();
        if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
        bg.shutdownNow();
        super.onDestroy();
    }

    private void goForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Télécommande iPhone", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(getApplicationInfo().icon)
                .setContentTitle("Salon")
                .setContentText("Télécommande iPhone active")
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, n);
        }
    }

    private void init() {
        File dir = getFilesDir();
        try {
            identity = ClientIdentity.loadOrCreate(dir);
            remote = new AtvRemote(identity, () -> Net.ip(this), AtvRemote.PORT, new File(dir, "paired"));
        } catch (Exception e) {
            problem = "Impossible de préparer le certificat de Salon : " + e.getMessage();
        }
        http = new MiniHttp(new Api(this));
        try {
            http.start(HTTP_PORT);
            httpOk = true;
        } catch (IOException e) {
            problem = "Le port " + HTTP_PORT + " est déjà utilisé par une autre appli.";
        }
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("salon");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (RuntimeException ignored) {
        }
        mdns = new MdnsResponder(HOST_NAME, () -> Net.ipv4(this));
        startMdns();
        watchNetwork();
    }

    private void startMdns() {
        try {
            mdns.start(Net.iface(this));
            mdnsOk = true;
        } catch (IOException | RuntimeException e) {
            mdnsOk = false;
        }
    }

    /** Nouveau réseau ou nouvelle adresse : on se réannonce sous salon.local. */
    private void watchNetwork() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (cm == null) return;
        netCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                bg.execute(SalonService.this::startMdns);
            }

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties lp) {
                bg.execute(SalonService.this::startMdns);
            }
        };
        try {
            cm.registerDefaultNetworkCallback(netCallback);
        } catch (RuntimeException ignored) {
        }
    }
}
