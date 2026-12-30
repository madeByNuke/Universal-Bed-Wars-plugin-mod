package com.mbn.USPBWP;

import org.bukkit.*;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.*;

public class TeamUpgrades {
    public static class State { public boolean haste, sharp, heal, blind, fatigue; public int prot, forge; }
    public static final String[] FORGES = {"Iron Forge", "Gold Forge", "Emerald Forge", "Molten Forge"};

    /** Ticks between iron ingots from your normal team generator. The forge adds a 2nd stream at this rate. SET THIS TO MATCH YOUR GENERATOR. */
    private static final int[] PROT_COST = {2, 4, 8, 16};
    private static final Map<String, State> S = new HashMap<String, State>();
    private static BukkitRunnable task;

    public static State get(String team) {
        State s = S.get(team);
        if (s == null) { s = new State(); S.put(team, s); }
        return s;
    }

    /** Diamond cost, or -1 if it can't be bought right now (already owned / maxed / trap still armed). */
    public static int cost(String team, String item) {
        State s = get(team);
        if (item.equals("forge"))   return s.forge >= 4 ? -1 : 2 + s.forge * 2;
        if (item.equals("haste"))   return s.haste ? -1 : 2;
        if (item.equals("sharp"))   return s.sharp ? -1 : 4;
        if (item.equals("prot"))    return s.prot >= 4 ? -1 : PROT_COST[s.prot];
        if (item.equals("blind"))   return s.blind ? -1 : 1;
        if (item.equals("fatigue")) return s.fatigue ? -1 : 2;
        if (item.equals("heal"))    return s.heal ? -1 : 1;
        return -1;
    }

    /** Applies the purchase (payment is handled by the caller). */
    public static boolean apply(String team, String item) {
        if (cost(team, item) < 0) return false;
        State s = get(team);
        if (item.equals("forge")) s.forge++;
        else if (item.equals("haste")) s.haste = true;
        else if (item.equals("sharp")) s.sharp = true;
        else if (item.equals("prot")) s.prot++;
        else if (item.equals("blind")) s.blind = true;
        else if (item.equals("fatigue")) s.fatigue = true;
        else if (item.equals("heal")) s.heal = true;
        for (TeamBot tb : BotManager.all()) if (tb.key.equals(team)) tb.refreshGear();
        sync();
        return true;
    }

    public static void announce(String team, String buyer, String item) {
        String label = item.equals("forge") ? FORGES[get(team).forge - 1] : item.equals("haste") ? "Haste II"
                : item.equals("sharp") ? "Sharpened Swords" : item.equals("prot") ? "Reinforced Armor " + new String[]{"I", "II", "III", "IV"}[get(team).prot - 1]
                : item.equals("blind") ? "Blindness Trap" : item.equals("fatigue") ? "Miner Fatigue Trap" : "Heal Pool";
        for (Player m : Bukkit.getOnlinePlayers()) {
            BotTeam t = Game.teamOf(m);
            if (t == null || !t.key.equals(team)) continue;
            m.sendMessage(ChatColor.GREEN + buyer + " purchased " + ChatColor.GOLD + label);
            m.playSound(m.getLocation(), Sound.NOTE_PLING, 1f, 2f);
        }
    }

    public static void start(main plugin) {
        stop();
        S.clear();
        task = new BukkitRunnable() {
            @Override public void run() { sync(); Traps.tick(); }
        };
        task.runTaskTimer(plugin, 10L, 10L);
    }

    public static void stop() { if (task != null) { task.cancel(); task = null; } }

    /** New match / match over: wipe every upgrade and its effects. */
    public static void reset() {
        S.clear();
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.removePotionEffect(PotionEffectType.FAST_DIGGING);
            p.removePotionEffect(PotionEffectType.REGENERATION);
        }
        for (TeamBot t : BotManager.all()) t.refreshGear();
    }

    /** Removes empty bottles and merges every fireball into one stack named "Fireball". */
    private static void tidyInventory(Player p) {
        PlayerInventory inv = p.getInventory();
        if (inv.contains(Material.GLASS_BOTTLE)) inv.remove(Material.GLASS_BOTTLE);
        if (inv.contains(Material.BUCKET)) inv.remove(Material.BUCKET);

        ItemStack[] c = inv.getContents();
        int first = -1, total = 0, stacks = 0;
        boolean unnamed = false;
        for (int i = 0; i < c.length; i++) {
            ItemStack s = c[i];
            if (s == null || s.getType() != Material.FIREBALL) continue;
            stacks++;
            total += s.getAmount();
            if (first < 0) first = i;
            org.bukkit.inventory.meta.ItemMeta m = s.getItemMeta();
            if (m == null || !"§fFireball".equals(m.getDisplayName())) unnamed = true;
        }
        if (stacks == 0 || (stacks == 1 && !unnamed)) return;

        for (int i = 0; i < c.length; i++)
            if (c[i] != null && c[i].getType() == Material.FIREBALL) inv.setItem(i, null);
        ItemStack f = new ItemStack(Material.FIREBALL, Math.min(64, total));
        org.bukkit.inventory.meta.ItemMeta fm = f.getItemMeta();
        fm.setDisplayName("§fFireball");
        f.setItemMeta(fm);
        inv.setItem(first, f);
        if (total > 64) {
            ItemStack extra = f.clone();
            extra.setAmount(total - 64);
            inv.addItem(extra);
        }
    }

    // ------------------------------------------------------------------ runs every 10 ticks
    public static void sync() {
        if (Game.state != Game.State.PLAYING) return;
        for (Player tp : Bukkit.getOnlinePlayers()) tidyInventory(tp);

        for (Player p : Bukkit.getOnlinePlayers()) {
            BotTeam bt = Game.teamOf(p);
            if (bt == null || p.isDead() || p.getGameMode() != GameMode.SURVIVAL) continue;
            State s = get(bt.key);
            if (s.haste) p.addPotionEffect(new PotionEffect(PotionEffectType.FAST_DIGGING, 60, 1, true), true);
            if (s.heal && onIsland(p, bt.key)) p.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 60, 1, true), true);
            if (s.sharp || s.prot > 0) enchantPlayer(p, s);
        }

        for (TeamBot tb : BotManager.all()) {
            Zombie z = tb.bot();
            if (z == null || z.isDead()) continue;
            State s = get(tb.key);
            if (s.haste) z.addPotionEffect(new PotionEffect(PotionEffectType.FAST_DIGGING, 60, 1, true), true);
            if (s.heal && onIsland(z, tb.key)) z.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 60, 1, true), true);
        }
    }

    /** On the team's own island (not on a bridge or another island). */
    public static boolean onIsland(Entity e, String team) {
        Location b = BlueNavigator.beds.get(team), l = e.getLocation();
        if (b == null || l.getWorld() != b.getWorld()) return false;
        double dx = l.getX() - b.getX(), dz = l.getZ() - b.getZ();
        if (dx * dx + dz * dz > 1024.0) return false;
        BlueNavigator.Node n = BlueNavigator.nearestNode(l);
        return n != null && n.zone.equals(team);
    }

    private static void enchantPlayer(Player p, State s) {
        PlayerInventory inv = p.getInventory();
        if (s.sharp) {
            for (int i = 0; i < inv.getSize(); i++) {
                ItemStack it = inv.getItem(i);
                if (it != null && it.getType().name().endsWith("_SWORD") && it.getEnchantmentLevel(Enchantment.DAMAGE_ALL) < 1) {
                    it.addUnsafeEnchantment(Enchantment.DAMAGE_ALL, 1);
                    inv.setItem(i, it);
                }
            }
        }
        if (s.prot > 0) {
            ItemStack[] a = inv.getArmorContents();
            boolean ch = false;
            for (int i = 0; i < a.length; i++) {
                if (a[i] == null || a[i].getType() == Material.AIR) continue;
                if (a[i].getEnchantmentLevel(Enchantment.PROTECTION_ENVIRONMENTAL) != s.prot) {
                    a[i].removeEnchantment(Enchantment.PROTECTION_ENVIRONMENTAL);
                    a[i].addUnsafeEnchantment(Enchantment.PROTECTION_ENVIRONMENTAL, s.prot);
                    ch = true;
                }
            }
            if (ch) inv.setArmorContents(a);
        }
    }
}