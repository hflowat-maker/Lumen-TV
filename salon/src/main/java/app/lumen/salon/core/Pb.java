package app.lumen.salon.core;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Protobuf minimal : juste ce qu'il faut pour les messages de la télécommande Google TV
 * (polo.proto pour l'appairage, remotemessage.proto pour les commandes).
 * Chaque message circule précédé de sa longueur en varint.
 */
public final class Pb {
    private Pb() {}

    /** Écriture d'un message. */
    public static final class W {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        /** Champ numérique, toujours écrit (proto2 « required »). */
        public W num(int field, long v) {
            tag(field, 0);
            raw(out, v);
            return this;
        }

        /** Champ numérique proto3 : omis s'il vaut 0. */
        public W num3(int field, long v) {
            if (v != 0) num(field, v);
            return this;
        }

        public W bytes(int field, byte[] b) {
            tag(field, 2);
            raw(out, b.length);
            out.write(b, 0, b.length);
            return this;
        }

        public W str(int field, String s) {
            return bytes(field, s.getBytes(StandardCharsets.UTF_8));
        }

        /** Chaîne proto3 : omise si vide. */
        public W str3(int field, String s) {
            if (s != null && !s.isEmpty()) str(field, s);
            return this;
        }

        /** Sous-message, écrit même vide (sa présence compte). */
        public W msg(int field, W m) {
            return bytes(field, m.toBytes());
        }

        public byte[] toBytes() {
            return out.toByteArray();
        }

        private void tag(int field, int wireType) {
            raw(out, ((long) field << 3) | wireType);
        }
    }

    static void raw(OutputStream out, long v) {
        try {
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Message lu : champs → valeurs (Long pour les nombres, byte[] pour le reste). */
    public static final class M {
        private final Map<Integer, List<Object>> f = new HashMap<>();

        public static M parse(byte[] b) throws IOException {
            M m = new M();
            int[] pos = {0};
            while (pos[0] < b.length) {
                long key = readVarint(b, pos);
                int field = (int) (key >>> 3);
                int wt = (int) (key & 7);
                Object v;
                switch (wt) {
                    case 0:
                        v = readVarint(b, pos);
                        break;
                    case 1:
                        need(b, pos[0], 8);
                        long l = 0;
                        for (int i = 7; i >= 0; i--) l = (l << 8) | (b[pos[0] + i] & 0xFF);
                        pos[0] += 8;
                        v = l;
                        break;
                    case 2: {
                        int len = (int) readVarint(b, pos);
                        if (len < 0) throw new IOException("longueur négative");
                        need(b, pos[0], len);
                        byte[] c = new byte[len];
                        System.arraycopy(b, pos[0], c, 0, len);
                        pos[0] += len;
                        v = c;
                        break;
                    }
                    case 5:
                        need(b, pos[0], 4);
                        long k = 0;
                        for (int i = 3; i >= 0; i--) k = (k << 8) | (b[pos[0] + i] & 0xFF);
                        pos[0] += 4;
                        v = k;
                        break;
                    default:
                        throw new IOException("type de champ inconnu " + wt);
                }
                List<Object> list = m.f.get(field);
                if (list == null) {
                    list = new ArrayList<>();
                    m.f.put(field, list);
                }
                list.add(v);
            }
            return m;
        }

        public boolean has(int field) {
            return f.containsKey(field);
        }

        public long num(int field, long def) {
            List<Object> l = f.get(field);
            if (l == null) return def;
            Object o = l.get(l.size() - 1);
            return o instanceof Long ? (Long) o : def;
        }

        public byte[] bytes(int field) {
            List<Object> l = f.get(field);
            if (l == null) return null;
            Object o = l.get(l.size() - 1);
            return o instanceof byte[] ? (byte[]) o : null;
        }

        public String str(int field) {
            byte[] b = bytes(field);
            return b == null ? "" : new String(b, StandardCharsets.UTF_8);
        }

        /** Sous-message (vide s'il est absent). */
        public M msg(int field) throws IOException {
            byte[] b = bytes(field);
            return b == null ? new M() : parse(b);
        }
    }

    private static void need(byte[] b, int pos, int n) throws IOException {
        if (pos + n > b.length) throw new IOException("message tronqué");
    }

    private static long readVarint(byte[] b, int[] pos) throws IOException {
        long r = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            if (pos[0] >= b.length) throw new IOException("varint tronqué");
            int c = b[pos[0]++] & 0xFF;
            r |= (long) (c & 0x7F) << shift;
            if ((c & 0x80) == 0) return r;
        }
        throw new IOException("varint trop long");
    }

    /** Envoie un message précédé de sa longueur. */
    public static void writeFramed(OutputStream out, W m) throws IOException {
        byte[] b = m.toBytes();
        ByteArrayOutputStream buf = new ByteArrayOutputStream(b.length + 5);
        raw(buf, b.length);
        buf.write(b, 0, b.length);
        out.write(buf.toByteArray());
        out.flush();
    }

    /** Lit un message précédé de sa longueur (bloquant). */
    public static M readFramed(InputStream in) throws IOException {
        long len = 0;
        for (int shift = 0; ; shift += 7) {
            if (shift >= 35) throw new IOException("longueur invalide");
            int c = in.read();
            if (c < 0) throw new EOFException("connexion fermée");
            len |= (long) (c & 0x7F) << shift;
            if ((c & 0x80) == 0) break;
        }
        if (len > 4 * 1024 * 1024) throw new IOException("message trop gros");
        byte[] b = new byte[(int) len];
        int off = 0;
        while (off < b.length) {
            int n = in.read(b, off, b.length - off);
            if (n < 0) throw new EOFException("connexion fermée");
            off += n;
        }
        return M.parse(b);
    }
}
