package com.mbn.USPBWP;

import net.md_5.bungee.api.chat.*;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

public class Announcer implements Listener {
    private static final String VERSION_URL = "https://noblecratemc.com/maps/java/universal-version.txt";
    private static final String UPDATE_LINK = "https://noblecratemc.com/maps/universal-map-view.html?edition=java&category=bedwars&map=universal#uvPlugins";
    private static final String APP = "https://noblecratemc.com/app/";
    private static final String MAPS = "https://noblecratemc.com/maps/universal-map-view.html?edition=java&category=bedwars&map=universal";
    private static final String PATREON = "https://www.patreon.com/cw/NoblecrateMC";
    private static final String KOFI = "https://ko-fi.com/noblecratemc";

    private static main plugin;
    private static volatile boolean updateAvailable = false;
    private static int idx = 0, matchRuns = 0;

    public static void start(main p) {
        plugin = p;
        // update check now, then every 30 min (async = no lag)
        new BukkitRunnable() {
            @Override public void run() { checkUpdate(); }
        }.runTaskTimerAsynchronously(p, 20L, 36000L);
        // announcements every 2 min
        // announcements every 2 min, in the lobby AND during a match
        new BukkitRunnable() {
            @Override public void run() {
                // during a match: every 3rd run is the /reset tip (ops only), the one after it is a bot-chat tip
                if (Game.state == Game.State.PLAYING) {
                    int m = ++matchRuns;
                    if (m % 3 == 0) { sendAll(reset(), true); return; }
                    if (m % 3 == 1) { sendAll(botTip(), false); return; }
                }
                for (int n = 0; n < 4; n++) {
                    int i = idx++ % 4;
                    if (i == 3 && !updateAvailable) continue;
                    sendAll(i == 0 ? app() : i == 1 ? maps() : i == 2 ? donate() : update(), false);
                    return;
                }
            }
        }.runTaskTimer(p, 1200L, 2400L);
    }

    private static void checkUpdate() {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(VERSION_URL).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (BWBots update checker)");
            int code = c.getResponseCode();
            if (code != 200) { plugin.getLogger().warning("Update check failed: HTTP " + code); return; }
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            String latest = r.readLine();
            r.close();
            if (latest == null) return;
            latest = latest.replace("\uFEFF", "").trim();
            if (!latest.matches("\\d+(\\.\\d+)*")) { plugin.getLogger().warning("Update check: bad version text '" + latest + "'"); return; }
            String mine = plugin.getDescription().getVersion();
            updateAvailable = newer(latest, mine);
            plugin.getLogger().info("Update check: online=" + latest + " installed=" + mine + " update=" + updateAvailable);
        } catch (Exception e) {
            plugin.getLogger().warning("Update check failed: " + e);
        }
    }

    private static boolean newer(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    private static int num(String s) {
        try { return Integer.parseInt(s.replaceAll("\\D", "")); } catch (Exception e) { return 0; }
    }

    // ---------------- events ----------------
    @EventHandler
    public void onJoin(final PlayerJoinEvent e) {
        new BukkitRunnable() {
            @Override public void run() {
                Player p = e.getPlayer();
                if (!p.isOnline() || !updateAvailable) return;
                deliver(p, update());
                p.playSound(p.getLocation(), org.bukkit.Sound.LEVEL_UP, 1f, 1f);
            }
        }.runTaskLater(plugin, 40L);
    }

    /** Call when a match starts. */
    public static void matchStart() {
        Bukkit.broadcastMessage(" ");
        Bukkit.broadcastMessage("" + ChatColor.GOLD + ChatColor.BOLD
                + "Protect your bed and destroy enemy beds while gathering resources from generators to upgrade your gear.");
        Bukkit.broadcastMessage(" ");
        Bukkit.getScheduler().runTaskLater(plugin, new Runnable() {
            @Override public void run() { if (Game.state == Game.State.PLAYING) sendAll(chatTip(), false); }
        }, 300L);
    }

    /** Call when a player is eliminated by a final kill. */
    public static void finalKill(Player p) {
        if (p != null && p.isOnline() && p.isOp()) deliver(p, reset());
    }

    // ---------------- sending (blank line above and below) ----------------
    private static void deliver(Player p, BaseComponent m) {
        p.sendMessage(" ");
        p.spigot().sendMessage(m);
        p.sendMessage(" ");
    }

    private static void sendAll(BaseComponent m, boolean opsOnly) {
        for (Player p : Bukkit.getOnlinePlayers()) if (!opsOnly || p.isOp()) deliver(p, m);
    }

    // ---------------- messages ----------------
    private static TextComponent make(String legacy, ClickEvent click, String hover) {
        TextComponent root = new TextComponent("");
        for (BaseComponent b : TextComponent.fromLegacyText(legacy)) root.addExtra(b);
        if (click != null) root.setClickEvent(click);
        if (hover != null) root.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new ComponentBuilder(hover).create()));
        return root;
    }

    private static BaseComponent reset() {
        return make("§e§lTIP §8» §fType §a/reset §fto start the game all over again. §b§n[Click to restart]",
                new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/reset"), "§aClick to run /reset");
    }

    private static int botTipIdx = 0;

    private static BaseComponent botTip() {
        int i = botTipIdx++ % 3;
        return i == 0 ? chatTip() : i == 1 ? personaTip() : callTip();
    }

    private static BaseComponent chatTip() {
        return make("§e§lTIP §8» §fType §a/chat §fto see everything your bots understand. Click a phrase to send it to your team. §b§n[Click to open]",
                new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/chat"), "§aClick to run /chat");
    }

    private static BaseComponent personaTip() {
        return make("§e§lTIP §8» §fType §a/persona §fto see what personality your bots have. §b§n[Click to open]",
                new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/persona"), "§aClick to run /persona");
    }

    private static BaseComponent callTip() {
        return make("§e§lTIP §8» §fCall your bots by typing §ainc§f, §avoid§f, §asplit §for §acome §fin chat. See §a/chat §ffor all of them. §b§n[Click]",
                new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/chat"), "§aClick to run /chat");
    }

    private static BaseComponent app() {
        return make("§d§lSSMC §8» §fDownload our SSMC app to seamlessly swap between server worlds anytime! "
                        + "It helps keep everything clean and organized. §b§n[Click me]",
                new ClickEvent(ClickEvent.Action.OPEN_URL, APP), "§7Open " + APP);
    }

    private static BaseComponent maps() {
        return make("§a§lMAPS §8» §fLike this map? Get more on our website for free! §b§n[Click me]",
                new ClickEvent(ClickEvent.Action.OPEN_URL, MAPS), "§7Open " + MAPS);
    }

    private static BaseComponent donate() {
        TextComponent r = make("§f§lDonate §c\u2764  ", null, null);
        r.addExtra(make("§6§l[Patreon]", new ClickEvent(ClickEvent.Action.OPEN_URL, PATREON), "§7Open Patreon"));
        r.addExtra(make(" §8/ ", null, null));
        r.addExtra(make("§9§l[Ko-fi]", new ClickEvent(ClickEvent.Action.OPEN_URL, KOFI), "§7Open Ko-fi"));
        return r;
    }

    private static BaseComponent update() {
        return make("§6§lUPDATE §8» §eA new update for this plugin is available. §b§n[Click me to download it]",
                new ClickEvent(ClickEvent.Action.OPEN_URL, UPDATE_LINK), "§7Open the download page");
    }
}