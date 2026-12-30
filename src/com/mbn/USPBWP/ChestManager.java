package com.mbn.USPBWP;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.Map;

public class ChestManager implements Listener {

    // Called when a game starts
    public static void clearAll(World w) {
        for (int[] c : Arena.chests) {
            Block b = w.getBlockAt(c[0], c[1], c[2]);
            if (b.getType() == Material.CHEST || b.getType() == Material.TRAPPED_CHEST)
                ((Chest) b.getState()).getInventory().clear();
        }
        for (Player p : Bukkit.getOnlinePlayers()) p.getEnderChest().clear();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        e.getPlayer().getEnderChest().clear(); // offline players' ender chests get wiped when they return
    }

    private static boolean allowed(Material m) {
        return m == Material.IRON_INGOT || m == Material.GOLD_INGOT
                || m == Material.EMERALD || m == Material.DIAMOND;
    }

    @EventHandler
    public void onPunch(PlayerInteractEvent e) {
        if (e.getAction() != Action.LEFT_CLICK_BLOCK) return;
        Block b = e.getClickedBlock();
        if (b == null || (b.getType() != Material.CHEST && b.getType() != Material.ENDER_CHEST)) return;
        Player p = e.getPlayer();
        ItemStack hand = p.getItemInHand();
        if (hand == null || !allowed(hand.getType())) return;

        e.setCancelled(true);
        Inventory target = b.getType() == Material.ENDER_CHEST
                ? p.getEnderChest() : ((Chest) b.getState()).getInventory();

        ItemStack[] c = p.getInventory().getContents();
        int moved = 0;
        for (int i = 0; i < c.length; i++) {
            ItemStack s = c[i];
            if (s == null || !allowed(s.getType())) continue;
            int before = s.getAmount();
            Map<Integer, ItemStack> left = target.addItem(s.clone());
            int rem = left.isEmpty() ? 0 : left.values().iterator().next().getAmount();
            moved += before - rem;
            if (rem == 0) p.getInventory().setItem(i, null);
            else { ItemStack r = s.clone(); r.setAmount(rem); p.getInventory().setItem(i, r); }
        }
        p.updateInventory();
        p.sendMessage(moved > 0 ? "§aDeposited " + moved + " items." : "§cThis chest is full!");
    }
    /** The team's chest (same order as TeamLoc: red, blue, green, yellow, aqua, white, pink, gray). */
    public static Block chestOf(World w, String team) {
        Arena.T t = Arena.teams.get(team);
        return t == null || t.chest == null ? null : w.getBlockAt(t.chest[0], t.chest[1], t.chest[2]);
    }
}