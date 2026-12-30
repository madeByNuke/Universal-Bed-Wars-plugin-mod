package com.mbn.USPBWP;

import org.bukkit.*;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.metadata.FixedMetadataValue;
import java.util.*;

public class UpgradeShop implements Listener {
    private static final String TITLE = "Team Upgrades";
    private static final String META = "upgrade_shop";
    private static final String[] IDS = {"forge", "haste", "sharp", "prot", "blind", "fatigue", "heal"};
    private static final String[] NAMES = {"Iron Forge", "Haste II", "Sharpened Swords", "Reinforced Armor", "Blindness Trap", "Miner Fatigue Trap", "Heal Pool"};
    private static final String[] ROMAN = {"I", "II", "III", "IV"};
    private static main plugin;

    public UpgradeShop(main p) { plugin = p; }

    // ------------------------------------------------------------------ spawning
    public static void spawnAll(World w) {
        removeAll(w);
        for (String key : Arena.teams.keySet()) {
            Location l = Arena.upgradeShop(key, w);
            Villager v = w.spawn(l, Villager.class);
            v.setMetadata(META, new FixedMetadataValue(plugin, key));
            v.setCustomNameVisible(false);
            Holo.spawn(plugin, l.clone().add(0, 1.95, 0), "§e§lTEAM UPGRADES", "upg");
            v.setProfession(Villager.Profession.LIBRARIAN);
            v.setRemoveWhenFarAway(false);
            try {
                net.minecraft.server.v1_8_R3.Entity nms = ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftVillager) v).getHandle();
                net.minecraft.server.v1_8_R3.NBTTagCompound tag = new net.minecraft.server.v1_8_R3.NBTTagCompound();
                nms.c(tag);
                tag.setInt("NoAI", 1);
                nms.f(tag);
            } catch (Exception e) { e.printStackTrace(); }
            v.teleport(l);
        }
    }

    public static void removeAll(World w) {
        Holo.removeAll(w, "upg", "TEAM UPGRADES");
        if (w == null) return;
        for (Villager v : w.getEntitiesByClass(Villager.class)) if (v.hasMetadata(META)) v.remove();
    }

    // ------------------------------------------------------------------ events
    @EventHandler
    public void onInteract(PlayerInteractEntityEvent e) {
        if (!(e.getRightClicked() instanceof Villager) || !e.getRightClicked().hasMetadata(META)) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        BotTeam t = Game.teamOf(p);
        if (t == null) { p.sendMessage(ChatColor.RED + "You are not in a match!"); return; }
        Inventory inv = Bukkit.createInventory(null, 27, TITLE);
        fill(inv, t.key, p);
        p.openInventory(inv);
    }

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Villager && e.getEntity().hasMetadata(META)) e.setCancelled(true);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!TITLE.equals(e.getInventory().getName())) return;
        e.setCancelled(true);
        int raw = e.getRawSlot();
        if (raw < 10 || raw > 16) return;
        Player p = (Player) e.getWhoClicked();
        BotTeam t = Game.teamOf(p);
        if (t == null) { p.closeInventory(); return; }
        int idx = raw - 10;
        int c = TeamUpgrades.cost(t.key, IDS[idx]);
        if (c < 0) {
            p.sendMessage(ChatColor.RED + "You already have this upgrade!");
            p.playSound(p.getLocation(), Sound.VILLAGER_NO, 1f, 1f);
            return;
        }
        if (diamonds(p) < c) {
            p.sendMessage(ChatColor.RED + "You don't have enough Diamonds! You need " + c + ".");
            p.playSound(p.getLocation(), Sound.VILLAGER_NO, 1f, 1f);
            return;
        }
        p.getInventory().removeItem(new ItemStack(Material.DIAMOND, c));
        TeamUpgrades.apply(t.key, IDS[idx]);
        TeamUpgrades.announce(t.key, p.getName(), IDS[idx]);
        fill(e.getInventory(), t.key, p);
        p.updateInventory();
    }

    // ------------------------------------------------------------------ gui
    private static int diamonds(Player p) {
        int n = 0;
        for (ItemStack s : p.getInventory().getContents()) if (s != null && s.getType() == Material.DIAMOND) n += s.getAmount();
        return n;
    }

    private static void fill(Inventory inv, String team, Player p) {
        TeamUpgrades.State s = TeamUpgrades.get(team);
        inv.setItem(10, icon(p, Material.FURNACE, 0, s.forge > 0, team, TeamUpgrades.FORGES[Math.min(s.forge, 3)],
                "Upgrades your team generator.", "Iron: 2x iron", "Gold: 2x gold", "Emerald: spawns emeralds", "Molten: 4x iron and gold, more emeralds"));
        inv.setItem(11, icon(p, Material.GOLD_PICKAXE, 1, s.haste, team, "Haste II",
                "Your team permanently", "gains Haste II."));
        inv.setItem(12, icon(p, Material.IRON_SWORD, 2, s.sharp, team, "Sharpened Swords",
                "Your team gets Sharpness I", "on all swords."));
        inv.setItem(13, icon(p, Material.IRON_CHESTPLATE, 3, s.prot > 0, team,
                "Reinforced Armor " + ROMAN[Math.min(s.prot, 3)],
                "Your team gets Protection on", "all armor pieces (tiers I-IV)."));
        inv.setItem(14, icon(p, Material.TRIPWIRE_HOOK, 4, s.blind, team, "Blindness Trap",
                "The next enemy near your bed gets", "Blindness and Slowness II for 10s."));
        inv.setItem(15, icon(p, Material.IRON_PICKAXE, 5, s.fatigue, team, "Miner Fatigue Trap",
                "The next enemy near your bed gets", "Mining Fatigue II for 10s."));
        inv.setItem(16, icon(p, Material.BEACON, 6, s.heal, team, "Heal Pool",
                "Creates a regeneration field", "around your island."));
    }

    private static ItemStack icon(Player p, Material m, int idx, boolean owned, String team, String name, String... desc) {
        ItemStack it = new ItemStack(m);
        ItemMeta im = it.getItemMeta();
        im.setDisplayName("§e" + name);
        List<String> lore = new ArrayList<String>();
        lore.add("");
        for (String d : desc) lore.add("§7" + d);
        lore.add("");
        int c = TeamUpgrades.cost(team, IDS[idx]);
        if (c >= 0) {
            lore.add(" §b\u25C6 §7Costs: §b" + c + " Diamond" + (c == 1 ? "" : "s"));
            lore.add("");
        }
        lore.add(c < 0 ? "§a\u25B8 Already purchased"
                : diamonds(p) >= c ? "§a\u25B8 Click to purchase" : "§c\u25B8 You don't have enough materials");
        im.setLore(lore);
        im.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
        if (owned) im.addEnchant(Enchantment.DURABILITY, 1, true);
        it.setItemMeta(im);
        return it;
    }
}