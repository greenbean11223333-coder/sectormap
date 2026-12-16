package net.sectormap;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Serves the map page and the live API on the server's own port.
 * Plain sockets only (java.base), so it works inside any Minecraft/NeoForge class loader setup.
 */
public final class WebServer {
    private final Game game;
    private final Path webRoot;
    private ServerSocket socket;
    private ExecutorService pool;
    private volatile boolean running;

    public WebServer(Game game, Path webRoot) {
        this.game = game;
        this.webRoot = webRoot.toAbsolutePath().normalize();
    }

    public void start() throws IOException {
        socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(game.config.bind, game.config.port), 64);
        running = true;
        pool = Executors.newFixedThreadPool(12, r -> {
            Thread t = new Thread(r, "sectormap-web");
            t.setDaemon(true);
            return t;
        });
        Thread acc = new Thread(() -> {
            while (running) {
                try {
                    Socket s = socket.accept();
                    pool.execute(() -> handle(s));
                } catch (IOException e) {
                    if (running) System.err.println("[sectormap] accept failed: " + e);
                } catch (RejectedExecutionException ignored) { }
            }
        }, "sectormap-accept");
        acc.setDaemon(true);
        acc.start();
    }

    public int port() { return socket.getLocalPort(); }

    public void stop() {
        running = false;
        try { socket.close(); } catch (IOException ignored) { }
        if (pool != null) pool.shutdownNow();
    }

    // ---------- HTTP plumbing ----------

    private static final class Req {
        String method, path, rawQuery;
        Map<String, String> headers = new HashMap<>();
        byte[] body = new byte[0];
    }

    private void handle(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(15000);
            InputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = new BufferedOutputStream(sock.getOutputStream());
            Req r = readRequest(in);
            if (r == null) return;
            route(r, out);
            out.flush();
        } catch (IOException | RuntimeException e) {
            // client went away or sent junk: nothing to do
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 16384) throw new IOException("line too long");
        }
        if (c < 0 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static Req readRequest(InputStream in) throws IOException {
        String line = readLine(in);
        if (line == null || line.isEmpty()) return null;
        String[] p = line.split(" ");
        if (p.length < 2) return null;
        Req r = new Req();
        r.method = p[0];
        String target = p[1];
        int q = target.indexOf('?');
        r.path = q < 0 ? target : target.substring(0, q);
        r.rawQuery = q < 0 ? null : target.substring(q + 1);
        String h;
        while ((h = readLine(in)) != null && !h.isEmpty()) {
            int i = h.indexOf(':');
            if (i > 0) r.headers.put(h.substring(0, i).trim().toLowerCase(Locale.ROOT), h.substring(i + 1).trim());
        }
        int len = 0;
        try { len = Integer.parseInt(r.headers.getOrDefault("content-length", "0")); } catch (NumberFormatException ignored) { }
        if (len > 2_000_000) throw new IOException("body too big");
        if (len > 0) {
            r.body = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(r.body, off, len - off);
                if (n < 0) throw new IOException("short body");
                off += n;
            }
        }
        return r;
    }

    private static void send(OutputStream out, int code, String type, byte[] body, String cache, boolean head) throws IOException {
        String reason = code == 200 ? "OK" : code == 400 ? "Bad Request" : code == 403 ? "Forbidden" : code == 404 ? "Not Found" : code == 405 ? "Method Not Allowed" : "Error";
        String h = "HTTP/1.1 " + code + " " + reason + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: " + cache + "\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.ISO_8859_1));
        if (!head) out.write(body);
    }

    private static void json(OutputStream out, int code, String body) throws IOException {
        send(out, code, "application/json; charset=utf-8", body.getBytes(StandardCharsets.UTF_8), "no-store", false);
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> q = new HashMap<>();
        if (raw == null) return q;
        for (String part : raw.split("&")) {
            int i = part.indexOf('=');
            try {
                q.put(URLDecoder.decode(i < 0 ? part : part.substring(0, i), "UTF-8"), i < 0 ? "" : URLDecoder.decode(part.substring(i + 1), "UTF-8"));
            } catch (UnsupportedEncodingException ignored) { }
        }
        return q;
    }

    // ---------- routes ----------

    private void route(Req r, OutputStream out) throws IOException {
        switch (r.path) {
            case "/api/state": {
                long have = -1;
                try { have = Long.parseLong(query(r.rawQuery).getOrDefault("v", "-1")); } catch (NumberFormatException ignored) { }
                long now = game.store.version();
                if (have == now) { json(out, 200, "{\"v\":" + now + "}"); return; }
                if (r.headers.getOrDefault("accept-encoding", "").contains("gzip")) {
                    byte[] b = game.store.dumpGzip();
                    String h = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Encoding: gzip\r\nVary: Accept-Encoding\r\nContent-Length: " + b.length
                            + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
                    out.write(h.getBytes(StandardCharsets.ISO_8859_1));
                    out.write(b);
                } else json(out, 200, game.store.dumpJson());
                return;
            }
            case "/api/whoami": json(out, 200, "{\"owner\":" + isAdmin(query(r.rawQuery).get("token")) + "}"); return;
            case "/api/write": write(r, out); return;
            default: files(r, out);
        }
    }

    private boolean isAdmin(String token) {
        return token != null && !token.isEmpty() && token.equals(game.config.adminToken);
    }

    private static boolean protectedPath(String p) {
        return p.equals("config/lock") || p.equals("config/limits") || p.equals("config/wipe");
    }

    private void write(Req r, OutputStream out) throws IOException {
        if (!"POST".equals(r.method)) { json(out, 405, "{\"error\":\"POST only\"}"); return; }
        try {
            Map<String, Object> req = Json.obj(Json.parse(new String(r.body, StandardCharsets.UTF_8)));
            List<Object> ops = req == null ? null : Json.arr(req.get("ops"));
            if (ops == null) { json(out, 400, "{\"error\":\"no ops\"}"); return; }
            boolean admin = isAdmin(Json.str(req.get("token")));
            List<Store.Op> list = new ArrayList<>();
            for (Object o : ops) {
                Map<String, Object> m = Json.obj(o);
                String path = m == null ? null : Json.str(m.get("path"));
                String op = m == null ? null : Json.str(m.get("op"));
                if (path == null || op == null || !path.matches("[A-Za-z0-9_~.\\-]+/[A-Za-z0-9_~.\\-]+") || path.contains("..")) { json(out, 400, "{\"error\":\"bad path\"}"); return; }
                if (protectedPath(path) && !admin) { json(out, 403, "{\"error\":\"admin only\"}"); return; }
                if (path.startsWith("players/") && !admin) { json(out, 403, "{\"error\":\"use /sector join in game\"}"); return; }
                if ("delete".equals(op)) list.add(new Store.Op(true, path, null));
                else if ("set".equals(op)) {
                    Map<String, Object> data = Json.obj(m.get("data"));
                    if (data == null) { json(out, 400, "{\"error\":\"no data\"}"); return; }
                    list.add(new Store.Op(false, path, data));
                } else { json(out, 400, "{\"error\":\"bad op\"}"); return; }
            }
            json(out, 200, "{\"v\":" + game.store.apply(list) + "}");
        } catch (RuntimeException e) {
            json(out, 400, "{\"error\":\"bad request\"}");
        }
    }

    private static String type(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".html")) return "text/html; charset=utf-8";
        if (n.endsWith(".js")) return "text/javascript; charset=utf-8";
        if (n.endsWith(".css")) return "text/css; charset=utf-8";
        if (n.endsWith(".json")) return "application/json; charset=utf-8";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".svg")) return "image/svg+xml";
        return "application/octet-stream";
    }

    private void files(Req r, OutputStream out) throws IOException {
        boolean head = "HEAD".equals(r.method);
        if (!"GET".equals(r.method) && !head) { send(out, 405, "text/plain", new byte[0], "no-store", true); return; }
        String p = URLDecoder.decode(r.path, "UTF-8");
        if (p.equals("/") || p.isEmpty()) p = "/index.html";
        Path f;
        try { f = webRoot.resolve(p.substring(1)).normalize(); } catch (InvalidPathException e) { f = null; }
        if (f == null || !f.startsWith(webRoot) || !Files.isRegularFile(f)) {
            send(out, 404, "text/plain; charset=utf-8", "Not found".getBytes(StandardCharsets.UTF_8), "no-store", head);
            return;
        }
        boolean page = f.getFileName().toString().endsWith(".html");
        long len = Files.size(f);
        String h = "HTTP/1.1 200 OK\r\nContent-Type: " + type(f.getFileName().toString()) + "\r\nContent-Length: " + len
                + "\r\nCache-Control: " + (page ? "no-cache" : "public, max-age=604800") + "\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.ISO_8859_1));
        if (!head) Files.copy(f, out);   // stream: tile packs are not loaded into memory
    }
}
