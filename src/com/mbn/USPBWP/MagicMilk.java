package com.mbn.USPBWP;

import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import java.util.*;
import org.bukkit.event.player.PlayerBucketEmptyEvent;

public class MagicMilk implements Listener {
    private static final Map<UUID, Long> until = new HashMap<UUID, Long>();
    private static main pl;

    /** True while the player still has magic milk. Traps must ignore this player. */
    public static boolean active(Player p) {
        Long t = until.get(p.getUniqueId());
        return t != null && t > System.currentTimeMillis();
    }

    public static void init(main plugin) {
        pl = plugin;
        new BukkitRunnable() {
            @Override public void run() {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    Long t = until.get(p.getUniqueId());
                    if (t == null) continue;
                    if (t <= System.currentTimeMillis()) { until.remove(p.getUniqueId()); continue; }
                    stripTrapEffects(p);
                }
            }
        }.runTaskTimer(plugin, 5L, 5L);
    }

    private static void stripTrapEffects(Player p) {
        p.removePotionEffect(PotionEffectType.BLINDNESS);
        p.removePotionEffect(PotionEffectType.SLOW);
        p.removePotionEffect(PotionEffectType.SLOW_DIGGING);
    }

    @SuppressWarnings("deprecation")
    private static void takeOne(Player p, Material m) {
        ItemStack h = p.getItemInHand();
        if (h == null || h.getType() != m) return;
        if (h.getAmount() > 1) h.setAmount(h.getAmount() - 1); else p.setItemInHand(null);
        p.updateInventory();
    }

    @EventHandler
    public void onDrink(PlayerItemConsumeEvent e) {
        Player p = e.getPlayer();
        ItemStack it = e.getItem();
        if (it.getType() == Material.MILK_BUCKET) {
            e.setCancelled(true);                         // cancelled = no effect wipe, no empty bucket
            takeOne(p, Material.MILK_BUCKET);
            until.put(p.getUniqueId(), System.currentTimeMillis() + 30000L);
            stripTrapEffects(p);
            p.sendMessage(ChatColor.RED + "" + ChatColor.BOLD + "You have 30 seconds of magic milk!");
            p.playSound(p.getLocation(), Sound.BURP, 1f, 1f);
        } else if (it.getType() == Material.POTION && it.hasItemMeta() && it.getItemMeta().hasDisplayName()) {
            String n = it.getItemMeta().getDisplayName();
            PotionEffect fx = n.contains("Speed II") ? new PotionEffect(PotionEffectType.SPEED, 45 * 20, 1)
                    : n.contains("Jump Boost") ? new PotionEffect(PotionEffectType.JUMP, 45 * 20, 3) : null;
            if (fx == null) return;
            e.setCancelled(true);                         // no empty bottle is ever created
            takeOne(p, Material.POTION);
            p.addPotionEffect(fx, true);
            p.playSound(p.getLocation(), Sound.DRINK, 1f, 1f);
        }
    }
    @EventHandler
    public void onBucket(PlayerBucketEmptyEvent e) {
        final Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(pl, new Runnable() {
            @Override public void run() {
                p.getInventory().remove(Material.BUCKET);
                p.updateInventory();
            }
        });
    }
}