package app.lumen.salon.core;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/**
 * Connexion au service de télécommande de Google TV (port 6466, remotemessage.proto),
 * le même que celui de l'appli Google TV sur téléphone.
 * La connexion s'ouvre à la demande et se ferme après une minute sans activité,
 * pour que la télé retrouve son clavier normal quand l'iPhone n'est plus utilisé.
 */
public final class AtvRemote {
    public static final int PORT = 6466;
    public static final int SHORT = 3, START_LONG = 1, END_LONG = 2;

    // Fonctions demandées : ping, touches, clavier, marche/arrêt, volume, liens d'applis.
    private static final int FEATURES = 1 | 2 | 4 | 32 | 64 | 512;
    private static final long IDLE_MS = 60_000;
    private static final long PENDING_MS = 6_000;
    private static final long LONG_PRESS_MAX_MS = 6_000;

    // RemoteMessage
    private static final int F_CONFIGURE = 1, F_SET_ACTIVE = 2, F_ERROR = 3, F_PING_REQ = 8, F_PING_RESP = 9,
            F_KEY = 10, F_IME_KEY = 20, F_IME_BATCH = 21, F_IME_SHOW = 22, F_START = 40, F_VOLUME = 50,
            F_APP_LINK = 90;

    public interface HostProvider {
        /** Adresse IPv4 de la télé sur le réseau local (null si pas de réseau). */
        String host();
    }

    private final ClientIdentity id;
    private final HostProvider hosts;
    private final int port;
    private final File pairedFlag;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    private final Object lock = new Object();
    private SSLSocket socket;
    private OutputStream out;
    private Thread thread;
    private final ArrayDeque<Pb.W> pending = new ArrayDeque<>();
    private long pendingSince;
    private long lastAttempt;
    private int activeFeatures = FEATURES;
    private int imeCounter, fieldCounter;
    private boolean hasImeCounter, hasFieldCounter;
    private int longKey = -1;
    private long longKeySince;

    private volatile boolean ready;
    private volatile boolean needsPairing;
    private volatile long lastUse;
    private volatile String error = "";
    private volatile String model = "", vendor = "", currentApp = "";
    private volatile int volLevel = -1, volMax = -1;
    private volatile boolean muted, isOn;
    private volatile int imeSeq;

    public AtvRemote(ClientIdentity id, HostProvider hosts, int port, File pairedFlag) {
        this.id = id;
        this.hosts = hosts;
        this.port = port;
        this.pairedFlag = pairedFlag;
        timer.scheduleWithFixedDelay(this::tick, 1, 1, TimeUnit.SECONDS);
    }

    // ---- État ----

    public boolean isPaired() {
        return pairedFlag.exists();
    }

    public void setPaired(boolean paired) {
        if (paired) {
            try {
                ClientIdentity.writeFile(pairedFlag, new byte[]{1});
            } catch (IOException ignored) {
            }
            needsPairing = false;
            error = "";
        } else {
            //noinspection ResultOfMethodCallIgnored
            pairedFlag.delete();
        }
    }

    public boolean isReady() {
        return ready;
    }

    public boolean isConnecting() {
        synchronized (lock) {
            return thread != null && !ready;
        }
    }

    public boolean needsPairing() {
        return needsPairing || !isPaired();
    }

    public String error() {
        return error;
    }

    public String model() {
        return model;
    }

    public String vendor() {
        return vendor;
    }

    public String currentApp() {
        return currentApp;
    }

    public int volumeLevel() {
        return volLevel;
    }

    public int volumeMax() {
        return volMax;
    }

    public boolean muted() {
        return muted;
    }

    public boolean isOn() {
        return isOn;
    }

    /** Augmente chaque fois que la télé ouvre un champ de saisie (l'iPhone ouvre alors son clavier). */
    public int imeSeq() {
        return imeSeq;
    }

    /** L'iPhone est actif : on garde (ou on ouvre) la connexion. */
    public void touch() {
        lastUse = System.currentTimeMillis();
        if (isPaired()) ensureConnected();
    }

    // ---- Commandes ----

    public void sendKey(int code, int direction) {
        touch();
        synchronized (lock) {
            if (direction == START_LONG) {
                longKey = code;
                longKeySince = System.currentTimeMillis();
            } else if (direction == END_LONG && code == longKey) {
                longKey = -1;
            }
        }
        send(new Pb.W().msg(F_KEY, new Pb.W().num3(1, code).num3(2, direction)));
    }

    /** Tape du texte dans le champ ouvert sur la télé. Faux si la télé n'est pas encore prête. */
    public boolean sendText(String text) {
        touch();
        if (text == null || text.isEmpty()) return true;
        int n = text.codePointCount(0, text.length());
        synchronized (lock) {
            if (!ready || out == null) return false;
            Pb.W edit = new Pb.W().num3(1, 1).msg(2, new Pb.W().num3(1, n).num3(2, n).str3(3, text));
            write(new Pb.W().msg(F_IME_BATCH, new Pb.W()
                    .num3(1, imeCounter)
                    .num3(2, fieldCounter)
                    .msg(3, edit)));
            return true;
        }
    }

    /** Ouvre un lien d'appli (market://launch?id=…, https://…, salon://open/…). */
    public void launch(String link) {
        touch();
        send(new Pb.W().msg(F_APP_LINK, new Pb.W().str3(1, link)));
    }

    /** Coupe la connexion en cours (par exemple après un nouvel appairage). */
    public void reconnect() {
        closeSocket();
        synchronized (lock) {
            lastAttempt = 0;
        }
        touch();
    }

    public void shutdown() {
        timer.shutdownNow();
        closeSocket();
    }

    // ---- Connexion ----

    private void send(Pb.W m) {
        synchronized (lock) {
            if (ready && out != null) {
                write(m);
                return;
            }
            if (pending.isEmpty()) pendingSince = System.currentTimeMillis();
            if (pending.size() < 40) pending.add(m);
            ensureConnected();
        }
    }

    /** À appeler avec le verrou. */
    private void write(Pb.W m) {
        try {
            Pb.writeFramed(out, m);
        } catch (IOException e) {
            closeSocketLocked();
        }
    }

    private void ensureConnected() {
        synchronized (lock) {
            if (thread != null) return;
            long now = System.currentTimeMillis();
            // Certificat refusé : inutile d'insister toutes les secondes, il faut réappairer.
            if (now - lastAttempt < (needsPairing ? 30_000 : 1500)) return;
            lastAttempt = now;
            thread = new Thread(this::run, "salon-remote");
            thread.setDaemon(true);
            thread.start();
        }
    }

    private void run() {
        SSLSocket s = null;
        boolean started = false;
        try {
            String host = hosts.host();
            if (host == null) throw new IOException("La télé n'est connectée à aucun réseau.");
            s = id.connect(host, port, 5000);
            synchronized (lock) {
                socket = s;
                out = s.getOutputStream();
            }
            // La télé envoie un ping toutes les 5 secondes.
            s.setSoTimeout(20_000);
            InputStream in = s.getInputStream();
            while (true) {
                Pb.M m = Pb.readFramed(in);
                if (handle(m)) started = true;
            }
        } catch (ClientIdentity.HandshakeFailed e) {
            needsPairing = true;
            error = "La télé ne reconnaît pas Salon : il faut faire l'appairage.";
        } catch (SSLException e) {
            if (!started) {
                needsPairing = true;
                error = "La télé ne reconnaît pas Salon : il faut faire l'appairage.";
            } else {
                error = "";
            }
        } catch (ConnectException e) {
            error = "Le service de télécommande de la télé ne répond pas.";
        } catch (SocketTimeoutException e) {
            error = started ? "" : "La télé ne répond pas.";
        } catch (IOException e) {
            if (!started && s == null) {
                error = e.getMessage() == null ? "Connexion impossible." : e.getMessage();
            } else if (!started) {
                // Connexion acceptée puis coupée avant la mise en route : certificat refusé.
                needsPairing = true;
                error = "La télé ne reconnaît pas Salon : il faut faire l'appairage.";
            }
        } finally {
            if (s != null) {
                try {
                    s.close();
                } catch (IOException ignored) {
                }
            }
            synchronized (lock) {
                if (socket == s) {
                    socket = null;
                    out = null;
                }
                thread = null;
                ready = false;
                pending.clear();
            }
        }
    }

    /** Traite un message de la télé. Vrai si c'est le signal « prête ». */
    private boolean handle(Pb.M m) throws IOException {
        synchronized (lock) {
            if (m.has(F_CONFIGURE)) {
                Pb.M c = m.msg(F_CONFIGURE);
                Pb.M di = c.msg(2);
                model = di.str(1);
                vendor = di.str(2);
                int supported = (int) c.num(1, 0);
                activeFeatures = supported == 0 ? FEATURES : (FEATURES & supported);
                write(new Pb.W().msg(F_CONFIGURE, new Pb.W()
                        .num3(1, activeFeatures)
                        .msg(2, new Pb.W()
                                .num3(3, 1)
                                .str3(4, "1")
                                .str3(5, "atvremote")
                                .str3(6, "1.0.0"))));
            } else if (m.has(F_SET_ACTIVE)) {
                write(new Pb.W().msg(F_SET_ACTIVE, new Pb.W().num3(1, activeFeatures)));
            } else if (m.has(F_PING_REQ)) {
                long v = m.msg(F_PING_REQ).num(1, 0);
                write(new Pb.W().msg(F_PING_RESP, new Pb.W().num3(1, v)));
            } else if (m.has(F_IME_KEY)) {
                Pb.M k = m.msg(F_IME_KEY);
                Pb.M app = k.msg(1);
                if (app.has(12)) currentApp = app.str(12);
                imeCounter = (int) app.num(1, 0);
                fieldCounter = (int) k.msg(2).num(1, 0);
                hasImeCounter = imeCounter != 0;
                hasFieldCounter = fieldCounter != 0;
            } else if (m.has(F_IME_SHOW)) {
                Pb.M r = m.msg(F_IME_SHOW);
                if (r.has(2)) {
                    fieldCounter = (int) r.msg(2).num(1, 0);
                    hasFieldCounter = true;
                }
                imeSeq++;
            } else if (m.has(F_IME_BATCH)) {
                Pb.M b = m.msg(F_IME_BATCH);
                if (!hasImeCounter) imeCounter = (int) b.num(1, 0);
                if (!hasFieldCounter) fieldCounter = (int) b.num(2, 0);
            } else if (m.has(F_VOLUME)) {
                Pb.M v = m.msg(F_VOLUME);
                volMax = (int) v.num(6, 0);
                volLevel = (int) v.num(7, 0);
                muted = v.num(8, 0) != 0;
            } else if (m.has(F_START)) {
                isOn = m.msg(F_START).num(1, 0) != 0;
                ready = true;
                needsPairing = false;
                error = "";
                while (!pending.isEmpty() && out != null) write(pending.poll());
                return true;
            } else if (m.has(F_ERROR)) {
                error = "La télé a refusé une commande.";
            }
            return false;
        }
    }

    private void tick() {
        long now = System.currentTimeMillis();
        boolean idle;
        synchronized (lock) {
            if (!ready && !pending.isEmpty() && now - pendingSince > PENDING_MS) pending.clear();
            // Sécurité : une touche maintenue dont on n'a jamais reçu le relâchement.
            if (ready && longKey >= 0 && now - longKeySince > LONG_PRESS_MAX_MS && out != null) {
                write(new Pb.W().msg(F_KEY, new Pb.W().num3(1, longKey).num3(2, END_LONG)));
                longKey = -1;
            }
            idle = socket != null && now - lastUse > IDLE_MS;
        }
        if (idle) closeSocket();
    }

    private void closeSocket() {
        synchronized (lock) {
            closeSocketLocked();
        }
    }

    private void closeSocketLocked() {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
        ready = false;
    }
}
