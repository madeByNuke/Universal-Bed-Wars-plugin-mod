package com.mbn.USPBWP;

import org.bukkit.*;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.*;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scoreboard.*;
import java.util.*;

public class Game implements Listener {
    public enum State { LOBBY, REPAIRING, PLAYING, ENDING }
    public static final GameMode PLAY_MODE = GameMode.SURVIVAL;
    public static final String[] ORDER = {"red", "blue", "green", "yellow", "aqua", "white", "pink", "gray"};
    public static State state = State.LOBBY;
    public static long playingSince = 0L;

    private static final String START = ChatColor.GREEN + "" + ChatColor.BOLD + "Start Game";
    private static final String REPAIR = ChatColor.YELLOW + "" + ChatColor.BOLD + "Repair Map";
    private static final String TEAM = ChatColor.AQUA + "" + ChatColor.BOLD + "Choose Team";
    private static final String GUI = "Choose a Team";
    private static final String DIFF = ChatColor.RED + "" + ChatColor.BOLD + "Bot Difficulty";
    private static final String DIFF_GUI = "Bot Difficulty";
    private static final String SETTINGS = ChatColor.LIGHT_PURPLE + "" + ChatColor.BOLD + "Match Settings";

    private static main plugin;
    private static boolean needsRepair = true;
    private static long graceUntil;
    private static int lastMark = 0;
    private static final Map<UUID, BotTeam> choice = new HashMap<>(), teams = new HashMap<>();
    private static final Set<UUID> eliminated = new HashSet<>(), pending = new HashSet<>();
    private static final Map<UUID, Integer> tiers = new HashMap<>();
    private static final Map<String, Integer> kills = new HashMap<>();
    private static final Set<BotTeam> announced = new HashSet<>();
    public static void repairFailed() { state = State.LOBBY; };
    private static final Map<UUID, Integer> pick = new HashMap<>(), axe = new HashMap<>();
    private static final Set<UUID> shears = new HashSet<>();
    public static final Set<UUID> trackers = new HashSet<>();
    private static final Material[] PICKS = {null, Material.WOOD_PICKAXE, Material.STONE_PICKAXE, Material.IRON_PICKAXE, Material.DIAMOND_PICKAXE};
    private static final Material[] AXES  = {null, Material.WOOD_AXE, Material.STONE_AXE, Material.IRON_AXE, Material.DIAMOND_AXE};

    private static int tierOf(PlayerInventory inv, Material[] arr) {
        for (int i = 4; i >= 1; i--) if (inv.contains(arr[i])) return i;
        return 0;
    }

    /** Called on death: remembers shears and the DOWNGRADED pickaxe/axe (wood stays wood). */
    private static void recordTools(Player p) {
        PlayerInventory inv = p.getInventory();
        UUID id = p.getUniqueId();
        int pk = tierOf(inv, PICKS), ax = tierOf(inv, AXES);
        pick.put(id, pk > 0 ? Math.max(1, pk - 1) : 0);
        axe.put(id, ax > 0 ? Math.max(1, ax - 1) : 0);
        if (inv.contains(Material.SHEARS)) shears.add(id);
    }

    private static void clearTools() {
        pick.clear(); axe.clear(); shears.clear(); trackers.clear();
        TeamUpgrades.reset();
    }

    // ---------------------------------------------------------------- setup / helpers
    private static boolean inited = false;

    public static void init(main p) {
        if (inited) return;
        inited = true;
        plugin = p;
        Bukkit.getPluginManager().registerEvents(new Game(), p);
        MatchSettings.init(p);
        Bukkit.getPluginManager().registerEvents(new MatchSettings(), p);
        MagicMilk.init(p);
        Bukkit.getPluginManager().registerEvents(new MagicMilk(), p);
        Bukkit.getPluginManager().registerEvents(new GenShare(), p);
        UtilityItems.init(p);
        Bukkit.getPluginManager().registerEvents(new UtilityItems(), p);
        BlueNavigator.initGraph(world());
        new BukkitRunnable() { @Override public void run() { tick(); } }.runTaskTimer(p, 20L, 20L);
        world().setSpawnLocation(0, 186, 0);
        // every 10 ticks: keep the lobby area clear + kill item frames
        new BukkitRunnable() {
            @Override public void run() {
                World w = world();
                for (int x = 7; x <= 9; x++)
                    for (int y = 186; y <= 190; y++)
                        for (int z = -3; z <= 3; z++) {
                            org.bukkit.block.Block b = w.getBlockAt(x, y, z);
                            if (b.getType() != Material.AIR) b.setType(Material.AIR);
                        }
                for (World ww : Bukkit.getWorlds())
                    for (Entity en : ww.getEntities()) {
                        if (en instanceof org.bukkit.entity.ItemFrame) ((org.bukkit.entity.ItemFrame) en).setItem(null); // empty it first
                        if (en instanceof org.bukkit.entity.ItemFrame || en instanceof org.bukkit.entity.Painting) en.remove();
                        else if (en instanceof org.bukkit.entity.Item) {
                            Material m = ((org.bukkit.entity.Item) en).getItemStack().getType();
                            if (m == Material.MAP || m == Material.EMPTY_MAP || m == Material.ITEM_FRAME || m == Material.PAINTING) en.remove();
                        }
                    }
            }
        }.runTaskTimer(p, 10L, 10L);
    }

    private static World world() { return Bukkit.getWorlds().get(0); }
    private static Location lobby() { return new Location(world(), 0.5, 186, 0.5, -90f, 0f); }
    public static BotTeam teamOf(Player p) { return state == State.PLAYING ? teams.get(p.getUniqueId()) : null; }
    private static final Map<String, int[]> stats = new HashMap<String, int[]>();   // {kills, finals, beds}

    private static String statKey(org.bukkit.entity.Entity e) {
        if (e instanceof Player) return e.getUniqueId().toString();
        TeamBot tb = BotManager.of(e);
        return tb == null ? null : tb.id;
    }
    private static int[] statFor(String key) {
        int[] s = stats.get(key);
        if (s == null) { s = new int[3]; stats.put(key, s); }
        return s;
    }
    public static void recordKill(org.bukkit.entity.Entity killer, boolean fin) {
        if (state != State.PLAYING || killer == null) return;
        String k = statKey(killer);
        if (k == null) return;
        int[] s = statFor(k);
        s[0]++;
        if (fin) s[1]++;
    }
    public static void recordBed(org.bukkit.entity.Entity breaker) {
        if (state != State.PLAYING || breaker == null) return;
        String k = statKey(breaker);
        if (k != null) statFor(k)[2]++;
    }
    public static int[] statsOf(Player p) {
        int[] s = stats.get(p.getUniqueId().toString());
        return s == null ? new int[3] : s;
    }
    public static void addKill(String coloredName) {
        if (state != State.PLAYING) return;
        Integer n = kills.get(coloredName);
        kills.put(coloredName, n == null ? 1 : n + 1);
    }

    private static boolean inLobby(Player p) {
        return state != State.ENDING && !(state == State.PLAYING && teams.containsKey(p.getUniqueId()));
    }

    /** Used by bots to decide who they may attack. */
    public static boolean targetable(Player p) {
        if (!p.isOnline()) return false;
        GameMode gm = p.getGameMode();
        if (gm != GameMode.SURVIVAL && gm != GameMode.ADVENTURE) return false;
        if (state == State.ENDING) return false;
        if (state == State.PLAYING) {
            UUID id = p.getUniqueId();
            return teams.containsKey(id) && !eliminated.contains(id) && !pending.contains(id);
        }
        return true;
    }

    public static int aliveCount(BotTeam t) {
        int n = 0;
        for (Map.Entry<UUID, BotTeam> en : teams.entrySet())
            if (en.getValue() == t && !eliminated.contains(en.getKey()) && Bukkit.getPlayer(en.getKey()) != null) n++;
        for (TeamBot tb : BotManager.all()) if (tb.team == t && tb.isAlive()) n++;
        return n;
    }

    public static boolean isFinal(Entity v) {
        String key = null;
        TeamBot tb = BotManager.of(v);
        if (tb != null) key = tb.key;
        else if (v instanceof Player && state == State.PLAYING && teams.containsKey(v.getUniqueId()))
            key = teams.get(v.getUniqueId()).key;
        return key != null && !BlueNavigator.isBedAlive(v.getWorld(), key);
    }

    public static void announceElim(BotTeam t) {
        if (!announced.add(t)) return;
        Bukkit.broadcastMessage(ChatColor.WHITE + "" + ChatColor.BOLD + "ELIMINATION" + ChatColor.RESET
                + ChatColor.GRAY + " > " + t.chat + "Team " + t.display + ChatColor.RED + " was eliminated!");
    }

    public static void title(Player p, String t, String s, int in, int stay, int out)  {
        net.minecraft.server.v1_8_R3.PlayerConnection pc =
                ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer) p).getHandle().playerConnection;
        pc.sendPacket(new net.minecraft.server.v1_8_R3.PacketPlayOutTitle(
                net.minecraft.server.v1_8_R3.PacketPlayOutTitle.EnumTitleAction.TIMES, null, in, stay, out));
        pc.sendPacket(new net.minecraft.server.v1_8_R3.PacketPlayOutTitle(
                net.minecraft.server.v1_8_R3.PacketPlayOutTitle.EnumTitleAction.TITLE,
                new net.minecraft.server.v1_8_R3.ChatComponentText(t)));
        pc.sendPacket(new net.minecraft.server.v1_8_R3.PacketPlayOutTitle(
                net.minecraft.server.v1_8_R3.PacketPlayOutTitle.EnumTitleAction.SUBTITLE,
                new net.minecraft.server.v1_8_R3.ChatComponentText(s)));
    }

    private static void actionBar(Player p, String msg) {
        ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer) p).getHandle().playerConnection.sendPacket(
                new net.minecraft.server.v1_8_R3.PacketPlayOutChat(
                        new net.minecraft.server.v1_8_R3.ChatComponentText(msg), (byte) 2));
    }

    private static String center(String s) {
        int pad = Math.max(0, (320 - ChatColor.stripColor(s).length() * 6) / 8);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pad; i++) sb.append(' ');
        return sb + s;
    }

    // ---------------------------------------------------------------- items
    private static ItemStack item(Material m, int data, String name, String... lore) {
        ItemStack i = new ItemStack(m, 1, (short) data);
        ItemMeta im = i.getItemMeta();
        im.setDisplayName(name);
        if (lore.length > 0) im.setLore(Arrays.asList(lore));
        i.setItemMeta(im);
        return i;
    }

    private static ItemStack gear(Material m, Color c) {
        ItemStack i = new ItemStack(m);
        ItemMeta im = i.getItemMeta();
        if (c != null && im instanceof LeatherArmorMeta) ((LeatherArmorMeta) im).setColor(c);
        im.spigot().setUnbreakable(true);
        im.addItemFlags(ItemFlag.HIDE_UNBREAKABLE, ItemFlag.HIDE_ATTRIBUTES);
        i.setItemMeta(im);
        return i;
    }

    private static ItemStack mainItem() {
        return needsRepair ? item(Material.ANVIL, 0, REPAIR, ChatColor.GRAY + "Right click to repair the map")
                : item(Material.NETHER_STAR, 0, START, ChatColor.GRAY + "Right click to start");
    }

    private static void giveLobby(Player p) {
        for (org.bukkit.potion.PotionEffect pe : new ArrayList<org.bukkit.potion.PotionEffect>(p.getActivePotionEffects()))
            p.removePotionEffect(pe.getType());
        p.getInventory().clear();
        p.getInventory().setArmorContents(new ItemStack[4]);
        p.setGameMode(GameMode.ADVENTURE);
        p.setHealth(p.getMaxHealth());
        p.setFoodLevel(20);
        p.setFireTicks(0);
        p.getInventory().setItem(2, item(Material.WOOL, 0, TEAM, ChatColor.GRAY + "Pick your team"));
        opItems(p);
        p.getInventory().setHeldItemSlot(4);
        p.updateInventory();
    }

    private static void opItems(Player p) {
        if (!p.isOp()) return;
        p.getInventory().setItem(4, mainItem());
        p.getInventory().setItem(6, item(Material.REDSTONE_COMPARATOR, 0, SETTINGS,
                ChatColor.GRAY + "Mode, teams, bots, difficulty"));
    }

    private static void refreshItems() {
        for (Player p : Bukkit.getOnlinePlayers()) if (inLobby(p)) { opItems(p); p.updateInventory(); }
    }

    private static int chosen(BotTeam t, UUID except) {
        int n = 0;
        for (Map.Entry<UUID, BotTeam> en : choice.entrySet())
            if (en.getValue() == t && !en.getKey().equals(except)) n++;
        return n;
    }

    /** Kicks players out of teams that no longer have room. */
    static void validateChoices() {
        Map<BotTeam, Integer> used = new HashMap<BotTeam, Integer>();
        for (UUID id : new ArrayList<UUID>(choice.keySet())) {
            BotTeam t = choice.get(id);
            int n = used.containsKey(t) ? used.get(t) : 0;
            if (n < MatchSettings.players(t.key)) { used.put(t, n + 1); continue; }
            choice.remove(id);
            Player p = Bukkit.getPlayer(id);
            if (p == null) continue;
            org.bukkit.scoreboard.Team st = Bukkit.getScoreboardManager().getMainScoreboard().getTeam("bw_" + t.key);
            if (st != null) st.removeEntry(p.getName());
            p.sendMessage(ChatColor.RED + "Settings changed. Please choose a team again.");
        }
    }

    private static void recordTier(Player p) {
        ItemStack b = p.getInventory().getBoots();
        if (b == null) return;
        Material m = b.getType();
        tiers.put(p.getUniqueId(), m == Material.CHAINMAIL_BOOTS ? 1 : m == Material.IRON_BOOTS ? 2 : m == Material.DIAMOND_BOOTS ? 3 : 0);
    }

    private static void giveGear(Player p, BotTeam t) {
        Integer tr = tiers.get(p.getUniqueId());
        int ti = tr == null ? 0 : tr;
        Material[] legs = {Material.LEATHER_LEGGINGS, Material.CHAINMAIL_LEGGINGS, Material.IRON_LEGGINGS, Material.DIAMOND_LEGGINGS};
        Material[] boots = {Material.LEATHER_BOOTS, Material.CHAINMAIL_BOOTS, Material.IRON_BOOTS, Material.DIAMOND_BOOTS};
        PlayerInventory inv = p.getInventory();
        inv.setHelmet(gear(Material.LEATHER_HELMET, t.color));
        inv.setChestplate(gear(Material.LEATHER_CHESTPLATE, t.color));
        inv.setLeggings(gear(legs[ti], ti == 0 ? t.color : null));
        inv.setBoots(gear(boots[ti], ti == 0 ? t.color : null));
        inv.setItem(0, gear(Material.WOOD_SWORD, null));
        UUID pid = p.getUniqueId();
        if (shears.contains(pid)) inv.addItem(gear(Material.SHEARS, null));
        if (trackers.contains(pid)) {
            ItemStack trackerItem = new ItemStack(Material.COMPASS);
            org.bukkit.inventory.meta.ItemMeta trm = trackerItem.getItemMeta();
            trm.setDisplayName("§aPlayer Tracker");
            trackerItem.setItemMeta(trm);
            inv.addItem(trackerItem);
        }
        Integer pk = pick.get(pid), ax = axe.get(pid);
        if (pk != null && pk > 0) inv.addItem(gear(PICKS[pk], null));
        if (ax != null && ax > 0) inv.addItem(gear(AXES[ax], null));
        inv.setHeldItemSlot(0);
        p.updateInventory();
    }

    private static void spawnPlayer(Player p) {
        BotTeam t = teams.get(p.getUniqueId());
        if (t == null) return;
        for (org.bukkit.potion.PotionEffect e : new ArrayList<org.bukkit.potion.PotionEffect>(p.getActivePotionEffects()))
            p.removePotionEffect(e.getType());
        p.getInventory().clear();
        p.setGameMode(PLAY_MODE);
        p.setHealth(p.getMaxHealth());
        p.setFoodLevel(20);
        p.setSaturation(20f);
        p.setFireTicks(0);
        p.teleport(t.spawn(world()));
        giveGear(p, t);
    }

    // ---------------------------------------------------------------- team GUI
    private static void openGui(Player p) {
        Inventory inv = Bukkit.createInventory(null, 9, GUI);
        BotTeam mine = choice.get(p.getUniqueId());
        for (int i = 0; i < 8; i++) {
            BotTeam t = BotTeam.of(ORDER[i]);
            int n = chosen(t, null), max = MatchSettings.players(t.key);
            inv.setItem(i, item(Material.WOOL, t.wool, t.chat + "" + ChatColor.BOLD + t.display + " Team",
                    mine == t ? ChatColor.GREEN + "Selected!" : n >= max ? ChatColor.RED + "Full / closed" : ChatColor.GRAY + "Click to join",
                    ChatColor.GRAY + "Players: " + ChatColor.WHITE + n + "/" + max));
        }
        p.openInventory(inv);
    }

    private static ChatColor diffColor(Difficulty d) {
        switch (d) {
            case EASY: return ChatColor.GREEN;
            case NORMAL: return ChatColor.YELLOW;
            case HARD: return ChatColor.GOLD;
            default: return ChatColor.RED;
        }
    }

    private static String cap(String s) { return s.charAt(0) + s.substring(1).toLowerCase(); }

    private static ItemStack diffItem() {
        Difficulty d = Difficulty.current;
        return item(Material.REDSTONE_COMPARATOR, 0, DIFF, ChatColor.GRAY + "Right click to change",
                ChatColor.GRAY + "Current: " + diffColor(d) + cap(d.name()));
    }

    static void openDiffGui(Player p) {
        Inventory inv = Bukkit.createInventory(null, 9, DIFF_GUI);
        Difficulty[] all = Difficulty.values();
        int[] data = {5, 4, 1, 14};                                   // lime, yellow, orange, red wool
        String[] desc = {"Slow reactions, bad aim", "Balanced (default)", "Fast reactions, good aim", "Near-perfect bots"};
        for (int i = 0; i < all.length; i++) {
            boolean sel = Difficulty.current == all[i];
            ItemStack it = item(Material.WOOL, data[i], diffColor(all[i]) + "" + ChatColor.BOLD + cap(all[i].name()),
                    ChatColor.GRAY + desc[i], sel ? ChatColor.GREEN + "Selected!" : ChatColor.GRAY + "Click to select");
            if (sel) {
                ItemMeta im = it.getItemMeta();
                im.addEnchant(org.bukkit.enchantments.Enchantment.DURABILITY, 1, true);
                im.addItemFlags(ItemFlag.HIDE_ENCHANTS);
                it.setItemMeta(im);
            }
            inv.setItem(1 + i * 2, it);                               // slots 1, 3, 5, 7
        }
        p.openInventory(inv);
    }

    private static void choose(Player p, BotTeam t) {
        if (t == null) return;
        if (!Arena.teams.containsKey(t.key)) { p.sendMessage(ChatColor.RED + "That team isn't in this arena."); return; }
        if (chosen(t, p.getUniqueId()) >= MatchSettings.players(t.key)) {
            p.sendMessage(ChatColor.RED + "That team is full or closed.");
            return;
        }
        choice.put(p.getUniqueId(), t);
        Scoreboard sb = Bukkit.getScoreboardManager().getMainScoreboard();
        for (BotTeam b : BotTeam.values()) {
            Team st = sb.getTeam("bw_" + b.key);
            if (st != null) st.removeEntry(p.getName());
        }
        Team st = sb.getTeam("bw_" + t.key);
        if (st != null) st.addEntry(p.getName());
        p.closeInventory();
        p.playSound(p.getLocation(), Sound.CLICK, 1f, 1f);
        p.sendMessage(ChatColor.WHITE + "You joined the " + t.chat + t.display + " Team" + ChatColor.WHITE + "!");
    }

    // ---------------------------------------------------------------- repair
    private static void startRepair() {
        state = State.REPAIRING;
        lastMark = 0;
        Bukkit.broadcastMessage(ChatColor.YELLOW + "Map repair started...");
        plugin.startArenaRepair(world());
    }

    public static void progress(int pct) {
        if (pct == 0) lastMark = 0;
        for (Player p : Bukkit.getOnlinePlayers()) actionBar(p, ChatColor.YELLOW + "Repairing map... " + ChatColor.WHITE + pct + "%");
        if (pct / 25 > lastMark) {
            lastMark = pct / 25;
            Bukkit.broadcastMessage(ChatColor.YELLOW + "Map repair progress: " + ChatColor.WHITE + pct + "%");
        }
    }

    public static void onRepaired() {
        needsRepair = false;
        if (state == State.REPAIRING) state = State.LOBBY;
        for (Player p : Bukkit.getOnlinePlayers()) {
            actionBar(p, ChatColor.GREEN + "Map repaired!");
            p.playSound(p.getLocation(), Sound.LEVEL_UP, 1f, 1f);
        }
        Bukkit.broadcastMessage(ChatColor.GREEN + "Map repair complete! You can start a game now.");
        refreshItems();
    }

    // ---------------------------------------------------------------- start / end
    @SuppressWarnings("deprecation")
    private static void start(Player op) {
        Bukkit.getWorlds().get(0).setGameRuleValue("mobGriefing", "true");
        main.lastHitter.clear();

        World w = world();
        Map<UUID, BotTeam> joined = new HashMap<UUID, BotTeam>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            BotTeam t = choice.get(p.getUniqueId());
            if (t != null) joined.put(p.getUniqueId(), t);
        }
        Map<BotTeam, Integer> botCount = new HashMap<BotTeam, Integer>();
        int active = 0;
        for (BotTeam t : BotTeam.values()) {
            int humans = Collections.frequency(joined.values(), t);
            int b = Math.max(0, Math.min(MatchSettings.bots(t.key), MatchSettings.size() - humans));
            if (!Arena.teams.containsKey(t.key)) b = 0;
            botCount.put(t, b);
            if (humans + b > 0) active++;
        }
        if (active < 2) { op.sendMessage(ChatColor.RED + "You need at least 2 teams."); return; }

        teams.clear(); eliminated.clear(); pending.clear(); tiers.clear(); kills.clear(); stats.clear(); announced.clear(); clearTools();
        ChestManager.clearAll(w);
        teams.putAll(joined);
        BotManager.setup(w);
        for (BotTeam t : BotTeam.values()) {
            for (int i = 0; i < botCount.get(t); i++)
                BotManager.get(i == 0 ? t.key : t.key + "2").spawnFresh(w);
            if (botCount.get(t) == 0 && !teams.containsValue(t)) {     // unused team: no bed
                announced.add(t);
                Location b = BlueNavigator.beds.get(t.key);
                if (b == null) continue;
                for (int dx = -1; dx <= 1; dx++)
                    for (int dz = -1; dz <= 1; dz++) {
                        org.bukkit.block.Block bl = w.getBlockAt(b.getBlockX() + dx, b.getBlockY(), b.getBlockZ() + dz);
                        if (bl.getType() == Material.BED_BLOCK) bl.setTypeIdAndData(0, (byte) 0, false);
                    }
            }
        }
        state = State.PLAYING;
        BlockTrack.clear();
        for (BotTeam t : BotTeam.values()) {
            Location bl = BlueNavigator.beds.get(t.key);
            if (bl == null) continue;
            for (int layer = 1; layer <= 2; layer++)
                for (int[] p : BedDefense.layer(t.key, layer))
                { org.bukkit.block.Block rb = bl.getWorld().getBlockAt(p[0], p[1], p[2]); if (rb.getType() == Material.AIR) BlockTrack.add(rb); }
        }
        playingSince = System.currentTimeMillis();
        plugin.getShopManager().spawnAllShops(w);
        TeamUpgrades.reset();
        TeamUpgrades.start(plugin);
        ResourceGens.start(plugin, w);
        UpgradeShop.spawnAll(w);
        GeneratorManager.start(plugin, w);
        graceUntil = System.currentTimeMillis() + 4000L;
        for (Player p : Bukkit.getOnlinePlayers()) if (teams.containsKey(p.getUniqueId())) spawnPlayer(p);
        Bukkit.broadcastMessage(ChatColor.GREEN + "" + ChatColor.BOLD + "The game has started!");
        Announcer.matchStart();
    }

    @SuppressWarnings("deprecation")
    public static boolean forceReset() {
        if (state != State.PLAYING && state != State.ENDING) return false;
        World w = world();
        state = State.ENDING;                       // freezes tick() and respawn countdowns
        plugin.getShopManager().removeAllShops(w);
        GeneratorManager.stop();
        ResourceGens.stop();
        TeamUpgrades.stop();
        UpgradeShop.removeAll(w);
        BotManager.setup(w);                        // removes bots + guide stands, rebuilds graph
        for (Location b : BlueNavigator.beds.values())   // remove every bed (both halves)
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++) {
                    org.bukkit.block.Block bl = w.getBlockAt(b.getBlockX() + dx, b.getBlockY(), b.getBlockZ() + dz);
                    if (bl.getType() == Material.BED_BLOCK) bl.setTypeIdAndData(0, (byte) 0, false);
                }
        GeneratorManager.clearItems(w);
        for (Entity en : w.getEntities()) if (en instanceof org.bukkit.entity.Projectile) en.remove();
        ChestManager.clearAll(w);                   // team chests + ender chests
        clearTools();                               // also resets team upgrades
        teams.clear(); eliminated.clear(); pending.clear(); tiers.clear(); kills.clear(); stats.clear(); announced.clear();
        needsRepair = true;                         // lobby item becomes "Repair Map" again
        state = State.LOBBY;
        Bukkit.broadcastMessage(ChatColor.RED + "" + ChatColor.BOLD + "The match was reset.");
        for (Player p : Bukkit.getOnlinePlayers()) { p.closeInventory(); p.teleport(lobby()); giveLobby(p); }
        startRepair();
        return true;
    }

    private static void tick() {
        if (state != State.PLAYING || System.currentTimeMillis() < graceUntil) return;
        BotTeam last = null;
        int alive = 0;
        for (BotTeam t : BotTeam.values()) {
            if (aliveCount(t) > 0 || BlueNavigator.isBedAlive(null, t.key)) { alive++; last = t; } else announceElim(t);
        }
        if (alive <= 1) end(alive == 1 ? last : null);
    }

    /** Called by the generator timeline when the final phase runs out. */
    public static void drawEnd() {
        if (state == State.PLAYING) end(null);
    }

    private static void end(BotTeam winner) {
        plugin.getShopManager().removeAllShops(world());
        state = State.ENDING;
        needsRepair = true;
        GeneratorManager.stop();
        ResourceGens.stop();
        TeamUpgrades.stop();
        UpgradeShop.removeAll(world());
        GeneratorManager.clearItems(world());
        if (winner == null) {
            Bukkit.broadcastMessage(ChatColor.RED + "Game over! Nobody won.");
            for (Player p : Bukkit.getOnlinePlayers()) {
                title(p, ChatColor.RED + "" + ChatColor.BOLD + "GAME OVER!", ChatColor.GRAY + "The match ended in a draw!", 5, 80, 10);
                p.playSound(p.getLocation(), Sound.ENDERDRAGON_GROWL, 1f, 1f);
            }
        } else {
            announceWin(winner);
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (!teams.containsKey(p.getUniqueId())) continue;
                p.playSound(p.getLocation(), Sound.LEVEL_UP, 1f, 1f);
                if (teams.get(p.getUniqueId()) == winner)
                    title(p, ChatColor.GOLD + "" + ChatColor.BOLD + "VICTORY!", "", 5, 80, 10);
            }
        }
        Bukkit.getScheduler().runTaskLater(plugin, new Runnable() {
            @Override public void run() { if (state == State.ENDING) toLobby(); }
        }, 100L);
    }

    private static void toLobby() {
        plugin.getShopManager().removeAllShops(world());
        GeneratorManager.stop();
        GeneratorManager.clearItems(world());
        BotManager.setup(world());
        teams.clear(); eliminated.clear(); pending.clear(); tiers.clear(); announced.clear();
        state = State.LOBBY;
        for (Player p : Bukkit.getOnlinePlayers()) { p.teleport(lobby()); giveLobby(p); }
        startRepair();
    }

    private static void announceWin(BotTeam w) {
        String bar = ChatColor.GREEN + "" + ChatColor.BOLD + "----------------------------------------------------";
        StringBuilder names = new StringBuilder();
        for (Map.Entry<UUID, BotTeam> en : teams.entrySet()) {
            if (en.getValue() != w) continue;
            if (names.length() > 0) names.append(", ");
            names.append(Bukkit.getOfflinePlayer(en.getKey()).getName());
        }
        if (names.length() == 0) names.append(w.display).append(" Bot");

        List<Map.Entry<String, Integer>> top = new ArrayList<Map.Entry<String, Integer>>(kills.entrySet());
        Collections.sort(top, new Comparator<Map.Entry<String, Integer>>() {
            @Override public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) { return b.getValue() - a.getValue(); }
        });
        String[] lab = {ChatColor.YELLOW + "" + ChatColor.BOLD + "1st Killer", ChatColor.GOLD + "" + ChatColor.BOLD + "2nd Killer",
                ChatColor.RED + "" + ChatColor.BOLD + "3rd Killer"};

        Bukkit.broadcastMessage(w.chat + w.display + " Team" + ChatColor.GREEN + " has won the game!");
        Bukkit.broadcastMessage(bar);
        Bukkit.broadcastMessage(center(ChatColor.WHITE + "" + ChatColor.BOLD + "Bedwars"));
        Bukkit.broadcastMessage("");
        Bukkit.broadcastMessage(center(w.chat + w.display + "s" + ChatColor.GRAY + " - " + ChatColor.WHITE + names));
        Bukkit.broadcastMessage("");
        for (int i = 0; i < 3 && i < top.size(); i++)
            Bukkit.broadcastMessage(center(lab[i] + ChatColor.GRAY + " - " + top.get(i).getKey()
                    + ChatColor.GRAY + " - " + ChatColor.GRAY + top.get(i).getValue()));
        Bukkit.broadcastMessage("");
        Bukkit.broadcastMessage(bar);
    }

    // ---------------------------------------------------------------- events
    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack it = e.getItem();
        if (it == null || !it.hasItemMeta() || !it.getItemMeta().hasDisplayName()) return;
        String n = it.getItemMeta().getDisplayName();
        Player p = e.getPlayer();
        if (!n.equals(TEAM) && !n.equals(REPAIR) && !n.equals(START) && !n.equals(SETTINGS)) return;
        e.setCancelled(true);
        if (state != State.LOBBY) { p.sendMessage(ChatColor.RED + "Not available right now."); return; }
        if (n.equals(TEAM)) { openGui(p); return; }
        if (!p.isOp()) { p.sendMessage(ChatColor.RED + "Operators only."); return; }
        if (n.equals(REPAIR)) startRepair();
        else if (n.equals(SETTINGS)) MatchSettings.open(p);
        else {
            boolean canJoin = false;
            for (BotTeam t : BotTeam.values()) if (MatchSettings.players(t.key) > 0) canJoin = true;
            if (canJoin && !choice.containsKey(p.getUniqueId())) openGui(p); else start(p);
        }
    }

    private static String sideOf(Entity e) {
        if (e instanceof Player) {
            BotTeam t = teamOf((Player) e);
            return t == null ? null : t.key;
        }
        return BotManager.teamKey(e);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onFriendlyFire(org.bukkit.event.entity.EntityDamageByEntityEvent e) {
        Entity a = e.getDamager();
        if (a instanceof org.bukkit.entity.Projectile && ((org.bukkit.entity.Projectile) a).getShooter() instanceof Entity)
            a = (Entity) ((org.bukkit.entity.Projectile) a).getShooter();
        if (a.equals(e.getEntity())) return;
        String s = sideOf(a);
        if (s != null && s.equals(sideOf(e.getEntity()))) e.setCancelled(true);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player)) return;
        Player p = (Player) e.getWhoClicked();
        if (DIFF_GUI.equals(e.getView().getTopInventory().getTitle())) {
            e.setCancelled(true);
            int slot = e.getRawSlot();
            if (state == State.LOBBY && slot >= 1 && slot <= 7 && slot % 2 == 1 && p.isOp()) {
                Difficulty d = Difficulty.values()[(slot - 1) / 2];
                Difficulty.current = d;
                plugin.getConfig().set("difficulty", d.name());
                plugin.saveConfig();
                p.closeInventory();
                p.playSound(p.getLocation(), Sound.NOTE_PLING, 1f, 2f);
                Bukkit.broadcastMessage(ChatColor.GRAY + p.getName() + " set the bot difficulty to "
                        + diffColor(d) + ChatColor.BOLD + d.name());
                refreshItems();
            }
            return;
        }
        if (GUI.equals(e.getView().getTopInventory().getTitle())) {
            e.setCancelled(true);
            if (e.getRawSlot() >= 0 && e.getRawSlot() < 8) choose(p, BotTeam.of(ORDER[e.getRawSlot()]));
            return;
        }
        if (inLobby(p)) e.setCancelled(true);
    }

    /** The team a player is on: their match team, or their lobby choice. */
    public static BotTeam teamFor(Player p) {
        BotTeam t = teamOf(p);
        return t != null ? t : choice.get(p.getUniqueId());
    }

    @EventHandler public void onDrop(PlayerDropItemEvent e) { if (inLobby(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onItemDmg(PlayerItemDamageEvent e) { if (state == State.PLAYING) e.setCancelled(true); }
    @EventHandler public void onFood(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player) { e.setCancelled(true); ((Player) e.getEntity()).setSaturation(20f); }
    }
    @EventHandler public void onDmg(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player && inLobby((Player) e.getEntity())) e.setCancelled(true);
    }

    public static void noteArmor(Player p) { recordTier(p); }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        final Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, new Runnable() {
            @Override public void run() { if (p.isOnline()) { p.teleport(lobby()); giveLobby(p); } }
        }, 2L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        choice.remove(id);
        pending.remove(id);
        if (teams.containsKey(id)) eliminated.add(id);
        for (BotTeam b : BotTeam.values()) {
            Team st = Bukkit.getScoreboardManager().getMainScoreboard().getTeam("bw_" + b.key);
            if (st != null) st.removeEntry(e.getPlayer().getName());
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        BotTeam t = state == State.PLAYING ? teams.get(e.getPlayer().getUniqueId()) : null;
        e.setRespawnLocation(t != null ? t.spawn(world()).add(0, 12, 0) : lobby());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent e) {
        final Player p = e.getEntity();
        final UUID id = p.getUniqueId();
        final BotTeam t = state == State.PLAYING ? teams.get(id) : null;
        final boolean bedAtDeath = t != null && BlueNavigator.isBedAlive(world(), t.key); // decided NOW
        if (t != null) { recordTier(p); recordTools(p); }
        Bukkit.getScheduler().runTaskLater(plugin, new Runnable() {
            @Override public void run() {
                if (!p.isOnline()) return;
                if (p.isDead()) p.spigot().respawn();
                if (t == null) { giveLobby(p); return; }
                p.setGameMode(GameMode.SPECTATOR);
                if (!bedAtDeath) {
                    eliminated.add(id);
                    title(p, ChatColor.RED + "" + ChatColor.BOLD + "YOU DIED!", ChatColor.GRAY + "You have been eliminated!", 0, 60, 10);
                    Announcer.finalKill(p);
                    return;
                }
                countdown(p);
            }
        }, 1L);
    }

    private static void countdown(final Player p) {
        final UUID id = p.getUniqueId();
        if (!pending.add(id)) return;
        new BukkitRunnable() {
            int s = 5;
            @Override public void run() {
                if (!p.isOnline() || state != State.PLAYING) { pending.remove(id); cancel(); return; }
                if (s <= 0) {
                    pending.remove(id);
                    spawnPlayer(p);
                    title(p, ChatColor.GREEN + "" + ChatColor.BOLD + "RESPAWNED!", "", 0, 20, 10);
                    cancel();
                    return;
                }
                String msg = ChatColor.YELLOW + "You will respawn in " + ChatColor.RED + s + ChatColor.YELLOW
                        + " second" + (s == 1 ? "" : "s") + "!";
                title(p, ChatColor.RED + "" + ChatColor.BOLD + "YOU DIED!", msg, 0, 25, 0);
                p.sendMessage(msg);
                s--;
            }
        }.runTaskTimer(plugin, 0L, 20L);
    }
}