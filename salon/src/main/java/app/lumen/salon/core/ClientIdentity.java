package app.lumen.salon.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * Identité de Salon auprès de la télé : une clé RSA et un certificat auto-signé,
 * créés une fois puis gardés dans le dossier privé de l'appli. La télé mémorise
 * ce certificat lors de l'appairage.
 */
public final class ClientIdentity {
    private static final String ALIAS = "salon";

    public final PrivateKey key;
    public final X509Certificate cert;
    private final SSLContext ctx;

    private ClientIdentity(PrivateKey key, X509Certificate cert) throws Exception {
        this.key = key;
        this.cert = cert;
        ctx = SSLContext.getInstance("TLS");
        ctx.init(new KeyManager[]{new FixedKeyManager()}, new TrustManager[]{new TrustAll()}, new SecureRandom());
    }

    public static synchronized ClientIdentity loadOrCreate(File dir) throws Exception {
        File kf = new File(dir, "client.key");
        File cf = new File(dir, "client.crt");
        if (kf.exists() && cf.exists()) {
            try {
                PrivateKey k = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(readFile(kf)));
                X509Certificate c = parseCert(readFile(cf));
                return new ClientIdentity(k, c);
            } catch (Exception e) {
                // Fichiers abîmés : on recrée une identité (il faudra réappairer).
            }
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048, new SecureRandom());
        KeyPair kp = g.generateKeyPair();
        byte[] der = selfSigned(kp, "atvremote");
        writeFile(kf, kp.getPrivate().getEncoded());
        writeFile(cf, der);
        return new ClientIdentity(kp.getPrivate(), parseCert(der));
    }

    /** La télé a accepté la connexion mais a refusé la négociation TLS (souvent : certificat inconnu). */
    public static final class HandshakeFailed extends IOException {
        HandshakeFailed(IOException cause) {
            super(cause.getMessage(), cause);
        }
    }

    /** Connexion TLS avec notre certificat client ; on accepte celui de la télé quel qu'il soit. */
    public SSLSocket connect(String host, int port, int timeoutMs) throws IOException {
        Socket raw = new Socket();
        try {
            raw.connect(new InetSocketAddress(host, port), timeoutMs);
        } catch (IOException e) {
            try {
                raw.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
        try {
            raw.setTcpNoDelay(true);
            raw.setSoTimeout(timeoutMs);
            SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(raw, host, port, true);
            s.setUseClientMode(true);
            s.setSoTimeout(timeoutMs);
            s.startHandshake();
            return s;
        } catch (IOException e) {
            try {
                raw.close();
            } catch (IOException ignored) {
            }
            throw new HandshakeFailed(e);
        }
    }

    /** Entier positif en octets big-endian, sans octet de signe (comme int.to_bytes en Python). */
    static byte[] unsigned(BigInteger v) {
        byte[] b = v.toByteArray();
        int i = 0;
        while (i < b.length - 1 && b[i] == 0) i++;
        byte[] r = new byte[b.length - i];
        System.arraycopy(b, i, r, 0, r.length);
        return r;
    }

    static RSAPublicKey rsa(X509Certificate c) throws IOException {
        if (!(c.getPublicKey() instanceof RSAPublicKey)) throw new IOException("clé non RSA");
        return (RSAPublicKey) c.getPublicKey();
    }

    // ---- Certificat auto-signé en DER (équivalent de celui d'androidtvremote2) ----

    static byte[] selfSigned(KeyPair kp, String cn) throws Exception {
        byte[] name = seq(set(seq(oid("2.5.4.3"), tlv(0x0C, cn.getBytes(StandardCharsets.UTF_8)))));
        byte[] sigAlg = seq(oid("1.2.840.113549.1.1.11"), new byte[]{0x05, 0x00});
        long now = System.currentTimeMillis();
        byte[] validity = seq(utcTime(new Date(now - 24L * 3600 * 1000)),
                utcTime(new Date(now + 10L * 365 * 24 * 3600 * 1000)));
        byte[] serial = new byte[8];
        new SecureRandom().nextBytes(serial);
        serial[0] &= 0x7F;
        if (serial[0] == 0) serial[0] = 1;
        byte[] basicConstraints = seq(oid("2.5.29.19"),
                tlv(0x04, seq(new byte[]{0x01, 0x01, (byte) 0xFF}, new byte[]{0x02, 0x01, 0x00})));
        byte[] san = seq(oid("2.5.29.17"),
                tlv(0x04, seq(tlv(0x82, cn.getBytes(StandardCharsets.US_ASCII)))));
        byte[] tbs = seq(
                tlv(0xA0, new byte[]{0x02, 0x01, 0x02}),
                tlv(0x02, serial),
                sigAlg,
                name,
                validity,
                name,
                kp.getPublic().getEncoded(),
                tlv(0xA3, seq(basicConstraints, san)));
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(kp.getPrivate());
        s.update(tbs);
        byte[] sig = s.sign();
        byte[] bits = new byte[sig.length + 1];
        System.arraycopy(sig, 0, bits, 1, sig.length);
        return seq(tbs, sigAlg, tlv(0x03, bits));
    }

    private static byte[] utcTime(Date d) {
        SimpleDateFormat f = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return tlv(0x17, f.format(d).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] oid(String dotted) {
        String[] p = dotted.split("\\.");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(Integer.parseInt(p[0]) * 40 + Integer.parseInt(p[1]));
        for (int i = 2; i < p.length; i++) {
            long v = Long.parseLong(p[i]);
            byte[] tmp = new byte[10];
            int n = 0;
            do {
                tmp[n++] = (byte) (v & 0x7F);
                v >>>= 7;
            } while (v != 0);
            for (int j = n - 1; j >= 0; j--) o.write(tmp[j] | (j > 0 ? 0x80 : 0));
        }
        return tlv(0x06, o.toByteArray());
    }

    private static byte[] seq(byte[]... parts) {
        return tlv(0x30, concat(parts));
    }

    private static byte[] set(byte[]... parts) {
        return tlv(0x31, concat(parts));
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    private static byte[] tlv(int tag, byte[] content) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        int len = content.length;
        if (len < 0x80) {
            o.write(len);
        } else if (len < 0x100) {
            o.write(0x81);
            o.write(len);
        } else if (len < 0x10000) {
            o.write(0x82);
            o.write(len >> 8);
            o.write(len & 0xFF);
        } else {
            o.write(0x83);
            o.write(len >> 16);
            o.write((len >> 8) & 0xFF);
            o.write(len & 0xFF);
        }
        o.write(content, 0, content.length);
        return o.toByteArray();
    }

    private static X509Certificate parseCert(byte[] der) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der));
    }

    static byte[] readFile(File f) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return o.toByteArray();
        } finally {
            in.close();
        }
    }

    static void writeFile(File f, byte[] data) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        FileOutputStream o = new FileOutputStream(tmp);
        try {
            o.write(data);
            o.getFD().sync();
        } finally {
            o.close();
        }
        if (!tmp.renameTo(f)) throw new IOException("écriture impossible : " + f);
    }

    // ---- TLS ----

    /** Présente toujours notre certificat, quelle que soit la liste d'autorités annoncée par la télé. */
    private final class FixedKeyManager extends X509ExtendedKeyManager {
        @Override
        public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
            return ALIAS;
        }

        @Override
        public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, SSLEngine engine) {
            return ALIAS;
        }

        @Override
        public String[] getClientAliases(String keyType, Principal[] issuers) {
            return new String[]{ALIAS};
        }

        @Override
        public String[] getServerAliases(String keyType, Principal[] issuers) {
            return null;
        }

        @Override
        public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
            return null;
        }

        @Override
        public X509Certificate[] getCertificateChain(String alias) {
            return new X509Certificate[]{cert};
        }

        @Override
        public PrivateKey getPrivateKey(String alias) {
            return key;
        }
    }

    /** La télé présente un certificat auto-signé : on l'accepte (réseau local). */
    private static final class TrustAll extends X509ExtendedTrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
