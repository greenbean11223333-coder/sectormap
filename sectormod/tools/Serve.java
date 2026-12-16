import net.sectormap.*;
import java.nio.file.*;
import java.util.*;

/** Test server: the real Game + WebServer with a fake player, no Minecraft. */
public class Serve {
    public static void main(String[] a) throws Exception {
        Path dir = Paths.get(a[0]);
        Game g = new Game(dir);
        g.config.port = Integer.parseInt(a[2]);
        g.config.adminToken = "tok123";
        WebServer w = new WebServer(g, Paths.get(a[1]));
        w.start();
        System.out.println("up " + w.port());
        // fake players, moved by files in dir: players.txt lines "uuid name x z alive"
        while (true) {
            try {
                Path pf = dir.resolve("players.txt");
                List<CaptureManager.PInfo> l = new ArrayList<>();
                if (Files.exists(pf)) for (String line : Files.readAllLines(pf)) {
                    String[] p = line.trim().split("\\s+");
                    if (p.length >= 5) l.add(new CaptureManager.PInfo(p[0], p[1], Double.parseDouble(p[2]), Double.parseDouble(p[3]), p[4].equals("1"), true));
                }
                g.setOnline(l, new HashMap<>());
                Path cf = dir.resolve("cmd.txt");
                if (Files.exists(cf)) {
                    List<String> lines = Files.readAllLines(cf);
                    Files.delete(cf);
                    for (String line : lines) {
                        String[] c = line.trim().split("\\s+", 3);
                        CaptureManager.PInfo me = g.findOnline(c[1]);
                        Game.Result r = null;
                        if (me != null) {
                            if (c[0].equals("join")) r = g.join(me, c[2]);
                            else if (c[0].equals("capture")) r = g.capture(me, System.currentTimeMillis());
                            else if (c[0].equals("claim")) r = g.claim(me, System.currentTimeMillis());
                            else if (c[0].equals("abort")) r = g.abort(me, System.currentTimeMillis());
                            else if (c[0].equals("where")) { for (String x : g.where(me, System.currentTimeMillis())) System.out.println("WHERE " + x); }
                            else if (c[0].equals("die")) g.playerDied(c[1], System.currentTimeMillis());
                        }
                        if (r != null) System.out.println("CMD " + line + " -> " + r.ok + " " + r.text);
                    }
                }
                for (String m : g.drainChat()) System.out.println("CHAT " + m);
                g.tick(System.currentTimeMillis()); g.store.saveIfDirty();
            } catch (Exception e) { e.printStackTrace(); }
            Thread.sleep(250);
        }
    }
}
