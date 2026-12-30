package com.mbn.USPBWP;

import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import java.util.Arrays;

public class MatchSettings implements Listener {
    private static final String TITLE = "Match Settings";
    private static main plugin;

    public static void init(main p) { plugin = p; }
    public static boolean duos() { return "DUOS".equals(plugin.getConfig().getString("mode", "SOLO")); }
    public static int size() { return duos() ? 2 : 1; }

    private static String path(String team, String what) {
        return "match." + (duos() ? "duos" : "solo") + "." + team + "." + what;
    }
    private static int get(String team, String what) {
        return Math.max(0, Math.min(size(), plugin.getConfig().getInt(path(team, what), size())));
    }
    public static int players(String team) { return get(team, "players"); }
    public static int bots(String team) { return get(team, "bots"); }

    private static void set(String team, String what, int v) { plugin.getConfig().set(path(team, what), v); }

    private static ItemStack icon(Material m, int data, String name, String... lore) {
        ItemStack i = new ItemStack(m, 1, (short) data);
        ItemMeta im = i.getItemMeta();
        im.setDisplayName(name);
        im.setLore(Arrays.asList(lore));
        i.setItemMeta(im);
        return i;
    }

    public static void open(Player p) {
        Inventory inv = Bukkit.createInventory(null, 54, TITLE);
        fill(inv);
        p.openInventory(inv);
    }

    private static void fill(Inventory inv) {
        inv.clear();
        for (int i = 0; i < 8; i++) {
            BotTeam t = BotTeam.of(Game.ORDER[i]);
            int pl = players(t.key), b = bots(t.key);
            boolean on = pl + b > 0;
            inv.setItem(i, icon(on ? Material.WOOL : Material.STAINED_GLASS_PANE, on ? t.wool : 15,
                    t.chat + t.display + (on ? " §a(ON)" : " §c(OFF)"), "§7Click to turn this team on/off"));
            inv.setItem(9 + i, icon(Material.SKULL_ITEM, 3, "§ePlayer slots: §f" + pl, "§7Click to change"));
            inv.setItem(18 + i, icon(Material.SKULL_ITEM, 2, "§aBots: §f" + b,
                    "§7Bots fill empty spots", "§7Click to change"));
        }
        inv.setItem(47, icon(Material.DIAMOND_SWORD, 0, "§bMode: §f" + (duos() ? "DUOS" : "SOLO"), "§7Click to switch"));
        inv.setItem(49, icon(Material.REDSTONE_COMPARATOR, 0, "§cBot Difficulty: §f" + Difficulty.current, "§7Click to change"));
        inv.setItem(51, icon(Material.TNT, 0, "§cReset to Default", "§7All teams on, full size", "§7(current mode only)"));
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!TITLE.equals(e.getView().getTopInventory().getTitle())) return;
        e.setCancelled(true);
        final Player p = (Player) e.getWhoClicked();
        int s = e.getRawSlot();
        if (!p.isOp() || Game.state != Game.State.LOBBY || s < 0 || s >= 54) return;

        if (s < 27 && s % 9 < 8) {
            String k = Game.ORDER[s % 9];
            if (s < 9) {
                int v = players(k) + bots(k) > 0 ? 0 : size();
                set(k, "players", v);
                set(k, "bots", v);
            } else if (s < 18) set(k, "players", (players(k) + 1) % (size() + 1));
            else set(k, "bots", (bots(k) + 1) % (size() + 1));
        } else if (s == 47) {
            plugin.getConfig().set("mode", duos() ? "SOLO" : "DUOS");
        } else if (s == 49) {
            Bukkit.getScheduler().runTask(plugin, new Runnable() {
                @Override public void run() { Game.openDiffGui(p); }
            });
            return;
        } else if (s == 51) {
            plugin.getConfig().set("match." + (duos() ? "duos" : "solo"), null);
        } else return;

        plugin.saveConfig();
        Game.validateChoices();
        fill(e.getView().getTopInventory());
        p.playSound(p.getLocation(), Sound.CLICK, 1f, 1f);
    }
}