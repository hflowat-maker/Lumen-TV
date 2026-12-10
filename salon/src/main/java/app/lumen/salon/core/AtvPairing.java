package app.lumen.salon.core;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Locale;

import javax.net.ssl.SSLSocket;

/**
 * Appairage avec le service de télécommande de Google TV (port 6467, protocole « polo »).
 * start() fait afficher un code à 6 caractères sur la télé ; finish(code) le valide.
 */
public final class AtvPairing implements Closeable {
    public static final int PORT = 6467;

    // OuterMessage
    private static final int F_PROTOCOL_VERSION = 1, F_STATUS = 2, F_PAIRING_REQUEST = 10,
            F_PAIRING_REQUEST_ACK = 11, F_OPTIONS = 20, F_CONFIGURATION = 30,
            F_CONFIGURATION_ACK = 31, F_SECRET = 40, F_SECRET_ACK = 41;
    private static final int STATUS_OK = 200, STATUS_BAD_SECRET = 402;
    private static final int ENCODING_HEX = 3, ROLE_INPUT = 1;

    /** Erreur à montrer telle quelle sur l'iPhone. */
    public static final class PairingException extends Exception {
        public PairingException(String msg) {
            super(msg);
        }
    }

    private final ClientIdentity id;
    private final SSLSocket socket;
    private final InputStream in;
    private final OutputStream out;

    public AtvPairing(ClientIdentity id, String host, int port) throws IOException {
        this.id = id;
        this.socket = id.connect(host, port, 8000);
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
    }

    /** Lance l'appairage : la télé affiche le code. */
    public void start(String clientName) throws IOException, PairingException {
        socket.setSoTimeout(10000);
        send(outer().msg(F_PAIRING_REQUEST, new Pb.W().str(1, "atvremote").str(2, clientName)));
        expect(F_PAIRING_REQUEST_ACK);
        send(outer().msg(F_OPTIONS, new Pb.W()
                .msg(1, encoding())
                .num(3, ROLE_INPUT)));
        expect(F_OPTIONS);
        send(outer().msg(F_CONFIGURATION, new Pb.W()
                .msg(1, encoding())
                .num(2, ROLE_INPUT)));
        expect(F_CONFIGURATION_ACK);
        // La télé affiche maintenant le code ; on attend la saisie sans limite de temps.
        socket.setSoTimeout(0);
    }

    /** Valide le code affiché sur la télé. */
    public void finish(String rawCode) throws IOException, PairingException {
        String code = rawCode == null ? "" : rawCode.trim().replace(" ", "").toUpperCase(Locale.ROOT);
        if (!code.matches("[0-9A-F]{6}")) {
            throw new PairingException("Le code fait 6 caractères (chiffres et lettres A à F).");
        }
        byte[] hash = secret(id.cert, serverCert(), code);
        if ((hash[0] & 0xFF) != Integer.parseInt(code.substring(0, 2), 16)) {
            throw new PairingException("Ce n'est pas le code affiché sur la télé. Vérifie et réessaie.");
        }
        socket.setSoTimeout(10000);
        send(outer().msg(F_SECRET, new Pb.W().bytes(1, hash)));
        expect(F_SECRET_ACK);
    }

    /** SHA-256(module client, exposant client, module télé, exposant télé, fin du code). */
    static byte[] secret(X509Certificate client, X509Certificate server, String code) throws IOException {
        try {
            RSAPublicKey c = ClientIdentity.rsa(client);
            RSAPublicKey s = ClientIdentity.rsa(server);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(ClientIdentity.unsigned(c.getModulus()));
            md.update(ClientIdentity.unsigned(c.getPublicExponent()));
            md.update(ClientIdentity.unsigned(s.getModulus()));
            md.update(ClientIdentity.unsigned(s.getPublicExponent()));
            md.update(hex(code.substring(2)));
            return md.digest();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private X509Certificate serverCert() throws IOException {
        Certificate[] chain = socket.getSession().getPeerCertificates();
        if (chain.length == 0 || !(chain[0] instanceof X509Certificate)) {
            throw new IOException("certificat de la télé introuvable");
        }
        return (X509Certificate) chain[0];
    }

    private static byte[] hex(String s) {
        byte[] r = new byte[s.length() / 2];
        for (int i = 0; i < r.length; i++) r[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return r;
    }

    private static Pb.W encoding() {
        return new Pb.W().num(1, ENCODING_HEX).num(2, 6);
    }

    private static Pb.W outer() {
        return new Pb.W().num(F_PROTOCOL_VERSION, 2).num(F_STATUS, STATUS_OK);
    }

    private void send(Pb.W m) throws IOException {
        Pb.writeFramed(out, m);
    }

    private void expect(int field) throws IOException, PairingException {
        Pb.M m = Pb.readFramed(in);
        long status = m.num(F_STATUS, 0);
        if (status == STATUS_BAD_SECRET) {
            throw new PairingException("La télé a refusé le code. Relance l'appairage.");
        }
        if (status != STATUS_OK) {
            throw new PairingException("La télé a refusé l'appairage (erreur " + status + ").");
        }
        if (!m.has(field)) {
            throw new PairingException("Réponse inattendue de la télé pendant l'appairage.");
        }
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
