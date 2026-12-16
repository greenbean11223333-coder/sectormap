package net.sectormap;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * Document store with the same shape the map page used on Claude: "collection/id" paths holding JSON objects.
 * Every change bumps a version number so the web page and the game can poll cheaply.
 */
public final class Store {
    public static final class Op {
        public final boolean delete;
        public final String path;
        public final Map<String, Object> data;
        public Op(boolean delete, String path, Map<String, Object> data) {
            this.delete = delete;
            this.path = path;
            this.data = data;
        }
    }

    private final Map<String, Map<String, Object>> docs = new TreeMap<>();
    private long version = 1;
    private boolean dirty = false;
    private String cacheJson = null;
    private long cacheVersion = -1;
    private final List<Consumer<Map<String, Object>>> newsListeners = new ArrayList<>();
    private final Path file;

    public Store(Path file) {
        this.file = file;
    }

    public synchronized void load() {
        if (file == null || !Files.exists(file)) return;
        try {
            Map<String, Object> root = Json.obj(Json.parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8)));
            Map<String, Object> d = root == null ? null : Json.obj(root.get("docs"));
            if (d != null) for (Map.Entry<String, Object> e : d.entrySet()) {
                Map<String, Object> v = Json.obj(e.getValue());
                if (v != null) docs.put(e.getKey(), v);
            }
            version++;
        } catch (Exception e) {
            System.err.println("[sectormap] Could not read " + file + ": " + e);
            try { Files.copy(file, file.resolveSibling(file.getFileName() + ".broken-" + System.currentTimeMillis())); } catch (IOException ignored) { }
        }
    }

    public synchronized void saveIfDirty() {
        if (!dirty || file == null) return;
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, dumpJson().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            dirty = false;
        } catch (IOException e) {
            System.err.println("[sectormap] Could not save: " + e);
        }
    }

    public synchronized long version() { return version; }

    public synchronized Map<String, Object> get(String path) { return docs.get(path); }

    /** All docs of one collection, id -> data. */
    public synchronized Map<String, Map<String, Object>> collection(String col) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        String pre = col + "/";
        for (Map.Entry<String, Map<String, Object>> e : ((TreeMap<String, Map<String, Object>>) docs).subMap(pre, col + "0").entrySet())
            if (e.getKey().indexOf('/', pre.length()) < 0)
                out.put(e.getKey().substring(pre.length()), e.getValue());
        return out;
    }

    public synchronized void onNews(Consumer<Map<String, Object>> c) { newsListeners.add(c); }

    public synchronized long apply(List<Op> ops) {
        List<Map<String, Object>> fresh = new ArrayList<>();
        for (Op o : ops) {
            if (o.delete) docs.remove(o.path);
            else {
                boolean isNew = !docs.containsKey(o.path);
                docs.put(o.path, o.data);
                if (isNew && o.path.startsWith("news/")) fresh.add(o.data);
            }
        }
        version++;
        dirty = true;
        for (Map<String, Object> n : fresh) for (Consumer<Map<String, Object>> c : newsListeners) {
            try { c.accept(n); } catch (RuntimeException ignored) { }
        }
        return version;
    }

    public long set(String path, Map<String, Object> data) {
        return apply(Collections.singletonList(new Op(false, path, data)));
    }

    public long delete(String path) {
        return apply(Collections.singletonList(new Op(true, path, null)));
    }

    /** Keeps the newest {@code keep} news items once there are more than {@code max}. The page shows 30. */
    public synchronized void pruneNews(int max, int keep) {
        Map<String, Map<String, Object>> n = collection("news");
        if (n.size() <= max) return;
        List<Map.Entry<String, Map<String, Object>>> l = new ArrayList<>(n.entrySet());
        l.sort((a, b) -> Long.compare(Json.num(a.getValue().get("t"), 0), Json.num(b.getValue().get("t"), 0)));
        List<Op> ops = new ArrayList<>();
        for (int i = 0; i < l.size() - keep; i++) ops.add(new Op(true, "news/" + l.get(i).getKey(), null));
        apply(ops);
    }

    private byte[] gz;
    private long gzVersion = -1;

    /** The full state, gzip-compressed, cached per version (the state is mostly repeated keys, so it shrinks about 10x). */
    public synchronized byte[] dumpGzip() {
        if (gzVersion == version && gz != null) return gz;
        try {
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            try (java.util.zip.GZIPOutputStream z = new java.util.zip.GZIPOutputStream(b)) { z.write(dumpJson().getBytes(StandardCharsets.UTF_8)); }
            gz = b.toByteArray();
            gzVersion = version;
        } catch (IOException e) { throw new RuntimeException(e); }
        return gz;
    }

    public synchronized String dumpJson() {
        if (cacheVersion == version && cacheJson != null) return cacheJson;
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("v", version);
        root.put("docs", docs);
        cacheJson = Json.write(root);
        cacheVersion = version;
        return cacheJson;
    }
}
