package com.mbn.USPBWP;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scoreboard.*;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

public class BotManager {
    public static final String META = "bot_team";
    private static final Map<String, TeamBot> bots = new LinkedHashMap<>();
    private static int regenTicks = 0;
    private static main plugin;

    private static long perfNs = 0, perfMaxNs = 0, perfN = 0, perfMainNs = 0, perfMainMaxNs = 0, perfMainN = 0;
    private static long perfSince = System.currentTimeMillis();

    public static void perfMain(long ns) { perfMainNs += ns; perfMainN++; if (ns > perfMainMaxNs) perfMainMaxNs = ns; }
    public static void perfReset() { perfNs = perfMaxNs = perfN = perfMainNs = perfMainMaxNs = perfMainN = 0; perfSince = System.currentTimeMillis(); }

    public static String perfReport() {
        double secs = Math.max(1.0, (System.currentTimeMillis() - perfSince) / 1000.0);
        double perTick = (perfNs + perfMainNs) / 1.0e6 / (secs * 20.0);
        return ChatColor.YELLOW + "Bot logic: " + String.format("%.2f", perTick) + " ms per server tick (limit 50)"
                + ChatColor.GRAY + "\nmanager avg " + String.format("%.3f", perfN == 0 ? 0 : perfNs / 1.0e6 / perfN) + " ms, max " + String.format("%.2f", perfMaxNs / 1.0e6)
                + "\nper-bot loop avg " + String.format("%.3f", perfMainN == 0 ? 0 : perfMainNs / 1.0e6 / perfMainN) + " ms, max " + String.format("%.2f", perfMainMaxNs / 1.0e6)
                + "\n(" + String.format("%.0f", secs) + " s sampled; /botperf reset to restart)";
    }

    public static void init(main p) {
        plugin = p;
        for (BotTeam t : BotTeam.values()) {
            bots.put(t.key, new TeamBot(p, t, 1));
            bots.put(t.key + "2", new TeamBot(p, t, 2));
        }
        // ONE task for all 8 bots
        new BukkitRunnable() {
            @Override public void run() {
                long t0 = System.nanoTime();
                BlueNavigator.newTick();
                Location refBed = BlueNavigator.beds.isEmpty() ? null : BlueNavigator.beds.values().iterator().next();
                if (refBed != null) BridgeScan.tick(refBed.getWorld());
                regenTicks += 2;
                boolean regen = regenTicks >= 100;   // every 5 seconds
                if (regen) regenTicks = 0;
                for (TeamBot tb : bots.values()) {
                    tb.watchdog();
                    tb.tick();
                    tb.idleCheck();
                    tb.toys();
                    if (regen) {
                        Zombie z = tb.bot();
                        if (z != null && !z.isDead() && z.getHealth() < z.getMaxHealth())
                            z.setHealth(Math.min(z.getMaxHealth(), z.getHealth() + 1.0));
                    }
                }
                long d = System.nanoTime() - t0;
                perfNs += d; perfN++;
                if (d > perfMaxNs) perfMaxNs = d;
            }
        }.runTaskTimer(p, 0L, 2L);
    }

    public static Collection<TeamBot> all() { return bots.values(); }
    public static TeamBot get(String key) { return key == null ? null : bots.get(key.toLowerCase()); }

    public static TeamBot of(Entity e) {
        if (e == null) return null;
        for (MetadataValue v : e.getMetadata(META))
            if (v.getOwningPlugin() == plugin) return get(v.asString());
        return null;
    }

    public static String teamKey(Entity e) {
        TeamBot tb = of(e);
        return tb == null ? null : tb.key;
    }

    /** /setupgame: rebuild graph, wipe bots + old stands (including old bed stands). */
    public static void setup(World w) {
        for (TeamBot tb : bots.values()) tb.clear();
        BlueNavigator.initGraph(w);
        for (ArmorStand a : w.getEntitiesByClass(ArmorStand.class)) {
            String n = a.getCustomName();
            if (a.hasMetadata("team_stand") || (n != null && (n.contains("Stand") || n.contains("'s Bed")))) a.remove();
        }
    }

    // ---------------- beds ----------------
    @SuppressWarnings("deprecation")
    public static void removeBed(Block bed, String team, String breaker) {
        for (BlockFace f : new BlockFace[]{BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
            Block o = bed.getRelative(f);
            if (o.getType() == Material.BED_BLOCK) o.setTypeIdAndData(0, (byte) 0, false);
        }
        bed.setTypeIdAndData(0, (byte) 0, false);
        for (Player p : bed.getWorld().getPlayers()) {
            BotTeam pt = Game.teamOf(p);
            if (pt != null && pt.key.equals(team)) {
                // the bed's owner: wither death sound + title
                p.playSound(p.getLocation(), Sound.WITHER_DEATH, 1.0f, 1.0f);
                Game.title(p, ChatColor.RED + "" + ChatColor.BOLD + "BED DESTROYED!",
                        ChatColor.WHITE + "You will no longer respawn!", 5, 50, 10);
            } else {
                p.playSound(p.getLocation(), Sound.ENDERDRAGON_GROWL, 1.0f, 1.0f);
            }
        }

        BotTeam bt = BotTeam.of(team);
        String name = bt != null ? bt.display : team;
        ChatColor c = bt != null ? bt.chat : ChatColor.WHITE;
        Bukkit.broadcastMessage(ChatColor.WHITE + "" + ChatColor.BOLD + "BED DESTRUCTION" + ChatColor.RESET
                + ChatColor.GRAY + " > " + c + name + " Bed" + ChatColor.WHITE + " was destroyed by " + breaker);
    }

    public static void playerBrokeBed(Block block, Player p) {
        String team = "unknown";
        for (Map.Entry<String, Location> en : BlueNavigator.beds.entrySet()) {
            Location l = en.getValue();
            if (l.getWorld() == block.getWorld() && l.distanceSquared(block.getLocation()) <= 4.0) { team = en.getKey(); break; }
        }
        BotTeam pt = Game.teamOf(p);
        if (pt != null && pt.key.equals(team)) { p.sendMessage(ChatColor.RED + "You can't break your own bed!"); return; }
        Game.recordBed(p);
        removeBed(block, team, ChatColor.WHITE + p.getName());
    }

    // ---------------- health under names + coloured name tags ----------------
    public static void initDisplay() {
        Scoreboard sb = Bukkit.getScoreboardManager().getMainScoreboard();
        Objective old = sb.getObjective("bw_hp");
        if (old != null) old.unregister();
        final Objective obj = sb.registerNewObjective("bw_hp", "health");
        initSidebar(sb);
        obj.setDisplaySlot(DisplaySlot.BELOW_NAME);
        obj.setDisplayName(ChatColor.RED + "\u2764");

        Team stale = sb.getTeam("bw_botHp");
        if (stale != null) stale.unregister();
        for (BotTeam t : BotTeam.values()) {
            Team st = sb.getTeam("bw_" + t.key);
            if (st != null) st.unregister();
            st = sb.registerNewTeam("bw_" + t.key);
            st.setPrefix(t.chat.toString());
            for (TeamBot tb : bots.values()) if (tb.team == t) st.addEntry(tb.botName());
        }

        new BukkitRunnable() {
            @Override public void run() {
                Scoreboard s = Bukkit.getScoreboardManager().getMainScoreboard();
                for (TeamBot tb : bots.values()) {
                    Zombie z = tb.bot();
                    String n = tb.botName();
                    if (z == null) s.resetScores(n);
                    else obj.getScore(n).setScore((int) Math.ceil(z.getHealth()));
                }PlayerBoards.update();
            }
        }.runTaskTimer(plugin, 10L, 10L);
    }

    private static Objective side;
    private static final int LINES = 12;

    private static String entry(int i) { return ChatColor.values()[i].toString() + ChatColor.RESET; }

    private static void setLine(Scoreboard sb, int i, String text) {
        Team t = sb.getTeam("bw_l" + i);
        if (t == null) { t = sb.registerNewTeam("bw_l" + i); t.addEntry(entry(i)); }
        String pre = text, suf = "";
        if (text.length() > 16) {
            int cut = text.charAt(15) == '\u00A7' ? 15 : 16;
            pre = text.substring(0, cut);
            suf = ChatColor.getLastColors(pre) + text.substring(cut);
            if (suf.length() > 16) suf = suf.substring(0, 16);
        }
        t.setPrefix(pre);
        t.setSuffix(suf);
        side.getScore(entry(i)).setScore(LINES - i);
    }

    private static void initSidebar(Scoreboard sb) {
        Objective o = sb.getObjective("bw_side");
        if (o != null) o.unregister();
        for (int i = 0; i < LINES; i++) { Team t = sb.getTeam("bw_l" + i); if (t != null) t.unregister(); }
        side = sb.registerNewObjective("bw_side", "dummy");
        side.setDisplaySlot(DisplaySlot.SIDEBAR);
        side.setDisplayName(ChatColor.YELLOW + "" + ChatColor.BOLD + "BED WARS");
    }

    private static void updateSidebar() {
        if (side == null || BlueNavigator.beds.isEmpty()) return;
        Scoreboard sb = Bukkit.getScoreboardManager().getMainScoreboard();
        int i = 0;
        setLine(sb, i++, ChatColor.GRAY + plugin.versionText());
        setLine(sb, i++, "");
        for (String k : Game.ORDER) {
            BotTeam t = BotTeam.of(k);
            Location bl = BlueNavigator.beds.get(t.key);
            int n = Game.aliveCount(t);
            String st = (bl != null && BlueNavigator.isBedAlive(bl.getWorld(), t.key)) ? ChatColor.GREEN + "\u2714"
                    : n > 0 ? ChatColor.GREEN + "" + n : ChatColor.RED + "\u2716";
            setLine(sb, i++, t.chat + t.display.substring(0, 1) + " " + ChatColor.WHITE + t.display + ": " + st);
        }
        setLine(sb, i++, "");
        setLine(sb, i++, ChatColor.YELLOW + "noblecratemc.com");
    }
}