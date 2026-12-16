package net.sectormap.mod;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.sectormap.CaptureManager;
import net.sectormap.Game;
import net.sectormap.Rules;
import net.sectormap.WebServer;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * NeoForge glue. All rules live in net.sectormap.Game (plain Java); this class only
 * reads the world (players, positions, deaths), runs the commands and draws the overlay.
 */
@Mod("sectormap")
public final class SectorMod {
    private Game game;
    private WebServer web;
    private int tick;
    private final Map<String, ServerBossEvent> bars = new HashMap<>();
    private final Set<UUID> borderOn = new HashSet<>();
    private List<Game.Active> active = Collections.emptyList();   // refreshed once a second

    public SectorMod(IEventBus modBus) {
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onStarting);
        NeoForge.EVENT_BUS.addListener(this::onStopping);
        NeoForge.EVENT_BUS.addListener(this::onTick);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, this::onDeath);   // last, so a death another mod cancels does not abort
        NeoForge.EVENT_BUS.addListener(this::onLogout);
        NeoForge.EVENT_BUS.addListener(this::onLogin);
    }

    // ---------- lifecycle ----------

    private void onStarting(ServerStartingEvent e) {
        try {
            Path dir = FMLPaths.GAMEDIR.get().resolve("sectormap");
            Path webDir = dir.resolve("web");
            Files.createDirectories(webDir);
            try (InputStream in = SectorMod.class.getResourceAsStream("/sectormap/index.html")) {
                if (in != null) Files.copy(in, webDir.resolve("index.html"), StandardCopyOption.REPLACE_EXISTING);
            }
            game = new Game(dir);
            web = new WebServer(game, webDir);
            web.start();
            System.out.println("[sectormap] Map is live on port " + game.config.port);
            System.out.println("[sectormap] Player link:  http://<server address>:" + game.config.port + "/");
            System.out.println("[sectormap] Admin link:   http://<server address>:" + game.config.port + "/?admin=" + game.config.adminToken);
            if (!Files.isDirectory(webDir.resolve("lv")))
                System.out.println("[sectormap] Map images missing: unzip sector-map-web.zip into " + webDir);
        } catch (Exception ex) {
            System.err.println("[sectormap] failed to start: " + ex);
            ex.printStackTrace();
            game = null;
        }
    }

    private void onStopping(ServerStoppingEvent e) {
        for (ServerBossEvent b : bars.values()) b.removeAllPlayers();
        bars.clear();
        if (web != null) web.stop();
        if (game != null) game.store.saveIfDirty();
        web = null;
        game = null;
    }

    // ---------- per tick ----------

    private static boolean overworld(ServerPlayer p) { return p.level().dimension() == Level.OVERWORLD; }

    private static CaptureManager.PInfo info(ServerPlayer p) {
        return new CaptureManager.PInfo(p.getUUID().toString(), p.getGameProfile().getName(), p.getX(), p.getZ(), p.isAlive(), overworld(p));
    }

    private void onTick(ServerTickEvent.Post e) {
        if (game == null) return;
        tick++;
        MinecraftServer server = e.getServer();
        if (tick % 20 == 0) {
            long now = System.currentTimeMillis();
            refresh(server);
            game.tick(now);
            for (String line : game.drainChat())
                server.getPlayerList().broadcastSystemMessage(Component.literal("[Map] " + line), false);
            active = game.activeCaptures(now);
            updateBars(server, now);
        }
        if (tick % 10 == 5) drawBorders(server);
        if (tick % 200 == 0) game.store.saveIfDirty();   // every 10 s, and on shutdown
    }

    /** One boss bar per running capture, shown to everyone standing in that sector. */
    /** Feeds every online player's position and scoreboard team to the rules. */
    private void refresh(MinecraftServer server) {
        List<CaptureManager.PInfo> list = new ArrayList<>();
        Map<String, String> sb = new HashMap<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            list.add(info(p));
            if (p.getTeam() != null) sb.put(p.getUUID().toString(), p.getTeam().getName());
        }
        game.setOnline(list, sb);
    }

    private void updateBars(MinecraftServer server, long now) {
        Set<String> live = new HashSet<>();
        if (active.isEmpty() && bars.isEmpty()) return;
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        for (Game.Active a : active) {
            live.add(a.key);
            ServerBossEvent bar = bars.computeIfAbsent(a.key, k ->
                    new ServerBossEvent(Component.literal(""), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.PROGRESS));
            long total = Math.max(1, a.end - a.start);
            bar.setProgress(Math.min(1f, Math.max(0f, (now - a.start) / (float) total)));
            bar.setName(Component.literal("Sector " + Rules.sname(a.key) + ": " + Rules.teamName(game.store, a.capTeam)
                    + " capturing from " + Rules.teamName(game.store, a.owner) + "  " + Rules.fmt(a.end - now) + " left"));
            Set<ServerPlayer> inside = new HashSet<>();
            for (ServerPlayer p : players)
                if (overworld(p) && p.isAlive() && Rules.inWorld(p.getX(), p.getZ()) && a.key.equals(Rules.keyAt(p.getX(), p.getZ()))) inside.add(p);
            for (ServerPlayer p : new ArrayList<>(bar.getPlayers())) if (!inside.contains(p)) bar.removePlayer(p);
            for (ServerPlayer p : inside) bar.addPlayer(p);
        }
        for (Iterator<Map.Entry<String, ServerBossEvent>> it = bars.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, ServerBossEvent> en = it.next();
            if (!live.contains(en.getKey())) { en.getValue().removeAllPlayers(); it.remove(); }
        }
    }

    /** Particle wall along the edges of the sector you are in: always while a capture runs there, or when /sector border is on. */
    private void drawBorders(MinecraftServer server) {
        if (active.isEmpty() && borderOn.isEmpty()) return;
        Set<String> capturing = new HashSet<>();
        for (Game.Active a : active) capturing.add(a.key);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!overworld(p) || !p.isAlive() || !Rules.inWorld(p.getX(), p.getZ())) continue;
            String key = Rules.keyAt(p.getX(), p.getZ());
            boolean cap = capturing.contains(key);
            if (!cap && !borderOn.contains(p.getUUID())) continue;
            int[] r = Rules.rect(key);
            double x0 = r[0], x1 = r[1], z0 = r[2], z1 = r[3];
            double px = p.getX(), pz = p.getZ(), py = p.getY();
            ServerLevel lvl = (ServerLevel) p.level();
            double reach = 24;
            var type = cap ? ParticleTypes.FLAME : ParticleTypes.END_ROD;
            if (px - x0 < reach) wallZ(lvl, p, type, x0, pz, py, z0, z1, reach);
            if (x1 - px < reach) wallZ(lvl, p, type, x1, pz, py, z0, z1, reach);
            if (pz - z0 < reach) wallX(lvl, p, type, z0, px, py, x0, x1, reach);
            if (z1 - pz < reach) wallX(lvl, p, type, z1, px, py, x0, x1, reach);
        }
    }

    private static void wallZ(ServerLevel lvl, ServerPlayer p, net.minecraft.core.particles.SimpleParticleType t, double x, double pz, double py, double z0, double z1, double reach) {
        for (double z = Math.max(z0, pz - reach); z <= Math.min(z1, pz + reach); z += 3)
            for (double y = py; y <= py + 4; y += 2)
                lvl.sendParticles(p, t, false, x, y, z, 1, 0, 0, 0, 0);
    }

    private static void wallX(ServerLevel lvl, ServerPlayer p, net.minecraft.core.particles.SimpleParticleType t, double z, double px, double py, double x0, double x1, double reach) {
        for (double x = Math.max(x0, px - reach); x <= Math.min(x1, px + reach); x += 3)
            for (double y = py; y <= py + 4; y += 2)
                lvl.sendParticles(p, t, false, x, y, z, 1, 0, 0, 0, 0);
    }

    // ---------- death / logout / login ----------

    private void onDeath(LivingDeathEvent e) {
        if (game == null) return;
        Entity en = e.getEntity();
        if (en instanceof ServerPlayer p) game.playerDied(p.getUUID().toString(), System.currentTimeMillis());
    }

    private void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        if (game == null || !(e.getEntity() instanceof ServerPlayer p)) return;
        borderOn.remove(p.getUUID());
        game.playerLeft(p.getUUID().toString(), System.currentTimeMillis());
    }

    private void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        if (game == null || !(e.getEntity() instanceof ServerPlayer p)) return;
        refresh(p.getServer());
        if (game.teamOf(p.getUUID().toString()) == null)
            p.sendSystemMessage(Component.literal("[Map] You are not on a team yet. Use /sector join <team>."));
    }

    // ---------- commands ----------

    private void onRegisterCommands(RegisterCommandsEvent e) {
        CommandDispatcher<CommandSourceStack> d = e.getDispatcher();
        d.register(Commands.literal("sector")
                .executes(c -> run(c, (g, p, now) -> lines(g.where(p, now))))
                .then(Commands.literal("capture").executes(c -> run(c, Game::capture)))
                .then(Commands.literal("claim").executes(c -> run(c, Game::claim)))
                .then(Commands.literal("abort").executes(c -> run(c, Game::abort)))
                .then(Commands.literal("leave").executes(c -> run(c, (g, p, now) -> g.leave(p))))
                .then(Commands.literal("join")
                        .then(Commands.argument("team", StringArgumentType.greedyString())
                                .executes(c -> {
                                    String t = StringArgumentType.getString(c, "team");
                                    return run(c, (g, p, now) -> g.join(p, t));
                                })))
                .then(Commands.literal("border").executes(c -> {
                    ServerPlayer p = c.getSource().getPlayerOrException();
                    boolean on = borderOn.add(p.getUUID());
                    if (!on) borderOn.remove(p.getUUID());
                    c.getSource().sendSuccess(() -> Component.literal("Sector border " + (on ? "on" : "off") + "."), false);
                    return 1;
                }))
                .then(Commands.literal("link").requires(s -> s.hasPermission(3)).executes(c -> {
                    if (game == null) return 0;
                    c.getSource().sendSuccess(() -> Component.literal("Admin map link: http://<server address>:" + game.config.port + "/?admin=" + game.config.adminToken), false);
                    return 1;
                })));
    }

    private interface Action { Game.Result run(Game g, CaptureManager.PInfo p, long now); }

    private static Game.Result lines(List<String> l) { return new Game.Result(true, String.join("\n", l)); }

    private int run(CommandContext<CommandSourceStack> c, Action a) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer p = c.getSource().getPlayerOrException();
        if (game == null) { c.getSource().sendFailure(Component.literal("Sector map is not running.")); return 0; }
        refresh(c.getSource().getServer());   // fresh positions, not the ones from the last 1 s refresh
        CaptureManager.PInfo pi = info(p);
        Game.Result r = a.run(game, pi, System.currentTimeMillis());
        if (r.ok) active = game.activeCaptures(System.currentTimeMillis());
        if (r.ok) c.getSource().sendSuccess(() -> Component.literal(r.text), false);
        else c.getSource().sendFailure(Component.literal(r.text));
        return r.ok ? 1 : 0;
    }
}
