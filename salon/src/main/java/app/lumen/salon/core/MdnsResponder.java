package app.lumen.salon.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Répond aux questions mDNS (Bonjour) pour « salon.local », afin que l'iPhone
 * trouve la télé par son nom même si la box lui donne une nouvelle adresse IP.
 */
public final class MdnsResponder {
    private static final int PORT = 5353;
    private static final int TYPE_A = 1, TYPE_ANY = 255, CLASS_IN = 1;
    private static final long TTL = 120;

    public interface AddressProvider {
        Inet4Address address();
    }

    private final String host; // ex. "salon.local"
    private final AddressProvider addresses;
    private volatile MulticastSocket socket;
    private volatile boolean running;
    private InetAddress group;

    public MdnsResponder(String label, AddressProvider addresses) {
        this.host = label.toLowerCase(Locale.ROOT) + ".local";
        this.addresses = addresses;
    }

    /** nif : interface réseau à écouter (null = celle par défaut). */
    public synchronized void start(NetworkInterface nif) throws IOException {
        stop();
        group = InetAddress.getByName("224.0.0.251");
        MulticastSocket s = new MulticastSocket(null);
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(PORT));
        s.setTimeToLive(255);
        if (nif != null) {
            s.setNetworkInterface(nif);
            s.joinGroup(new InetSocketAddress(group, PORT), nif);
        } else {
            s.joinGroup(group);
        }
        socket = s;
        running = true;
        Thread t = new Thread(() -> loop(s), "salon-mdns");
        t.setDaemon(true);
        t.start();
        announce();
    }

    public synchronized void stop() {
        running = false;
        if (socket != null) socket.close();
        socket = null;
    }

    /** Annonce spontanée de notre adresse (au démarrage et quand le réseau change). */
    public void announce() {
        MulticastSocket s = socket;
        Inet4Address a = addresses.address();
        if (s == null || a == null) return;
        byte[] msg = response(0, null, a, true);
        try {
            s.send(new DatagramPacket(msg, msg.length, group, PORT));
        } catch (IOException ignored) {
        }
    }

    private void loop(MulticastSocket s) {
        byte[] buf = new byte[9000];
        while (running && !s.isClosed()) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                s.receive(p);
            } catch (SocketException e) {
                return;
            } catch (IOException e) {
                continue;
            }
            try {
                handle(s, p);
            } catch (RuntimeException ignored) {
                // Paquet mal formé : on l'ignore.
            }
        }
    }

    private void handle(MulticastSocket s, DatagramPacket p) {
        byte[] b = p.getData();
        int len = p.getLength();
        if (len < 12) return;
        int id = u16(b, 0);
        int flags = u16(b, 2);
        if ((flags & 0x8000) != 0) return; // une réponse, pas une question
        int qd = u16(b, 4);
        int pos = 12;
        boolean asked = false;
        boolean unicastWanted = false;
        byte[] question = null;
        for (int i = 0; i < qd && pos < len; i++) {
            int start = pos;
            StringBuilder name = new StringBuilder();
            pos = readName(b, len, pos, name);
            if (pos < 0 || pos + 4 > len) return;
            int type = u16(b, pos);
            int cls = u16(b, pos + 2);
            pos += 4;
            if (name.toString().equalsIgnoreCase(host) && (type == TYPE_A || type == TYPE_ANY)
                    && ((cls & 0x7FFF) == CLASS_IN || (cls & 0x7FFF) == TYPE_ANY)) {
                asked = true;
                if ((cls & 0x8000) != 0) unicastWanted = true;
                if (question == null) {
                    question = encodeQuestion(TYPE_A);
                }
            }
            if (start == pos) return;
        }
        if (!asked) return;
        Inet4Address a = addresses.address();
        if (a == null) return;
        try {
            if (p.getPort() != PORT) {
                // Question « classique » (pas un vrai client mDNS) : réponse directe, même identifiant.
                byte[] msg = response(id, question, a, false);
                s.send(new DatagramPacket(msg, msg.length, p.getAddress(), p.getPort()));
            } else {
                byte[] msg = response(0, null, a, true);
                s.send(new DatagramPacket(msg, msg.length, group, PORT));
                if (unicastWanted) s.send(new DatagramPacket(msg, msg.length, p.getAddress(), p.getPort()));
            }
        } catch (IOException ignored) {
        }
    }

    byte[] response(int id, byte[] question, Inet4Address a, boolean multicast) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        w16(o, id);
        w16(o, 0x8400); // réponse faisant autorité
        w16(o, question == null ? 0 : 1);
        w16(o, 1);
        w16(o, 0);
        w16(o, 0);
        if (question != null) o.write(question, 0, question.length);
        writeName(o, host);
        w16(o, TYPE_A);
        w16(o, multicast ? 0x8001 : CLASS_IN); // bit « remplace le cache » en multicast
        long ttl = multicast ? TTL : 10;
        w16(o, (int) (ttl >> 16));
        w16(o, (int) (ttl & 0xFFFF));
        byte[] ip = a.getAddress();
        w16(o, ip.length);
        o.write(ip, 0, ip.length);
        return o.toByteArray();
    }

    private byte[] encodeQuestion(int type) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        writeName(o, host);
        w16(o, type);
        w16(o, CLASS_IN);
        return o.toByteArray();
    }

    private static void writeName(ByteArrayOutputStream o, String name) {
        for (String label : name.split("\\.")) {
            byte[] l = label.getBytes(StandardCharsets.UTF_8);
            o.write(l.length);
            o.write(l, 0, l.length);
        }
        o.write(0);
    }

    /** Lit un nom DNS (avec pointeurs de compression). Renvoie la position après le nom, ou -1. */
    static int readName(byte[] b, int len, int pos, StringBuilder out) {
        int end = -1;
        int jumps = 0;
        while (true) {
            if (pos >= len) return -1;
            int l = b[pos] & 0xFF;
            if (l == 0) {
                pos++;
                break;
            }
            if ((l & 0xC0) == 0xC0) {
                if (pos + 1 >= len || ++jumps > 20) return -1;
                if (end < 0) end = pos + 2;
                pos = ((l & 0x3F) << 8) | (b[pos + 1] & 0xFF);
                continue;
            }
            if (pos + 1 + l > len) return -1;
            if (out.length() > 0) out.append('.');
            out.append(new String(b, pos + 1, l, StandardCharsets.UTF_8));
            pos += 1 + l;
        }
        return end >= 0 ? end : pos;
    }

    private static int u16(byte[] b, int i) {
        return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    }

    private static void w16(ByteArrayOutputStream o, int v) {
        o.write((v >> 8) & 0xFF);
        o.write(v & 0xFF);
    }
}
