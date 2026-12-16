package net.sectormap;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Everything the game side needs: commands, capture watching and chat messages. Still no Minecraft code. */
public final class Game {
    public static final class Config {
        public int port = 8123;
        public String bind = "0.0.0.0";
        public String adminToken = "";
    }

    public static final class Result {
        public final boolean ok;
        public final String text;
        public Result(boolean ok, String text) { this.ok = ok; this.text = text; }
    }

    public final Store store;
    public final CaptureManager captures;
    public final Config config;
    public final Path dir;
    private final ConcurrentLinkedQueue<String> chat = new ConcurrentLinkedQueue<>();
    private volatile List<CaptureManager.PInfo> online = Collections.emptyList();
    private volatile Map<String, String> sbTeams = Collections.emptyMap();   // uuid -> vanilla scoreboard team name
    private final long startedAt;
    private long ticks;

    public Game(Path dir) {
        this.dir = dir;
        this.config = loadConfig(dir);
        this.store = new Store(dir.resolve("store.json"));
        this.store.load();
        this.captures = new CaptureManager(store);
        this.startedAt = System.currentTimeMillis();
        this.captures.rebuild(startedAt);
        // every news item, from the map or from the game, goes to game chat
        this.store.onNews(n -> {
            String text = Json.str(n.get("text"));
            if (text != null && Json.num(n.get("t"), 0) >= startedAt - 5000) chat.add(text);
        });
    }

    private static Config loadConfig(Path dir) {
        Config c = new Config();
        Path f = dir.resolve("config.json");
        boolean write = true;
        try {
            Files.createDirectories(dir);
            if (Files.exists(f)) {
                Map<String, Object> m = Json.obj(Json.parse(new String(Files.readAllBytes(f), StandardCharsets.UTF_8)));
                if (m != null) {
                    c.port = (int) Json.num(m.get("port"), c.port);
                    if (Json.str(m.get("bind")) != null) c.bind = Json.str(m.get("bind"));
                    if (Json.str(m.get("adminToken")) != null) c.adminToken = Json.str(m.get("adminToken"));
                    write = c.adminToken.isEmpty();
                }
            }
            if (c.adminToken.isEmpty()) {
                byte[] b = new byte[12];
                new SecureRandom().nextBytes(b);
                StringBuilder s = new StringBuilder();
                for (byte x : b) s.append(String.format("%02x", x));
                c.adminToken = s.toString();
            }
            if (write) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("port", c.port);
                m.put("bind", c.bind);
                m.put("adminToken", c.adminToken);
                Files.write(f, Json.write(m).replace(",", ",\n  ").replace("{", "{\n  ").replace("}", "\n}").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("[sectormap] config problem: " + e);
            if (c.adminToken.isEmpty()) c.adminToken = Long.toHexString(new SecureRandom().nextLong());
        }
        return c;
    }

    // ---------- state fed in by the game ----------

    public void setOnline(List<CaptureManager.PInfo> players, Map<String, String> scoreboardTeams) {
        this.online = players;
        this.sbTeams = scoreboardTeams;
    }

    public List<CaptureManager.PInfo> online() { return online; }

    public CaptureManager.PInfo findOnline(String uuid) {
        for (CaptureManager.PInfo p : online) if (p.uuid.equals(uuid)) return p;
        return null;
    }

    public Rules.Team teamOf(String uuid) { return Rules.teamOfPlayer(store, uuid, sbTeams.get(uuid)); }

    public List<String> drainChat() {
        List<String> out = new ArrayList<>();
        String s;
        while ((s = chat.poll()) != null) out.add(s);
        return out;
    }

    /** Called about once a second. */
    public void tick(long now) {
        for (CaptureManager.Event e : captures.tick(now, this::findOnline)) if (e.type.equals("done")) chat.add(e.text);   // aborts already post a news item, which goes to chat
        Rules.capitalTick(store, now);
        if (++ticks % 60 == 0) store.pruneNews(400, 300);
    }

    public void playerDied(String uuid, long now) {
        captures.playerDied(uuid, now);   // the abort news item reaches chat by itself
    }

    public void playerLeft(String uuid, long now) {
        captures.playerLeft(uuid, now);
    }

    // ---------- commands ----------

    /** Text for /sector. */
    public List<String> where(CaptureManager.PInfo p, long now) {
        List<String> out = new ArrayList<>();
        if (!p.overworld) { out.add("You are not in the overworld. The sector map only covers the overworld."); return out; }
        if (!Rules.inWorld(p.x, p.z)) { out.add("You are outside the map."); return out; }
        String key = Rules.keyAt(p.x, p.z);
        int[] r = Rules.rect(key);
        out.add("Sector " + Rules.sname(key) + "  X " + r[0] + " to " + r[1] + ", Z " + r[2] + " to " + r[3]);
        Rules.Eff e = Rules.eff(store.get("sectors/" + key), now);
        if (e == null || Rules.team(store, e.team) == null) out.add("Unclaimed. Use /sector claim.");
        else {
            String line = "Held by " + Rules.teamName(store, e.team);
            if (e.by != null && !e.by.isEmpty()) line += " (taken by " + e.by + ")";
            out.add(line);
            if (e.active != null)
                out.add(Rules.teamName(store, Json.str(e.active.get("team"))) + " is capturing it, " + Rules.fmt(Json.num(e.active.get("end"), 0) - now) + " left.");
            else {
                for (Map.Entry<String, Map<String, Object>> c : store.collection("capitals").entrySet())
                    if (key.equals(Json.str(c.getValue().get("k"))) && Json.num(c.getValue().get("at"), -1) == e.at) out.add("This is " + Rules.teamName(store, c.getKey()) + "'s capital.");
            }
        }
        Rules.Team mine = teamOf(p.uuid);
        out.add("Your team: " + (mine == null ? "none (use /sector join <team>)" : mine.name));
        return out;
    }

    public Result capture(CaptureManager.PInfo p, long now) {
        if (!p.overworld || !Rules.inWorld(p.x, p.z)) return new Result(false, "You have to be inside the sector you want to capture, in the overworld.");
        if (!p.alive) return new Result(false, "You are dead.");
        Rules.Team me = teamOf(p.uuid);
        if (me == null) return new Result(false, "You are not on a team. Use /sector join <team>.");
        String key = Rules.keyAt(p.x, p.z);
        String err = Rules.startCapture(store, key, me.id, p.name, p.uuid, now);
        if (err != null) return new Result(false, err);
        captures.register(p.uuid, p.name, key, me.id, now, now + Rules.CAP_MS);
        return new Result(true, "Capture of " + Rules.sname(key) + " started. Stay inside the sector for 20 minutes. Leaving or dying aborts it.");
    }

    public Result claim(CaptureManager.PInfo p, long now) {
        if (!p.overworld || !Rules.inWorld(p.x, p.z)) return new Result(false, "You have to be inside the sector you want to claim, in the overworld.");
        Rules.Team me = teamOf(p.uuid);
        if (me == null) return new Result(false, "You are not on a team. Use /sector join <team>.");
        String key = Rules.keyAt(p.x, p.z);
        String err = Rules.claim(store, key, me.id, p.name, now);
        return err != null ? new Result(false, err) : new Result(true, "You claimed " + Rules.sname(key) + " for " + me.name + ".");
    }

    /** Stops your own team's capture in the sector you stand in. Defenders stop a capture by killing the attacker or pushing them out. */
    public Result abort(CaptureManager.PInfo p, long now) {
        if (!p.overworld || !Rules.inWorld(p.x, p.z)) return new Result(false, "You are not in a sector.");
        String key = Rules.keyAt(p.x, p.z);
        Rules.Eff e = Rules.eff(store.get("sectors/" + key), now);
        if (e == null || e.active == null) return new Result(false, "There is no capture running in this sector.");
        if (Rules.locked(store)) return new Result(false, "The map is locked by the admin right now.");
        Rules.Team me = teamOf(p.uuid);
        if (me == null || !me.id.equals(Json.str(e.active.get("team"))))
            return new Result(false, "Only the attacking team can abort this capture. Kill the attacker or push them out of the sector to stop it.");
        Rules.abort(store, key, p.name + " called it off", now);
        return new Result(true, "Capture of " + Rules.sname(key) + " aborted.");
    }

    public Result join(CaptureManager.PInfo p, String teamName) {
        Rules.Team t = Rules.teamByName(store, teamName);
        if (t == null) {
            StringBuilder names = new StringBuilder();
            for (Rules.Team x : Rules.teams(store)) names.append(names.length() > 0 ? ", " : "").append(x.name);
            return new Result(false, "No team called '" + teamName + "'. Teams: " + (names.length() == 0 ? "none yet, add one on the map" : names));
        }
        if (Rules.locked(store)) return new Result(false, "The map is locked by the admin right now.");
        for (Map.Entry<String, Map<String, Object>> c : store.collection("sectors").entrySet()) {
            Rules.Eff e = Rules.eff(c.getValue(), System.currentTimeMillis());
            if (e != null && e.active != null && p.uuid.equals(Json.str(e.active.get("uuid"))))
                return new Result(false, "You can't change team while you are capturing.");
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("name", p.name);
        d.put("team", t.id);
        store.set("players/" + p.uuid, d);
        return new Result(true, "You joined " + t.name + ".");
    }

    public Result leave(CaptureManager.PInfo p) {
        if (store.get("players/" + p.uuid) == null) return new Result(false, "You didn't join a team with /sector join.");
        if (captures.isCapturing(p.uuid)) return new Result(false, "You can't leave your team while you are capturing.");
        store.delete("players/" + p.uuid);
        return new Result(true, "You left your team.");
    }

    // ---------- overlay data for the game side ----------

    public static final class Active {
        public final String key, capTeam, owner;
        public final long start, end;
        Active(String key, String capTeam, String owner, long start, long end) {
            this.key = key; this.capTeam = capTeam; this.owner = owner; this.start = start; this.end = end;
        }
    }

    public List<Active> activeCaptures(long now) {
        List<Active> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> e : store.collection("sectors").entrySet()) {
            Rules.Eff f = Rules.eff(e.getValue(), now);
            if (f != null && f.active != null)
                out.add(new Active(e.getKey(), Json.str(f.active.get("team")), f.team, Json.num(f.active.get("start"), now), Json.num(f.active.get("end"), now)));
        }
        return out;
    }
}
