package com.mbn.USPBWP;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;
import java.util.ArrayList;
import java.util.List;

import org.bukkit.util.EulerAngle;

public class ResourceGens {
    public static int[][] DIAMONDS = new int[0][];
    public static int[][] EMERALDS = new int[0][];

    private static final int[] D_SECS = {30, 23, 12};           // seconds between drops, tier I / II / III
    private static final int[] E_SECS = {60, 45, 30};
    private static final int D_CAP = 4, E_CAP = 2;
    private static final String[] ROMAN = {"I", "II", "III"};
    // upgrade timeline (seconds since the match started)
    private static final int[] UP_AT = {360, 720, 1080, 1440, 1800, 2400};
    private static final int[] UP_KIND = {0, 1, 0, 1, 2, 3};      // 0 diamond, 1 emerald, 2 bed destruction, 3 game over
    private static final int[] UP_TIER = {2, 2, 3, 3, 0, 0};

    private static BukkitRunnable task;
    private static int elapsed = 0, dTier = 1, eTier = 1, dLeft = 30, eLeft = 60;
    private static final List<ArmorStand> dStands = new ArrayList<ArmorStand>();
    private static final List<ArmorStand> eStands = new ArrayList<ArmorStand>();

    // ---- spinning generator models (edit these) ----
    private static final double MODEL_Y = 2.15;     // HEIGHT: stand's y offset from the generator block's y. +0.1 = block floats 0.1 higher
    private static final double BOB = 0.22;           // how far it rises while spinning clockwise (blocks)
    private static final double SPIN_AMP = Math.PI;   // how far it turns each way (PI = half a turn)
    private static final double SPIN_SECS = 8.0;      // seconds for a full clockwise + anticlockwise loop
    private static final double CLOCKWISE = 1.0;      // set to -1.0 if it spins the wrong way round
    private static BukkitRunnable spin;
    private static final List<ArmorStand> models = new ArrayList<ArmorStand>();
    private static final List<Location> bases = new ArrayList<Location>();

    public static int[][] diamonds() { return DIAMONDS; }
    public static int[][] emeralds() { return EMERALDS; }

    /** Seconds until the next diamond / emerald drop. */
    public static int secsToDrop(boolean diamond) { return diamond ? dLeft : eLeft; }

    /** Scoreboard line, e.g. "Diamond II in 5:12", or null once the game is over. */
    public static String nextUpgrade() {
        for (int i = 0; i < UP_AT.length; i++) {
            if (elapsed >= UP_AT[i]) continue;
            int left = UP_AT[i] - elapsed;
            String name = UP_KIND[i] == 0 ? "Diamond " + ROMAN[UP_TIER[i] - 1] : UP_KIND[i] == 1 ? "Emerald " + ROMAN[UP_TIER[i] - 1]
                    : UP_KIND[i] == 2 ? "Bed Destruction" : "Game Over";
            return "§f" + name + " in §a" + (left / 60) + ":" + (left % 60 < 10 ? "0" : "") + (left % 60);
        }
        return null;
    }

    /** How many of that item are lying at a generator right now. */
    public static int itemsAt(World w, int[] g, Material m) {
        int n = 0;
        Location l = new Location(w, g[0] + 0.5, g[1] + 1.2, g[2] + 0.5);
        for (Item i : w.getEntitiesByClass(Item.class))
            if (i.getItemStack().getType() == m && i.getLocation().distanceSquared(l) <= 9.0) n += i.getItemStack().getAmount();
        return n;
    }

    public static void start(main plugin, final World w) {
        stop();
        elapsed = 0; dTier = 1; eTier = 1; dLeft = D_SECS[0]; eLeft = E_SECS[0];
        Holo.removeAll(w, "gen", "Diamond", "Emerald", "Spawns in");
        for (int[] g : DIAMONDS) dStands.add(label(plugin, w, g, "§b§lDiamond"));
        for (int[] g : EMERALDS) eStands.add(label(plugin, w, g, "§a§lEmerald"));
        updateText();
        for (ArmorStand old : w.getEntitiesByClass(ArmorStand.class)) if (old.hasMetadata("gen_model")) old.remove();
        for (int[] g : DIAMONDS) addModel(plugin, w, g, Material.DIAMOND_BLOCK);
        for (int[] g : EMERALDS) addModel(plugin, w, g, Material.EMERALD_BLOCK);
        spin = new BukkitRunnable() {
            int t = 0;
            @Override public void run() {
                double s = Math.sin(2 * Math.PI * (++t) / (SPIN_SECS * 20.0));
                EulerAngle pose = new EulerAngle(0, CLOCKWISE * SPIN_AMP * s, 0);
                double up = BOB * (s + 1) / 2;                       // up while turning clockwise, down while anticlockwise
                for (int i = 0; i < models.size(); i++) {
                    ArmorStand a = models.get(i);
                    if (!a.isValid()) continue;
                    a.setHeadPose(pose);
                    a.teleport(bases.get(i).clone().add(0, up, 0));
                }
            }
        };
        spin.runTaskTimer(plugin, 1L, 1L);
        task = new BukkitRunnable() {
            @Override public void run() {
                elapsed++;
                for (int i = 0; i < UP_AT.length; i++) {
                    if (elapsed != UP_AT[i]) continue;
                    if (UP_KIND[i] == 0) {
                        dTier = UP_TIER[i]; dLeft = Math.min(dLeft, D_SECS[dTier - 1]);
                        Bukkit.broadcastMessage("§b§lDiamond §eGenerators have been upgraded to Tier §c§l" + ROMAN[dTier - 1] + "§e!");
                    } else if (UP_KIND[i] == 1) {
                        eTier = UP_TIER[i]; eLeft = Math.min(eLeft, E_SECS[eTier - 1]);
                        Bukkit.broadcastMessage("§a§lEmerald §eGenerators have been upgraded to Tier §c§l" + ROMAN[eTier - 1] + "§e!");
                    } else if (UP_KIND[i] == 2) {
                        destroyBeds(w);
                    } else {
                        Game.drawEnd();
                        return;
                    }
                }
                if (--dLeft <= 0) { for (int[] g : DIAMONDS) drop(w, g, Material.DIAMOND, D_CAP); dLeft = D_SECS[dTier - 1]; }
                if (--eLeft <= 0) { for (int[] g : EMERALDS) drop(w, g, Material.EMERALD, E_CAP); eLeft = E_SECS[eTier - 1]; }
                updateText();
            }
        };
        task.runTaskTimer(plugin, 20L, 20L);
    }

    private static void destroyBeds(World w) {
        java.util.Set<String> lost = new java.util.HashSet<String>();
        for (BotTeam t : BotTeam.values()) {
            Location b = BlueNavigator.beds.get(t.key);
            if (b == null || !BlueNavigator.isBedAlive(w, t.key)) continue;
            lost.add(t.key);
            BotManager.removeBed(w.getBlockAt(b), t.key, "§7Bed Destruction");
        }
        Bukkit.broadcastMessage("§c§lAll remaining beds have been destroyed!");
        for (org.bukkit.entity.Player p : Bukkit.getOnlinePlayers()) {
            BotTeam pt = Game.teamOf(p);
            if (pt != null && lost.contains(pt.key)) continue;      // they already got the "BED DESTROYED!" title
            Game.title(p, "§c§lBED DESTRUCTION!", "§fAll beds have been destroyed!", 5, 60, 10);
        }
    }

    private static void addModel(main plugin, World w, int[] g, Material block) {
        Location l = new Location(w, g[0] + 0.5, g[1] + MODEL_Y, g[2] + 0.5);
        ArmorStand a = w.spawn(l, ArmorStand.class);
        a.setVisible(false);
        a.setGravity(false);
        a.setBasePlate(false);
        a.setMarker(true);
        a.setHelmet(new ItemStack(block));
        a.setMetadata("gen_model", new org.bukkit.metadata.FixedMetadataValue(plugin, true));
        models.add(a);
        bases.add(l);
    }

    /** Spawns the name (index 0 of the pair) and returns the countdown stand. */
    private static ArmorStand label(main plugin, World w, int[] g, String name) {
        Holo.spawn(plugin, new Location(w, g[0] + 0.5, g[1] + 4.5, g[2] + 0.5), name, "gen");
        return Holo.spawn(plugin, new Location(w, g[0] + 0.5, g[1] + 4.1, g[2] + 0.5), "", "gen");
    }

    private static String text(int s) {
        return "§eSpawns in §c" + s + " §esecond" + (s == 1 ? "" : "s");
    }

    private static void updateText() {
        String d = text(dLeft), e = text(eLeft);
        for (ArmorStand a : dStands) if (a.isValid()) a.setCustomName(d);
        for (ArmorStand a : eStands) if (a.isValid()) a.setCustomName(e);
    }

    public static void stop() {
        if (spin != null) { spin.cancel(); spin = null; }
        for (ArmorStand a : models) a.remove();
        models.clear(); bases.clear();
        if (task != null) { task.cancel(); task = null; }
        for (ArmorStand a : dStands) a.remove();
        for (ArmorStand a : eStands) a.remove();
        dStands.clear(); eStands.clear();
        if (!org.bukkit.Bukkit.getWorlds().isEmpty())
            Holo.removeAll(org.bukkit.Bukkit.getWorlds().get(0), "gen", "Diamond", "Emerald", "Spawns in");
    }

    private static void drop(World w, int[] g, Material m, int cap) {
        Location l = new Location(w, g[0] + 0.5, g[1] + 1.2, g[2] + 0.5);
        int n = 0;
        for (Item i : w.getEntitiesByClass(Item.class))
            if (i.getItemStack().getType() == m && i.getLocation().distanceSquared(l) <= 4.0) n += i.getItemStack().getAmount();
        if (n >= cap) return;
        Item it = w.dropItem(l, new ItemStack(m));
        it.setVelocity(new Vector(0, 0, 0));
    }
}