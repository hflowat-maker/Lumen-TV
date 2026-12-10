package app.lumen.salon;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import app.lumen.salon.core.AtvPairing;
import app.lumen.salon.core.AtvRemote;
import app.lumen.salon.core.ClientIdentity;
import app.lumen.salon.core.MiniHttp;
import app.lumen.salon.core.MiniHttp.Request;
import app.lumen.salon.core.MiniHttp.Response;

/** Les adresses de la page de télécommande et de ses commandes. */
final class Api implements MiniHttp.Handler {
    private final SalonService svc;
    private final Object pairLock = new Object();
    private AtvPairing pairing;
    private final Map<String, byte[]> icons = new ConcurrentHashMap<>();
    private final Map<String, Boolean> banners = new ConcurrentHashMap<>();

    Api(SalonService svc) {
        this.svc = svc;
    }

    @Override
    public Response handle(Request req) throws Exception {
        String p = req.path;
        if (p.equals("/") || p.equals("/index.html")) return asset("index.html", "text/html; charset=utf-8", "no-cache");
        if (p.equals("/manifest.webmanifest")) return asset("manifest.webmanifest", "application/manifest+json", "no-cache");
        if (p.equals("/favicon.ico")) return asset("static/icon-180.png", "image/png", "max-age=604800");
        if (p.startsWith("/static/")) {
            String name = p.substring(8);
            if (!name.matches("[A-Za-z0-9._-]+")) return null;
            String type = name.endsWith(".png") ? "image/png" : name.endsWith(".ttf") ? "font/ttf" : "application/octet-stream";
            return asset("static/" + name, type, "max-age=604800");
        }
        if (!p.startsWith("/api/")) return null;

        AtvRemote r = svc.remote;
        if (r == null) {
            if (p.equals("/api/status")) {
                return Response.json("{\"starting\":true,\"needsPairing\":false,\"ready\":false,\"error\":"
                        + q(svc.problem) + ",\"ime\":0,\"volumeMax\":-1}");
            }
            return Response.text(409, "Salon démarre encore, réessaie dans un instant.");
        }
        switch (p) {
            case "/api/status":
                r.touch();
                return Response.json(status(r));
            case "/api/key": {
                int code = num(req.q("code"), -1);
                int dir = num(req.q("dir"), AtvRemote.SHORT);
                if (code < 0 || code > 400 || dir < 1 || dir > 3) return Response.text(400, "Touche inconnue.");
                r.sendKey(code, dir);
                return Response.text(200, "ok");
            }
            case "/api/text":
                if (!r.sendText(req.bodyText())) {
                    return Response.text(409, "La télé n'est pas encore prête, réessaie.");
                }
                return Response.text(200, "ok");
            case "/api/launch": {
                String pkg = req.q("pkg");
                if (!pkg.matches("[A-Za-z0-9._]+")) return Response.text(400, "Appli inconnue.");
                launch(r, pkg);
                return Response.text(200, "ok");
            }
            case "/api/apps":
                return Response.json(apps());
            case "/api/icon": {
                byte[] png = icon(req.q("pkg"));
                return png == null ? null : Response.bytes("image/png", png, "max-age=86400");
            }
            case "/api/pair/start":
                return pairStart(r);
            case "/api/pair/finish":
                return pairFinish(r, req.q("code"));
            case "/api/pair/cancel":
                closePairing();
                return Response.text(200, "ok");
            default:
                return null;
        }
    }

    private String status(AtvRemote r) {
        boolean pairingOpen;
        synchronized (pairLock) {
            pairingOpen = pairing != null;
        }
        String ip = Net.ip(svc);
        return "{\"starting\":false"
                + ",\"paired\":" + r.isPaired()
                + ",\"needsPairing\":" + r.needsPairing()
                + ",\"pairing\":" + pairingOpen
                + ",\"ready\":" + r.isReady()
                + ",\"connecting\":" + r.isConnecting()
                + ",\"model\":" + q(r.model())
                + ",\"vendor\":" + q(r.vendor())
                + ",\"app\":" + q(r.currentApp())
                + ",\"volume\":" + r.volumeLevel()
                + ",\"volumeMax\":" + r.volumeMax()
                + ",\"muted\":" + r.muted()
                + ",\"ime\":" + r.imeSeq()
                + ",\"error\":" + q(r.error().isEmpty() ? svc.problem : r.error())
                + ",\"ip\":" + q(ip == null ? "" : ip)
                + "}";
    }

    // ---- Appairage ----

    private Response pairStart(AtvRemote r) {
        ClientIdentity id = svc.identity;
        String host = Net.ip(svc);
        if (id == null) return Response.text(409, "Salon démarre encore, réessaie dans un instant.");
        if (host == null) return Response.text(409, "La télé n'est connectée à aucun réseau.");
        synchronized (pairLock) {
            closePairingLocked();
            try {
                AtvPairing np = new AtvPairing(id, host, AtvPairing.PORT);
                try {
                    np.start("Salon");
                } catch (Exception e) {
                    np.close();
                    throw e;
                }
                pairing = np;
                return Response.text(200, "ok");
            } catch (AtvPairing.PairingException e) {
                return Response.text(400, e.getMessage());
            } catch (IOException e) {
                return Response.text(400, "Le service de télécommande de la télé ne répond pas. "
                        + "Vérifie que « Android TV Remote Service » est activé dans les applis système.");
            } catch (Exception e) {
                return Response.text(400, "Appairage impossible : " + e.getMessage());
            }
        }
    }

    private Response pairFinish(AtvRemote r, String code) {
        synchronized (pairLock) {
            if (pairing == null) return Response.text(409, "Le code a expiré : affiche un nouveau code.");
            try {
                pairing.finish(code);
                closePairingLocked();
                r.setPaired(true);
                r.reconnect();
                return Response.text(200, "ok");
            } catch (AtvPairing.PairingException e) {
                if (e.getMessage() != null && e.getMessage().startsWith("La télé a refusé")) {
                    closePairingLocked();
                    return Response.text(409, e.getMessage());
                }
                return Response.text(400, e.getMessage());
            } catch (IOException e) {
                closePairingLocked();
                return Response.text(409, "La connexion avec la télé a été coupée : affiche un nouveau code.");
            }
        }
    }

    private void closePairing() {
        synchronized (pairLock) {
            closePairingLocked();
        }
    }

    private void closePairingLocked() {
        if (pairing != null) pairing.close();
        pairing = null;
    }

    // ---- Applis ----

    private List<ResolveInfo> launchables() {
        PackageManager pm = svc.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        List<ResolveInfo> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(svc.getPackageName()) || !seen.add(pkg)) continue;
            out.add(ri);
        }
        return out;
    }

    private String apps() {
        final PackageManager pm = svc.getPackageManager();
        List<ResolveInfo> list = launchables();
        final Collator col = Collator.getInstance(Locale.FRENCH);
        final Map<ResolveInfo, String> labels = new java.util.HashMap<>();
        for (ResolveInfo ri : list) labels.put(ri, String.valueOf(ri.loadLabel(pm)));
        java.util.Collections.sort(list, (a, b) -> col.compare(labels.get(a), labels.get(b)));
        StringBuilder sb = new StringBuilder("[");
        for (ResolveInfo ri : list) {
            String pkg = ri.activityInfo.packageName;
            if (sb.length() > 1) sb.append(',');
            sb.append("{\"pkg\":").append(q(pkg))
                    .append(",\"label\":").append(q(labels.get(ri)))
                    .append(",\"banner\":").append(hasBanner(pm, ri)).append('}');
        }
        return sb.append(']').toString();
    }

    private boolean hasBanner(PackageManager pm, ResolveInfo ri) {
        Boolean b = banners.get(ri.activityInfo.packageName);
        if (b != null) return b;
        boolean has;
        try {
            has = ri.activityInfo.loadBanner(pm) != null;
        } catch (RuntimeException e) {
            has = false;
        }
        banners.put(ri.activityInfo.packageName, has);
        return has;
    }

    private byte[] icon(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        byte[] cached = icons.get(pkg);
        if (cached != null) return cached;
        PackageManager pm = svc.getPackageManager();
        Drawable d = null;
        boolean banner = false;
        for (ResolveInfo ri : launchables()) {
            if (!ri.activityInfo.packageName.equals(pkg)) continue;
            try {
                d = ri.activityInfo.loadBanner(pm);
                banner = d != null;
                if (d == null) d = ri.loadIcon(pm);
            } catch (RuntimeException ignored) {
            }
            break;
        }
        if (d == null) {
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                d = ai.loadIcon(pm);
            } catch (PackageManager.NameNotFoundException | RuntimeException e) {
                return null;
            }
        }
        int w = banner ? 320 : 192, h = banner ? 180 : 192;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        d.setBounds(0, 0, w, h);
        d.draw(c);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.PNG, 100, o);
        bmp.recycle();
        byte[] png = o.toByteArray();
        icons.put(pkg, png);
        return png;
    }

    private void launch(AtvRemote r, String pkg) {
        // 1) Directement, quand Android le permet (Salon au premier plan, par exemple).
        try {
            PackageManager pm = svc.getPackageManager();
            Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
            if (i == null) i = pm.getLaunchIntentForPackage(pkg);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                svc.startActivity(i);
            }
        } catch (RuntimeException ignored) {
        }
        // 2) Par le service de télécommande de la télé, qui a le droit d'ouvrir des applis :
        //    il ouvre salon://open/<appli>, que LaunchActivity transforme en lancement.
        r.launch("salon://open/" + pkg);
    }

    // ---- Outils ----

    private Response asset(String name, String type, String cache) throws IOException {
        InputStream in;
        try {
            in = svc.getAssets().open(name);
        } catch (IOException e) {
            return null;
        }
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return Response.bytes(type, o.toByteArray(), cache);
        } finally {
            in.close();
        }
    }

    private static int num(String s, int def) {
        try {
            return s == null || s.isEmpty() ? def : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** Chaîne JSON. */
    static String q(String s) {
        if (s == null) return "\"\"";
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    b.append("\\\"");
                    break;
                case '\\':
                    b.append("\\\\");
                    break;
                case '\n':
                    b.append("\\n");
                    break;
                case '\r':
                    b.append("\\r");
                    break;
                case '\t':
                    b.append("\\t");
                    break;
                default:
                    if (c < 0x20) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
