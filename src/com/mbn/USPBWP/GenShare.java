package com.mbn.USPBWP;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerPickupItemEvent;
import org.bukkit.inventory.ItemStack;

public class GenShare implements Listener {
    private static final double R = 2.5;      // how close a teammate must stand to the generator

    @EventHandler(ignoreCancelled = true)
    public void onPickup(PlayerPickupItemEvent e) {
        int got = e.getItem().getItemStack().getAmount() - e.getRemaining();
        share(e.getPlayer(), e.getItem(), e.getItem().getItemStack().getType(), got);
    }

    private static boolean near(Location a, Location g) {
        if (a.getWorld() != g.getWorld()) return false;
        double dx = a.getX() - g.getX(), dz = a.getZ() - g.getZ();
        return dx * dx + dz * dz <= R * R && Math.abs(a.getY() - g.getY()) <= 2.5;
    }

    /** Called when `picker` physically picks up `amount` of a generator item. */
    public static void share(Entity picker, Item item, Material m, int amount) {
        if (amount <= 0 || !item.hasMetadata("gen_item")) return;
        if (m != Material.IRON_INGOT && m != Material.GOLD_INGOT && m != Material.EMERALD) return;
        World w = item.getWorld();
        Location gl = null;
        String gk = null;
        for (String k : TeamLoc.keys()) {
            Location g = TeamLoc.gen(k, w);
            if (g.distanceSquared(item.getLocation()) <= 6.25) { gl = g; gk = k; break; }
        }
        if (gl == null) return;
        if (m == Material.EMERALD && TeamUpgrades.get(gk).forge >= 3) return;   // emerald forge: no sharing

        BotTeam pt;
        if (picker instanceof Player) pt = Game.teamOf((Player) picker);
        else { TeamBot pb = BotManager.of(picker); pt = pb == null ? null : pb.team; }
        if (pt == null) return;

        for (Player q : w.getPlayers()) {
            if (q == picker || q.isDead() || q.getGameMode() != GameMode.SURVIVAL) continue;
            if (Game.teamOf(q) != pt || !near(q.getLocation(), gl)) continue;
            q.getInventory().addItem(new ItemStack(m, amount));
            q.playSound(q.getLocation(), Sound.ITEM_PICKUP, 0.3f, 1.5f);
        }
        for (TeamBot tb : BotManager.all()) {
            Zombie z = tb.bot();
            if (z == null || z.isDead() || z == picker || tb.team != pt || !near(z.getLocation(), gl)) continue;
            tb.receive(m, amount);
        }
    }
}