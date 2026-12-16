package net.sectormap;

import java.util.*;

/** The sector-capture rules. Mirrors what the map page does, so both sides always agree. No Minecraft code in here. */
public final class Rules {
    private Rules() {}

    public static final int SZ = 275, X0 = -12288, Z0 = -6144, W = 24576, H = 12288;
    public static final long CAP_MS = 20L * 60 * 1000, CD_MS = 90L * 60 * 1000, WAR_MS = 2L * 3600 * 1000, CLAIM_CD_MS = 5000;

    public static final class Team {
        public final String id, name, color;
        Team(String id, String name, String color) { this.id = id; this.name = name; this.color = color; }
    }

    /** Effective state of a sector: finished captures count as owned by the capturer. */
    public static final class Eff {
        public String team, by;
        public long at;
        public Map<String, Object> active;   // the running capture, or null
    }

    public static String key(int cx, int cz) { return cx + "_" + cz; }

    public static int[] sectorOf(double x, double z) {
        int cx = (int) Math.floor(x / SZ), cz = (int) Math.floor(z / SZ);
        return new int[]{Math.max(-45, Math.min(44, cx)), Math.max(-23, Math.min(22, cz))};
    }

    public static String keyAt(double x, double z) {
        int[] s = sectorOf(x, z);
        return key(s[0], s[1]);
    }

    /** x1, x2, z1, z2 of a sector key such as "-3_5". */
    public static int[] rect(String key) {
        String[] p = key.split("_");
        int cx = Integer.parseInt(p[0]), cz = Integer.parseInt(p[1]);
        return new int[]{cx == -45 ? X0 : cx * SZ, cx == 44 ? -X0 : cx * SZ + SZ, Math.max(cz * SZ, Z0), Math.min(cz * SZ + SZ, -Z0)};
    }

    public static boolean inWorld(double x, double z) { return x >= X0 && x < -X0 && z >= Z0 && z < -Z0; }

    public static Eff eff(Map<String, Object> s, long now) {
        if (s == null) return null;
        Eff e = new Eff();
        Map<String, Object> cap = Json.obj(s.get("cap"));
        if (cap != null && now >= Json.num(cap.get("end"), 0)) {
            e.team = Json.str(cap.get("team"));
            e.by = Json.str(cap.get("by"));
            e.at = Json.num(cap.get("end"), 0);
            e.active = null;
        } else {
            e.team = Json.str(s.get("team"));
            e.by = Json.str(s.get("by"));
            e.at = Json.num(s.get("at"), 0);
            e.active = cap;
        }
        return e;
    }

    // ---------- lookups ----------

    public static List<Team> teams(Store st) {
        List<Team> out = new ArrayList<>();
        Map<String, Object> m = st.get("config/main");
        List<Object> l = m == null ? null : Json.arr(m.get("teams"));
        if (l != null) for (Object o : l) {
            Map<String, Object> t = Json.obj(o);
            if (t != null && Json.str(t.get("id")) != null)
                out.add(new Team(Json.str(t.get("id")), String.valueOf(t.get("name")), String.valueOf(t.get("color"))));
        }
        return out;
    }

    public static Team team(Store st, String id) {
        if (id == null) return null;
        for (Team t : teams(st)) if (t.id.equals(id)) return t;
        return null;
    }

    public static Team teamByName(Store st, String name) {
        if (name == null) return null;
        String n = name.trim();
        for (Team t : teams(st)) if (t.name.equalsIgnoreCase(n) || t.id.equalsIgnoreCase(n)) return t;
        return null;
    }

    public static String teamName(Store st, String id) {
        Team t = team(st, id);
        return t == null ? "A team" : t.name;
    }

    public static boolean locked(Store st) {
        Map<String, Object> l = st.get("config/lock");
        return l != null && Json.bool(l.get("on"));
    }

    public static String warKey(String a, String b) { return a.compareTo(b) <= 0 ? a + "~" + b : b + "~" + a; }

    public static Map<String, Object> war(Store st, String a, String b) { return st.get("wars/" + warKey(a, b)); }

    public static boolean warActive(Map<String, Object> w, long now) {
        return w != null && now >= Json.num(w.get("at"), 0) + WAR_MS;
    }

    public static int holdCount(Store st, String tid, long now) {
        int n = 0;
        for (Map<String, Object> s : st.collection("sectors").values()) {
            Eff e = eff(s, now);
            if (e == null) continue;
            if (tid.equals(e.team)) n++;
            if (e.active != null && tid.equals(Json.str(e.active.get("team")))) n++;
        }
        return n;
    }

    public static int limitOf(Store st, String tid) {
        Map<String, Object> l = st.get("config/limits");
        if (l == null) return 0;
        Map<String, Object> t = Json.obj(l.get("teams"));
        long v = (t != null && t.get(tid) instanceof Number) ? Json.num(t.get(tid), 0) : Json.num(l.get("def"), 0);
        return v > 0 ? (int) v : 0;
    }

    public static String limitMsg(Store st, String tid, long now) {
        int L = limitOf(st, tid);
        if (L > 0 && holdCount(st, tid, now) >= L)
            return "Your team is at its limit of " + L + " sector" + (L > 1 ? "s" : "") + ".";
        return null;
    }

    public static long cooldownUntil(Store st, String tid) {
        Map<String, Object> c = st.get("cooldowns/" + tid);
        return c == null ? 0 : Json.num(c.get("until"), 0);
    }

    public static String capturingKey(Store st, String tid, long now) {
        for (Map.Entry<String, Map<String, Object>> e : st.collection("sectors").entrySet()) {
            Eff f = eff(e.getValue(), now);
            if (f != null && f.active != null && tid.equals(Json.str(f.active.get("team")))) return e.getKey();
        }
        return null;
    }

    /** The team a player plays for: a team picked with /sector join, else a vanilla scoreboard team with the same name. */
    public static Team teamOfPlayer(Store st, String uuid, String scoreboardTeam) {
        Map<String, Object> p = st.get("players/" + uuid);
        if (p != null) {
            Team t = team(st, Json.str(p.get("team")));
            if (t != null) return t;
        }
        return scoreboardTeam == null ? null : teamByName(st, scoreboardTeam);
    }

    public static void news(Store st, String kind, String text, String teamId, long now) {
        String r = Long.toString(new Random().nextLong() & Long.MAX_VALUE, 36);
        news(st, kind, text, teamId, now, now + (r + "0000").substring(0, 4));
    }

    public static void news(Store st, String kind, String text, String teamId, long now, String id) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("t", now);
        n.put("kind", kind);
        n.put("text", text);
        n.put("tm", teamId == null ? "" : teamId);
        st.set("news/" + id, n);
    }

    public static String sname(String key) { return "(" + key.replace("_", ", ") + ")"; }

    // ---------- actions ----------

    /** Claim an unclaimed sector. Returns an error message, or null on success. */
    public static String claim(Store st, String key, String tid, String who, long now) {
      synchronized (st) {   // read-check-write in one step, so a web write can't slip in between
        if (locked(st)) return "The map is locked by the admin right now.";
        Team me = team(st, tid);
        if (me == null) return "You are not on a team. Use /sector join <team>.";
        Eff e = eff(st.get("sectors/" + key), now);
        if (e != null && team(st, e.team) != null) return "That sector already belongs to " + teamName(st, e.team) + ".";
        String lm = limitMsg(st, tid, now);
        if (lm != null) return lm;
        long last = 0;
        for (Map<String, Object> s : st.collection("sectors").values())
            if (tid.equals(Json.str(s.get("team"))) && s.get("cap") == null) last = Math.max(last, Json.num(s.get("at"), 0));
        long left = last + CLAIM_CD_MS - now;
        if (left > 0) return "Wait " + (long) Math.ceil(left / 1000.0) + " more second" + (left > 1000 ? "s" : "") + " before claiming another unclaimed sector.";
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("team", tid);
        d.put("by", who);
        d.put("at", now);
        st.set("sectors/" + key, d);
        news(st, "capture", (who.isEmpty() ? "Someone" : who) + " claimed " + sname(key) + " for " + me.name, tid, now);
        return null;
      }
    }

    /** Start a 20 minute enemy capture. Returns an error message, or null on success. */
    public static String startCapture(Store st, String key, String tid, String who, String uuid, long now) {
      synchronized (st) {
        if (locked(st)) return "The map is locked by the admin right now.";
        Team me = team(st, tid);
        if (me == null) return "You are not on a team. Use /sector join <team>.";
        Map<String, Object> sec = st.get("sectors/" + key);
        Eff e = eff(sec, now);
        if (e == null || team(st, e.team) == null) return "This sector is unclaimed. Use /sector claim.";
        if (e.team.equals(tid)) return "Your team already holds this sector.";
        if (e.active != null) return "This sector is already being captured.";
        String lm = limitMsg(st, tid, now);
        if (lm != null) return lm + " Ask the map owner to raise it.";
        Map<String, Object> w = war(st, tid, e.team);
        if (w == null) return "You must declare war on " + teamName(st, e.team) + " on the map before capturing their sectors.";
        if (!warActive(w, now)) return "The war with " + teamName(st, e.team) + " starts in " + fmt(Json.num(w.get("at"), 0) + WAR_MS - now) + ".";
        if (capturingKey(st, tid, now) != null) return "Your team is already capturing a sector. The cooldown starts when it ends or is aborted.";
        long until = cooldownUntil(st, tid);
        if (until > now) return "Your team is on cooldown for another " + fmt(until - now) + ".";
        long end = now + CAP_MS;
        Map<String, Object> cap = new LinkedHashMap<>();
        cap.put("team", tid);
        cap.put("by", who);
        cap.put("start", now);
        cap.put("end", end);
        cap.put("uuid", uuid);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("team", e.team);
        d.put("by", e.by == null ? "" : e.by);
        d.put("at", e.at);
        d.put("cap", cap);
        Map<String, Object> cd = new LinkedHashMap<>();
        cd.put("until", end + CD_MS);
        List<Store.Op> ops = new ArrayList<>();
        ops.add(new Store.Op(false, "sectors/" + key, d));
        ops.add(new Store.Op(false, "cooldowns/" + tid, cd));
        st.apply(ops);
        news(st, "attack", me.name + " began capturing " + sname(key) + " from " + teamName(st, e.team) + ". It will fall in 20 minutes.", tid, now);
        return null;
      }
    }

    /** Abort a running capture: the sector stays with its owner, the capturer gets the 90 minute cooldown. */
    public static boolean abort(Store st, String key, String reason, long now) {
      synchronized (st) {
        Map<String, Object> sec = st.get("sectors/" + key);
        Eff e = eff(sec, now);
        if (e == null || e.active == null) return false;
        String capTeam = Json.str(e.active.get("team"));
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("team", Json.str(sec.get("team")));
        d.put("by", sec.get("by") == null ? "" : sec.get("by"));
        d.put("at", Json.num(sec.get("at"), 0));
        Map<String, Object> cd = new LinkedHashMap<>();
        cd.put("until", now + CD_MS);
        List<Store.Op> ops = new ArrayList<>();
        ops.add(new Store.Op(false, "sectors/" + key, d));
        ops.add(new Store.Op(false, "cooldowns/" + capTeam, cd));
        st.apply(ops);
        news(st, "abort", "The capture of " + sname(key) + " by " + teamName(st, capTeam) + " was aborted" + (reason == null || reason.isEmpty() ? "" : ": " + reason), Json.str(sec.get("team")), now);
        return true;
      }
    }

    // ---------- capitals (moved here from the page so the 24 h timers run even when nobody has the map open) ----------

    public static final long DAY_MS = 24L * 3600 * 1000;

    /** Same hash the page used to pick a random capital, so both agree. */
    static long hashStr(String x) {
        int h = (int) 2166136261L;
        for (int i = 0; i < x.length(); i++) { h ^= x.charAt(i); h *= 16777619; }
        return Integer.toUnsignedLong(h);
    }

    /** Runs the capital release / removal / random pick timers. Mirrors the page's old capTick. */
    public static void capitalTick(Store st, long now) {
      synchronized (st) {
        for (Map.Entry<String, Map<String, Object>> en : st.collection("capitals").entrySet()) {
            String tid = en.getKey();
            Map<String, Object> c = en.getValue();
            Team tm = team(st, tid);
            if (tm == null) continue;
            String k = Json.str(c.get("k"));
            Map<String, Object> rel = Json.obj(c.get("rel"));
            long wait = Json.num(c.get("wait"), 0);
            String act = null;
            if (rel != null && k != null && !k.isEmpty()) {
                long relAt = Json.num(rel.get("at"), 0);
                boolean due = now >= relAt + DAY_MS, remove = "remove".equals(Json.str(rel.get("mode")));
                Eff e = eff(st.get("sectors/" + k), now);
                if (e == null) act = (due && !remove) ? "waitonly" : "drop";
                else if (!tid.equals(e.team) || e.at != Json.num(c.get("at"), -1)) act = "drop";
                else if (due && remove) act = "remove";
                else if (due && e.active == null) act = "release";
                if (act == null) continue;
                switch (act) {
                    case "drop": st.delete("capitals/" + tid); break;
                    case "waitonly": st.set("capitals/" + tid, capDoc("", 0, relAt + DAY_MS)); break;
                    case "remove":
                        st.delete("capitals/" + tid);
                        news(st, "capital", tm.name + "'s capital " + sname(k) + " was removed.", tid, now, "capd" + tid + relAt);
                        break;
                    default: {
                        long w = relAt + DAY_MS;
                        List<Store.Op> ops = new ArrayList<>();
                        ops.add(new Store.Op(false, "capitals/" + tid, capDoc("", 0, w)));
                        ops.add(new Store.Op(true, "sectors/" + k, null));
                        st.apply(ops);
                        news(st, "capital", tm.name + "'s capital " + sname(k) + " was released. They have 24 hours to name a new capital or one is chosen at random.", tid, now, "capr" + tid + w);
                    }
                }
            } else if (wait > 0 && now >= wait + DAY_MS) {
                List<String> cand = new ArrayList<>();
                for (Map.Entry<String, Map<String, Object>> s : st.collection("sectors").entrySet()) {
                    Eff e = eff(s.getValue(), now);
                    if (e != null && tid.equals(e.team) && e.active == null) cand.add(s.getKey());
                }
                if (cand.isEmpty()) { st.delete("capitals/" + tid); continue; }
                Collections.sort(cand);
                String pick = cand.get((int) (hashStr(tid + "|" + wait) % cand.size()));
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("k", pick);
                d.put("at", eff(st.get("sectors/" + pick), now).at);
                st.set("capitals/" + tid, d);
                news(st, "capital", tm.name + " didn't name a new capital in time, so " + sname(pick) + " was chosen at random.", tid, now, "capx" + tid + wait);
            }
        }
      }
    }

    private static Map<String, Object> capDoc(String k, long at, long wait) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("k", k);
        d.put("at", at);
        d.put("wait", wait);
        return d;
    }

    public static String fmt(long ms) {
        long s = Math.max(0, (ms + 999) / 1000);
        long h = s / 3600, m = s % 3600 / 60, r = s % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, r) : String.format("%d:%02d", m, r);
    }
}
