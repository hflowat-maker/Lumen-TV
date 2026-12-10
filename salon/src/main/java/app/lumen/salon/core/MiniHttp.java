package app.lumen.salon.core;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Petit serveur HTTP/1.1 (connexions persistantes) pour la page de télécommande. */
public final class MiniHttp {

    public static final class Request {
        public String method = "";
        public String path = "/";
        public final Map<String, String> query = new HashMap<>();
        public final Map<String, String> headers = new HashMap<>();
        public byte[] body = new byte[0];

        public String q(String name) {
            String v = query.get(name);
            return v == null ? "" : v;
        }

        public String bodyText() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    public static final class Response {
        public int status = 200;
        public String type = "text/plain; charset=utf-8";
        public byte[] body = new byte[0];
        public String cache = "no-store";

        public static Response text(int status, String s) {
            Response r = new Response();
            r.status = status;
            r.body = s.getBytes(StandardCharsets.UTF_8);
            return r;
        }

        public static Response json(String s) {
            Response r = text(200, s);
            r.type = "application/json; charset=utf-8";
            return r;
        }

        public static Response bytes(String type, byte[] b, String cache) {
            Response r = new Response();
            r.type = type;
            r.body = b;
            r.cache = cache;
            return r;
        }
    }

    public interface Handler {
        Response handle(Request r) throws Exception;
    }

    private final Handler handler;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private volatile ServerSocket server;

    public MiniHttp(Handler handler) {
        this.handler = handler;
    }

    public void start(int port) throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port), 64);
        server = ss;
        Thread t = new Thread(() -> {
            while (!ss.isClosed()) {
                try {
                    Socket c = ss.accept();
                    pool.execute(() -> serve(c));
                } catch (IOException e) {
                    if (ss.isClosed()) return;
                }
            }
        }, "salon-http");
        t.setDaemon(true);
        t.start();
    }

    public void stop() {
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        pool.shutdownNow();
    }

    private void serve(Socket c) {
        try {
            c.setTcpNoDelay(true);
            c.setSoTimeout(30_000);
            InputStream in = new BufferedInputStream(c.getInputStream());
            OutputStream out = c.getOutputStream();
            while (true) {
                Request req;
                try {
                    req = read(in);
                } catch (SocketTimeoutException e) {
                    return;
                }
                if (req == null) return;
                Response res;
                try {
                    res = handler.handle(req);
                    if (res == null) res = Response.text(404, "Introuvable");
                } catch (Exception e) {
                    res = Response.text(500, e.getMessage() == null ? "Erreur" : e.getMessage());
                }
                boolean close = "close".equalsIgnoreCase(req.headers.get("connection"));
                StringBuilder h = new StringBuilder();
                h.append("HTTP/1.1 ").append(res.status).append(' ').append(reason(res.status)).append("\r\n");
                h.append("Content-Type: ").append(res.type).append("\r\n");
                h.append("Content-Length: ").append(res.body.length).append("\r\n");
                h.append("Cache-Control: ").append(res.cache).append("\r\n");
                h.append("Connection: ").append(close ? "close" : "keep-alive").append("\r\n\r\n");
                out.write(h.toString().getBytes(StandardCharsets.UTF_8));
                if (!"HEAD".equals(req.method)) out.write(res.body);
                out.flush();
                if (close) return;
            }
        } catch (IOException ignored) {
        } finally {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static Request read(InputStream in) throws IOException {
        String line = readLine(in);
        while (line != null && line.isEmpty()) line = readLine(in);
        if (line == null) return null;
        String[] parts = line.split(" ");
        if (parts.length < 2) throw new IOException("requête invalide");
        Request r = new Request();
        r.method = parts[0].toUpperCase(Locale.ROOT);
        String target = parts[1];
        int qi = target.indexOf('?');
        r.path = decode(qi < 0 ? target : target.substring(0, qi));
        if (qi >= 0) {
            for (String kv : target.substring(qi + 1).split("&")) {
                if (kv.isEmpty()) continue;
                int e = kv.indexOf('=');
                if (e < 0) r.query.put(decode(kv), "");
                else r.query.put(decode(kv.substring(0, e)), decode(kv.substring(e + 1)));
            }
        }
        String h;
        while ((h = readLine(in)) != null && !h.isEmpty()) {
            int colon = h.indexOf(':');
            if (colon > 0) {
                r.headers.put(h.substring(0, colon).trim().toLowerCase(Locale.ROOT), h.substring(colon + 1).trim());
            }
        }
        String cl = r.headers.get("content-length");
        if (cl != null) {
            int len;
            try {
                len = Integer.parseInt(cl.trim());
            } catch (NumberFormatException e) {
                throw new IOException("longueur invalide");
            }
            if (len < 0 || len > 1024 * 1024) throw new IOException("corps trop gros");
            byte[] b = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(b, off, len - off);
                if (n < 0) throw new IOException("corps tronqué");
                off += n;
            }
            r.body = b;
        }
        return r;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16 * 1024) throw new IOException("ligne trop longue");
        }
        if (c < 0 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return s;
        }
    }

    private static String reason(int status) {
        switch (status) {
            case 200:
                return "OK";
            case 400:
                return "Bad Request";
            case 404:
                return "Not Found";
            case 409:
                return "Conflict";
            default:
                return status >= 500 ? "Server Error" : "Status";
        }
    }
}
