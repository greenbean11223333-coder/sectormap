package net.sectormap;

import java.util.*;

/**
 * Watches enemy captures that were started in game. A capture is aborted when the capturer leaves the sector,
 * dies, leaves the overworld or logs out. No Minecraft code in here.
 */
public final class CaptureManager {
    public static final class PInfo {
        public final String uuid, name;
        public final double x, z;
        public final boolean alive, overworld;
        public PInfo(String uuid, String name, double x, double z, boolean alive, boolean overworld) {
            this.uuid = uuid; this.name = name; this.x = x; this.z = z; this.alive = alive; this.overworld = overworld;
        }
    }

    public interface Players { PInfo get(String uuid); }

    public static final class Event {
        public final String type;   // "abort" or "done"
        public final String key, text;
        Event(String type, String key, String text) { this.type = type; this.key = key; this.text = text; }
    }

    private static final class Track {
        String key, uuid, name, teamId;
        long start, end, graceUntil;
    }

    private final Store st;
    private final Map<String, Track> byUuid = new LinkedHashMap<>();

    public CaptureManager(Store st) { this.st = st; }

    public synchronized void register(String uuid, String name, String key, String teamId, long start, long end) {
        Track t = new Track();
        t.key = key; t.uuid = uuid; t.name = name; t.teamId = teamId; t.start = start; t.end = end;
        byUuid.put(uuid, t);
    }

    /** After a server restart: pick up game captures that were still running. Players get a minute to reconnect. */
    public synchronized void rebuild(long now) {
        for (Map.Entry<String, Map<String, Object>> e : st.collection("sectors").entrySet()) {
            Rules.Eff f = Rules.eff(e.getValue(), now);
            if (f == null || f.active == null || Json.str(f.active.get("uuid")) == null) continue;
            Track t = new Track();
            t.key = e.getKey();
            t.uuid = Json.str(f.active.get("uuid"));
            t.name = Json.str(f.active.get("by"));
            t.teamId = Json.str(f.active.get("team"));
            t.start = Json.num(f.active.get("start"), 0);
            t.end = Json.num(f.active.get("end"), 0);
            t.graceUntil = now + 60_000;
            byUuid.put(t.uuid, t);
        }
    }

    public synchronized boolean isCapturing(String uuid) { return byUuid.containsKey(uuid); }

    public synchronized List<Event> tick(long now, Players players) {
        List<Event> out = new ArrayList<>();
        for (Track t : new ArrayList<>(byUuid.values())) {
            Map<String, Object> sec = st.get("sectors/" + t.key);
            Rules.Eff e = Rules.eff(sec, now);
            Map<String, Object> cap = sec == null ? null : Json.obj(sec.get("cap"));
            if (cap == null || Json.num(cap.get("start"), -1) != t.start) { byUuid.remove(t.uuid); continue; }   // changed by the map or an admin
            if (e.active == null) {                                                                              // timer ran out
                byUuid.remove(t.uuid);
                out.add(new Event("done", t.key, Rules.teamName(st, t.teamId) + " captured " + Rules.sname(t.key)
                        + " from " + Rules.teamName(st, Json.str(sec.get("team"))) + "."));
                continue;
            }
            CaptureManager.PInfo p = players.get(t.uuid);
            String why = null;
            if (p == null) { if (now >= t.graceUntil) why = t.name + " logged out"; }
            else if (!p.alive) why = t.name + " died";
            else if (!p.overworld || !Rules.inWorld(p.x, p.z) || !Rules.keyAt(p.x, p.z).equals(t.key)) why = t.name + " left the sector";
            if (why != null) out.addAll(abortTrack(t, why, now));
        }
        return out;
    }

    public synchronized List<Event> playerDied(String uuid, long now) {
        Track t = byUuid.get(uuid);
        return t == null ? Collections.<Event>emptyList() : abortTrack(t, t.name + " died", now);
    }

    public synchronized List<Event> playerLeft(String uuid, long now) {
        Track t = byUuid.get(uuid);
        return t == null ? Collections.<Event>emptyList() : abortTrack(t, t.name + " logged out", now);
    }

    private List<Event> abortTrack(Track t, String why, long now) {
        byUuid.remove(t.uuid);
        List<Event> out = new ArrayList<>();
        if (Rules.abort(st, t.key, why, now))
            out.add(new Event("abort", t.key, "The capture of " + Rules.sname(t.key) + " by " + Rules.teamName(st, t.teamId) + " was aborted: " + why + "."));
        return out;
    }
}
