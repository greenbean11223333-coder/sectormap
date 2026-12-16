import net.sectormap.*;
import java.nio.file.*;
import java.util.*;

public class CoreTest {
    static int fails = 0, checks = 0;
    static final long HASH_RED = 3950339419L;
    static void ok(String name, boolean c) { checks++; if (!c) { fails++; System.out.println("FAIL: " + name); } }
    static Map<String,Object> m(Object... kv) { Map<String,Object> r = new LinkedHashMap<>(); for (int i = 0; i < kv.length; i += 2) r.put((String) kv[i], kv[i+1]); return r; }
    static CaptureManager.PInfo pl(String id, String name, double x, double z, boolean alive) { return new CaptureManager.PInfo(id, name, x, z, alive, true); }

    public static void main(String[] a) throws Exception {
        Path dir = Files.createTempDirectory("sm");
        Game g = new Game(dir);
        Store st = g.store;
        long t0 = 1_800_000_000_000L;
        // teams
        st.set("config/main", m("teams", Arrays.asList(m("id","red","name","Red","color","#f00"), m("id","blue","name","Blue","color","#00f"), m("id","green","name","Green","color","#0f0"))));
        // sector (0,0) = X 0..275, Z 0..275 owned by blue; sector (1,0) owned by red; (2,0) owned by green
        st.set("sectors/0_0", m("team","blue","by","bob","at",t0-100000));
        st.set("sectors/1_0", m("team","red","by","rex","at",t0-100000));
        st.set("sectors/2_0", m("team","green","by","gus","at",t0-100000));
        CaptureManager.PInfo rex = pl("u-red","Rex",100,100,true);
        g.setOnline(Arrays.asList(rex), new HashMap<>());

        // /sector
        List<String> w = g.where(rex, t0);
        ok("where shows sector", w.get(0).startsWith("Sector (0, 0)  X 0 to 275, Z 0 to 275"));
        ok("where shows owner", w.get(1).startsWith("Held by Blue"));
        ok("where shows no team", w.get(w.size()-1).contains("none"));

        // join
        ok("join unknown team fails", !g.join(rex, "Purple").ok);
        ok("join works (case-insensitive)", g.join(rex, "red").ok);
        ok("team now Red", g.teamOf("u-red").id.equals("red"));

        // capture without war
        Game.Result r = g.capture(rex, t0);
        ok("no war => refused: " + r.text, !r.ok && r.text.contains("declare war"));
        // war not yet active
        st.set("wars/blue~red", m("from","red","to","blue","by","rex","at",t0-3600_000L,"peace",m()));
        r = g.capture(rex, t0);
        ok("war waiting => refused: " + r.text, !r.ok && r.text.contains("starts in"));
        st.set("wars/blue~red", m("from","red","to","blue","by","rex","at",t0-7300_000L,"peace",m()));
        // lock
        st.set("config/lock", m("on", true));
        ok("locked => refused", !g.capture(rex, t0).ok);
        st.set("config/lock", m("on", false));
        // limit
        st.set("config/limits", m("def", 1, "teams", m()));
        r = g.capture(rex, t0);
        ok("limit => refused: " + r.text, !r.ok && r.text.contains("limit"));
        st.set("config/limits", m("def", 0, "teams", m()));
        // own sector
        CaptureManager.PInfo inOwn = pl("u-red","Rex",300,100,true);
        ok("own sector refused", !g.capture(inOwn, t0).ok);
        // unclaimed sector
        CaptureManager.PInfo inFree = pl("u-red","Rex",-5000,2000,true);
        ok("unclaimed => use claim", g.capture(inFree, t0).text.contains("unclaimed"));
        // not in overworld
        ok("nether refused", !g.capture(new CaptureManager.PInfo("u-red","Rex",100,100,true,false), t0).ok);
        // success
        r = g.capture(rex, t0);
        ok("capture starts: " + r.text, r.ok);
        Map<String,Object> sec = st.get("sectors/0_0");
        Map<String,Object> cap = Json.obj(sec.get("cap"));
        ok("sector doc keeps owner", "blue".equals(sec.get("team")));
        ok("cap fields", "red".equals(cap.get("team")) && Json.num(cap.get("end"),0) == t0 + 1_200_000 && "u-red".equals(cap.get("uuid")));
        ok("cooldown set to end+90min", Rules.cooldownUntil(st, "red") == t0 + 1_200_000 + 5_400_000);
        ok("attack news written", st.collection("news").values().stream().anyMatch(n -> "attack".equals(n.get("kind"))));
        // second capture while capturing
        CaptureManager.PInfo rex2 = pl("u-red","Rex",300,100,true);
        ok("already capturing refused", !g.capture(rex2, t0+1000).ok);
        // tick: still inside => nothing
        g.setOnline(Arrays.asList(rex), new HashMap<>());
        g.tick(t0 + 5000);
        ok("still active after tick", Rules.eff(st.get("sectors/0_0"), t0+5000).active != null);
        // leave sector => abort
        g.setOnline(Arrays.asList(pl("u-red","Rex",290,100,true)), new HashMap<>());
        g.tick(t0 + 10_000);
        sec = st.get("sectors/0_0");
        ok("left sector aborts", sec.get("cap") == null && "blue".equals(sec.get("team")));
        ok("abort cooldown 90 min from abort", Rules.cooldownUntil(st, "red") == t0 + 10_000 + 5_400_000);
        ok("abort chat message", g.drainChat().stream().anyMatch(s -> s.contains("left the sector")));
        // cooldown blocks new capture
        g.setOnline(Arrays.asList(rex), new HashMap<>());
        r = g.capture(rex, t0 + 20_000);
        ok("cooldown refuses: " + r.text, !r.ok && r.text.contains("cooldown"));
        // after cooldown ok; die => abort
        long t1 = t0 + 10_000 + 5_400_000 + 1000;
        st.delete("cooldowns/red");
        ok("capture again", g.capture(rex, t1).ok);
        g.playerDied("u-red", t1 + 3000);
        ok("death aborts", st.get("sectors/0_0").get("cap") == null);
        ok("death chat", g.drainChat().stream().anyMatch(s -> s.contains("died")));
        // dead state via tick
        st.delete("cooldowns/red");
        ok("capture 3", g.capture(rex, t1 + 10_000).ok);
        g.setOnline(Arrays.asList(pl("u-red","Rex",100,100,false)), new HashMap<>());
        g.tick(t1 + 12_000);
        ok("dead flag aborts via tick", st.get("sectors/0_0").get("cap") == null);
        // logout
        st.delete("cooldowns/red");
        g.setOnline(Arrays.asList(rex), new HashMap<>());
        ok("capture 4", g.capture(rex, t1 + 20_000).ok);
        g.playerLeft("u-red", t1 + 21_000);
        ok("logout aborts", st.get("sectors/0_0").get("cap") == null);
        // offline during tick, after grace
        st.delete("cooldowns/red");
        ok("capture 5", g.capture(rex, t1 + 30_000).ok);
        g.setOnline(Collections.<CaptureManager.PInfo>emptyList(), new HashMap<>());
        g.tick(t1 + 31_000);
        ok("offline in tick aborts (no grace for fresh captures)", st.get("sectors/0_0").get("cap") == null);
        // completion
        st.delete("cooldowns/red");
        g.setOnline(Arrays.asList(rex), new HashMap<>());
        long t2 = t1 + 100_000;
        ok("capture 6", g.capture(rex, t2).ok);
        g.drainChat();
        g.tick(t2 + 1_199_000);
        ok("not done yet", Rules.eff(st.get("sectors/0_0"), t2 + 1_199_000).active != null);
        g.tick(t2 + 1_200_001);
        Rules.Eff e = Rules.eff(st.get("sectors/0_0"), t2 + 1_200_001);
        ok("done: red owns", e.active == null && "red".equals(e.team));
        ok("done chat", g.drainChat().stream().anyMatch(s -> s.contains("captured (0, 0)")));
        ok("no track left", !g.captures.isCapturing("u-red"));
        // capture altered by admin (cancelled on map): track dropped silently
        st.set("sectors/2_0", m("team","green","by","gus","at",t0));
        st.set("wars/green~red", m("from","red","to","green","by","","at",t0-7300_000L,"peace",m()));
        st.delete("cooldowns/red");
        CaptureManager.PInfo atGreen = pl("u-red","Rex",600,100,true);
        g.setOnline(Arrays.asList(atGreen), new HashMap<>());
        long t3 = t2 + 2_000_000;
        ok("capture green", g.capture(atGreen, t3).ok);
        st.set("sectors/2_0", m("team","green","by","gus","at",t0)); // admin cancel from map
        g.drainChat();
        g.setOnline(Arrays.asList(pl("u-red","Rex",5,5,true)), new HashMap<>());
        g.tick(t3 + 1000);
        ok("externally cancelled: no extra abort", g.drainChat().stream().noneMatch(s -> s.contains("aborted")));
        // claim
        CaptureManager.PInfo free = pl("u-red","Rex",-5000,2000,true);
        r = g.claim(free, t3);
        ok("claim works: " + r.text, r.ok && "red".equals(st.get("sectors/" + Rules.keyAt(-5000,2000)).get("team")));
        ok("claim cooldown", !g.claim(pl("u-red","Rex",-5500,2000,true), t3 + 1000).ok);
        ok("claim after 6 s", g.claim(pl("u-red","Rex",-5500,2000,true), t3 + 6000).ok);
        // scoreboard team fallback
        CaptureManager.PInfo bob = pl("u-bob","Bob",100,100,true);
        g.setOnline(Arrays.asList(bob), new HashMap<>(Map.of("u-bob","BLUE")));
        ok("scoreboard team links player", g.teamOf("u-bob") != null && g.teamOf("u-bob").id.equals("blue"));
        ok("leave when not joined", !g.leave(bob).ok);
        // sector math edges
        ok("edge -12288", Rules.keyAt(-12288, -6144).equals("-45_-23"));
        ok("edge 12287", Rules.keyAt(12287.9, 6143.9).equals("44_22"));
        ok("negative floor", Rules.keyAt(-1, -1).equals("-1_-1"));
        int[] rc = Rules.rect("44_22");
        ok("last sector rect", rc[1] == 12288 && rc[3] == 6144);
        ok("first sector rect", Rules.rect("-45_-23")[0] == -12288);
        // news -> chat
        g.drainChat();
        Rules.news(st, "war", "Red declared war on Blue", "red", System.currentTimeMillis());
        ok("news reaches chat", g.drainChat().contains("Red declared war on Blue"));
        // persistence
        st.saveIfDirty();
        Game g2 = new Game(dir);
        ok("reload keeps sectors", g2.store.get("sectors/0_0") != null && g2.store.collection("sectors").size() == st.collection("sectors").size());
        ok("old news not re-broadcast on start", g2.drainChat().isEmpty());
        // rebuild after restart: running game capture picked up with grace for logout (uses real time, fresh data)
        Path dir2 = Files.createTempDirectory("sm2");
        Game h = new Game(dir2);
        long now = System.currentTimeMillis();
        h.store.set("config/main", m("teams", Arrays.asList(m("id","red","name","Red","color","#f00"), m("id","green","name","Green","color","#0f0"))));
        h.store.set("sectors/2_0", m("team","green","by","gus","at",now-100000));
        h.store.set("wars/green~red", m("from","red","to","green","by","","at",now-7300_000L,"peace",m()));
        CaptureManager.PInfo atGreen2 = pl("u-red","Rex",600,100,true);
        h.store.set("players/u-red", m("name","Rex","team","red"));
        h.setOnline(Arrays.asList(atGreen2), new HashMap<>());
        Game.Result rr = h.capture(atGreen2, now);
        ok("cap for restart test: " + rr.text, rr.ok);
        h.store.saveIfDirty();
        Game g3 = new Game(dir2);
        ok("restart rebuilds track", g3.captures.isCapturing("u-red"));
        g3.setOnline(Collections.<CaptureManager.PInfo>emptyList(), new HashMap<>());
        g3.tick(System.currentTimeMillis() + 1000);
        ok("grace: not aborted when offline right after restart", Rules.eff(g3.store.get("sectors/2_0"), System.currentTimeMillis()).active != null);
        g3.tick(System.currentTimeMillis() + 120_000);
        ok("after grace offline aborts", Rules.eff(g3.store.get("sectors/2_0"), System.currentTimeMillis() + 120_000).active == null);
        // ---- added checks: abort rights, capitals on the server, news pruning, gzip, prefix scan ----
        {
            Path d4 = Files.createTempDirectory("sm4");
            Game k = new Game(d4);
            Store s4 = k.store;
            long n = System.currentTimeMillis();
            s4.set("config/main", m("teams", Arrays.asList(m("id","red","name","Red","color","#f00"), m("id","blue","name","Blue","color","#00f"))));
            s4.set("sectors/0_0", m("team","blue","by","bob","at",n-100000));
            s4.set("wars/blue~red", m("from","red","to","blue","by","","at",n-7300_000L,"peace",m()));
            s4.set("players/u-red", m("name","Rex","team","red"));
            s4.set("players/u-bob", m("name","Bob","team","blue"));
            CaptureManager.PInfo rx = pl("u-red","Rex",100,100,true), bb = pl("u-bob","Bob",120,120,true);
            k.setOnline(Arrays.asList(rx, bb), new HashMap<>());
            ok("cap for abort test", k.capture(rx, n).ok);
            Game.Result ab = k.abort(bb, n + 1000);
            ok("defender can't /sector abort: " + ab.text, !ab.ok && Rules.eff(s4.get("sectors/0_0"), n + 1000).active != null);
            ok("attacker can /sector abort", k.abort(rx, n + 2000).ok && Rules.eff(s4.get("sectors/0_0"), n + 2000).active == null);
            // capital: remove mode
            s4.set("sectors/1_0", m("team","red","by","rex","at",1000L));
            s4.set("capitals/red", m("k","1_0","at",1000L,"rel",m("at",n - Rules.DAY_MS - 1,"by","rex","mode","remove")));
            Rules.capitalTick(s4, n);
            ok("capital removed after 24 h", s4.get("capitals/red") == null && s4.get("sectors/1_0") != null);
            ok("capital removed news", s4.get("news/capdred" + (n - Rules.DAY_MS - 1)) != null);
            // capital: not due yet
            s4.set("capitals/red", m("k","1_0","at",1000L,"rel",m("at",n - 1000,"by","rex")));
            Rules.capitalTick(s4, n);
            ok("capital release waits 24 h", s4.get("capitals/red") != null && Json.obj(s4.get("capitals/red").get("rel")) != null);
            // capital: release
            long ra = n - Rules.DAY_MS - 5;
            s4.set("capitals/red", m("k","1_0","at",1000L,"rel",m("at",ra,"by","rex")));
            Rules.capitalTick(s4, n);
            ok("capital released: sector unclaimed", s4.get("sectors/1_0") == null);
            ok("capital released: wait set", Json.num(s4.get("capitals/red").get("wait"), 0) == ra + Rules.DAY_MS && "".equals(s4.get("capitals/red").get("k")));
            // capital: captured by another team => dropped
            s4.set("sectors/3_0", m("team","blue","by","bob","at",5L));
            s4.set("capitals/red", m("k","3_0","at",1000L,"rel",m("at",n,"by","rex")));
            Rules.capitalTick(s4, n);
            ok("capital lost to enemy is dropped", s4.get("capitals/red") == null);
            // capital: random pick matches the page's hash
            long wt = 1_800_000_000_000L;
            s4.set("sectors/5_5", m("team","red","by","","at",11L));
            s4.set("sectors/6_5", m("team","red","by","","at",12L));
            s4.set("sectors/7_5", m("team","red","by","","at",13L));
            s4.set("capitals/red", m("k","","at",0L,"wait",wt));
            Rules.capitalTick(s4, wt + Rules.DAY_MS + 1);
            List<String> cand = new ArrayList<>(Arrays.asList("5_5","6_5","7_5"));
            String want = cand.get((int) (HASH_RED % 3));
            ok("random capital = page's choice (" + want + ")", want.equals(s4.get("capitals/red").get("k")));
            // news pruning
            for (int i = 0; i < 450; i++) s4.set("news/x" + i, m("t", (long) i, "kind","war","text","n" + i,"tm",""));
            int before = s4.collection("news").size();
            s4.pruneNews(400, 300);
            Map<String, Map<String, Object>> left = s4.collection("news");
            ok("news pruned to 300 (from " + before + ")", left.size() == 300 && !left.containsKey("x0") && left.containsKey("x449"));
            // prefix scan doesn't mix collections
            s4.set("sectorsX/a", m("q", 1L));
            ok("collection prefix exact", !s4.collection("sectors").containsKey("a") && s4.collection("sectorsX").size() == 1);
            // gzip
            byte[] gzb = s4.dumpGzip();
            String back = new String(new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(gzb)).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            ok("gzip state matches json", back.equals(s4.dumpJson()) && gzb.length < back.length());
        }
        // json round trip
        Object o = Json.parse("{\"a\":[1,2.5,\"x\\n\\u0041\",true,null],\"b\":{\"c\":1800000000000}}");
        ok("json roundtrip", Json.write(o).equals("{\"a\":[1,2.5,\"x\\nA\",true,null],\"b\":{\"c\":1800000000000}}"));
        System.out.println(checks + " checks, " + fails + " failures");
        System.exit(fails == 0 ? 0 : 1);
    }
}
