package app.lumen.salon;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

/** Adresse de la télé sur le réseau local (Wi-Fi ou Ethernet). */
final class Net {
    private Net() {}

    static Inet4Address ipv4(Context ctx) {
        try {
            LinkProperties lp = activeLink(ctx);
            if (lp != null) {
                for (LinkAddress la : lp.getLinkAddresses()) {
                    InetAddress a = la.getAddress();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) return (Inet4Address) a;
                }
            }
        } catch (RuntimeException ignored) {
        }
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) return (Inet4Address) a;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static String ip(Context ctx) {
        Inet4Address a = ipv4(ctx);
        return a == null ? null : a.getHostAddress();
    }

    /** Interface réseau à écouter pour le mDNS. */
    static NetworkInterface iface(Context ctx) {
        try {
            LinkProperties lp = activeLink(ctx);
            if (lp != null && lp.getInterfaceName() != null) {
                NetworkInterface ni = NetworkInterface.getByName(lp.getInterfaceName());
                if (ni != null) return ni;
            }
            Inet4Address a = ipv4(ctx);
            if (a != null) return NetworkInterface.getByInetAddress(a);
        } catch (Exception ignored) {
        }
        return null;
    }

    private static LinkProperties activeLink(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        Network n = cm.getActiveNetwork();
        return n == null ? null : cm.getLinkProperties(n);
    }
}
