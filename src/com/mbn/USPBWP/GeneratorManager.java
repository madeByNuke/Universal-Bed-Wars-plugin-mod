package com.mbn.USPBWP;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.Collection;

public class GeneratorManager {
    private static BukkitRunnable task;
    private static main pl;
    private static final int IRON_CAP = 48, GOLD_CAP = 10;
    private static final double R2 = 6.25; // 2.5 block radius around generator

    public static void start(main plugin, final World w) {
        pl = plugin;
        stop();
        task = new BukkitRunnable() {
            int n = 0;
            @Override public void run() {
                n++;                                   // one step per second
                Collection<Item> items = w.getEntitiesByClass(Item.class);
                for (String k : TeamLoc.keys()) {
                    Location l = TeamLoc.gen(k, w);
                    int iron = 0, g = 0, em = 0;
                    for (Item it : items) {
                        if (it.getLocation().distanceSquared(l) > R2) continue;
                        ItemStack s = it.getItemStack();
                        if (s.getType() == Material.IRON_INGOT) iron += s.getAmount();
                        else if (s.getType() == Material.GOLD_INGOT) g += s.getAmount();
                        else if (s.getType() == Material.EMERALD) em += s.getAmount();
                    }
                    int forge = TeamUpgrades.get(k).forge;

                    int ironRate = forge >= 4 ? 4 : forge >= 1 ? 2 : 1;      // per second
                    for (int i = 0; i < ironRate && iron + i < IRON_CAP; i++) drop(l, Material.IRON_INGOT);

                    int goldEvery = forge >= 4 ? 1 : forge >= 2 ? 2 : 4;     // seconds
                    if (n % goldEvery == 0 && g < GOLD_CAP) drop(l, Material.GOLD_INGOT);

                    if (forge >= 3 && n % (forge >= 4 ? 30 : 60) == 0 && em < 4) drop(l, Material.EMERALD);
                }
            }
        };
        task.runTaskTimer(plugin, 20L, 20L);
    }

    public static void stop() {
        if (task != null) { task.cancel(); task = null; }
    }

    private static void drop(Location l, Material m) {
        net.minecraft.server.v1_8_R3.World nw = ((org.bukkit.craftbukkit.v1_8_R3.CraftWorld) l.getWorld()).getHandle();
        net.minecraft.server.v1_8_R3.EntityItem e = new net.minecraft.server.v1_8_R3.EntityItem(nw,
                l.getX(), l.getY() + 1.0, l.getZ(),   // 2 blocks above the iron block, falls straight down
                org.bukkit.craftbukkit.v1_8_R3.inventory.CraftItemStack.asNMSCopy(new ItemStack(m)));
        e.motX = 0; e.motY = 0; e.motZ = 0;           // set before spawning, so no scatter
        e.pickupDelay = 10;
        nw.addEntity(e);
        e.getBukkitEntity().setMetadata("gen_item", new org.bukkit.metadata.FixedMetadataValue(pl, true));
    }

    /** Bot is within 3 blocks of a generator -> wipe its stored iron/gold. */
    public static void clearNear(Location from) {
        World w = from.getWorld();
        for (String k : TeamLoc.keys()) {
            Location g = TeamLoc.gen(k, w);
            if (g.distanceSquared(from) > 9.0) continue;
            for (Item it : w.getEntitiesByClass(Item.class)) {
                Material m = it.getItemStack().getType();
                if ((m == Material.IRON_INGOT || m == Material.GOLD_INGOT)
                        && it.getLocation().distanceSquared(g) <= R2) it.remove();
            }
        }
    }

    public static void clearItems(World w) {
        for (org.bukkit.entity.Entity e : w.getEntities()) {
            if (e instanceof Item) e.remove();
        }
    }
}