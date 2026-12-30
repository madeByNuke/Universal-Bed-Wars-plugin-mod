package com.mbn.USPBWP;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.v1_8_R3.PacketPlayOutPlayerInfo;
import net.minecraft.server.v1_8_R3.PlayerConnection;
import net.minecraft.server.v1_8_R3.WorldSettings;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.scoreboard.*;
import java.lang.reflect.Field;
import java.util.*;

public class PlayerBoards {
    private static final Map<UUID, Scoreboard> boards = new HashMap<UUID, Scoreboard>();
    private static final Map<UUID, Set<String>> tabShown = new HashMap<UUID, Set<String>>();
    private static final int LINES = 15;

    /** Same UUID for a team's bot everywhere (tab entry + body), so skin and tab entry always match. */
    public static UUID tabId(BotTeam t) { return UUID.nameUUIDFromBytes(("UniversalBedWars:" + t.key).getBytes()); }

    /** Call every ~10 ticks. */
    public static void update() {
        Set<UUID> online = new HashSet<UUID>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            online.add(p.getUniqueId());
            Scoreboard sb = boards.get(p.getUniqueId());
            if (sb == null || p.getScoreboard() != sb) {
                sb = build();
                boards.put(p.getUniqueId(), sb);
                p.setScoreboard(sb);
                sendTabText(p);
            }
            sync(sb, p);
            syncTab(p);
        }
        boards.keySet().retainAll(online);
        tabShown.keySet().retainAll(online);
    }

    private static String MAP_NAME = "Unknown Map";

    public static void loadMapName() {
        try {
            java.util.Properties props = new java.util.Properties();
            try (java.io.InputStream in = new java.io.FileInputStream("server.properties")) {
                props.load(in);
            }
            String folder = props.getProperty("level-name", "world");
            java.io.File dir = new java.io.File(Bukkit.getWorldContainer(), folder);
            java.io.File cache = new java.io.File(dir, "mapname.txt");
            String name;
            if (cache.exists()) {
                name = new String(java.nio.file.Files.readAllBytes(cache.toPath()), "UTF-8").trim();
            } else {
                try (java.io.InputStream in = new java.io.FileInputStream(new java.io.File(dir, "level.dat"))) {
                    name = net.minecraft.server.v1_8_R3.NBTCompressedStreamTools.a(in)
                            .getCompound("Data").getString("LevelName");
                }
                if (!name.isEmpty()) java.nio.file.Files.write(cache.toPath(), name.getBytes("UTF-8"));
            }
            if (!name.isEmpty()) MAP_NAME = name.replace("\\", "").replace("\"", "'");
        } catch (Exception e) { e.printStackTrace(); }
    }

    private static void sendTabText(Player p) {
        try {
            String version = org.bukkit.plugin.java.JavaPlugin.getProvidingPlugin(PlayerBoards.class).getDescription().getVersion();
            String header = "\u00A7f\u00A7lPlaying \u00A7e\u00A7lBed Wars \u00A7f\u00A7lon \u00A7b\u00A7l" + MAP_NAME
                    + "\\n\u00A7fU-version \u00A7a" + version + "\\n";
            String footer = "\\n\u00A7fVisit \u00A7e\u00A7lnoblecratemc.com \u00A7ffor more maps and plugins";
            net.minecraft.server.v1_8_R3.IChatBaseComponent h = net.minecraft.server.v1_8_R3.IChatBaseComponent.ChatSerializer.a("{\"text\":\"" + header + "\"}");
            net.minecraft.server.v1_8_R3.IChatBaseComponent f = net.minecraft.server.v1_8_R3.IChatBaseComponent.ChatSerializer.a("{\"text\":\"" + footer + "\"}");
            net.minecraft.server.v1_8_R3.PacketPlayOutPlayerListHeaderFooter pk = new net.minecraft.server.v1_8_R3.PacketPlayOutPlayerListHeaderFooter(h);
            Field b = pk.getClass().getDeclaredField("b");
            b.setAccessible(true);
            b.set(pk, f);
            ((CraftPlayer) p).getHandle().playerConnection.sendPacket(pk);
        } catch (Exception e) { e.printStackTrace(); }
    }

    private static Scoreboard build() {
        Scoreboard sb = Bukkit.getScoreboardManager().getNewScoreboard();
        Objective hp = sb.registerNewObjective("bw_hp", "dummy");
        hp.setDisplaySlot(DisplaySlot.BELOW_NAME);
        hp.setDisplayName(ChatColor.RED + "\u2764");
        Objective tab = sb.registerNewObjective("bw_tab", "dummy");
        tab.setDisplaySlot(DisplaySlot.PLAYER_LIST);
        Objective side = sb.registerNewObjective("bw_side", "dummy");
        side.setDisplayName(ChatColor.YELLOW + "" + ChatColor.BOLD + "BED WARS");
        for (BotTeam t : BotTeam.values()) sb.registerNewTeam("bw_" + t.key).setPrefix(t.chat.toString());
        for (int i = 0; i < LINES; i++) sb.registerNewTeam("bw_l" + i).addEntry(entry(i));
        return sb;
    }

    private static String entry(int i) { return ChatColor.values()[i].toString() + ChatColor.RESET; }

    private static void sync(Scoreboard sb, Player viewer) {
        Objective hp = sb.getObjective("bw_hp"), tab = sb.getObjective("bw_tab"), side = sb.getObjective("bw_side");
        BotTeam mine = Game.teamFor(viewer);

        // name colours: bots + players, by team
        for (BotTeam t : BotTeam.values()) {
            Team st = sb.getTeam("bw_" + t.key);
            Set<String> want = new HashSet<String>();
            for (TeamBot tb : BotManager.all()) if (tb.team == t) want.add(tb.botName());
            for (Player p : Bukkit.getOnlinePlayers()) if (Game.teamFor(p) == t) want.add(p.getName());
            for (String e : new ArrayList<String>(st.getEntries())) if (!want.contains(e)) st.removeEntry(e);
            for (String e : want) if (!st.hasEntry(e)) st.addEntry(e);
        }

        // health (under the name and in the tab list)
        for (Player p : Bukkit.getOnlinePlayers()) {
            int h = (int) Math.ceil(p.getHealth());
            hp.getScore(p.getName()).setScore(h);
            tab.getScore(p.getName()).setScore(h);
        }
        for (TeamBot tb : BotManager.all()) {
            Zombie z = tb.bot();
            String n = tb.botName();
            if (z == null || z.isDead()) sb.resetScores(n);
            else { int h = (int) Math.ceil(z.getHealth()); hp.getScore(n).setScore(h); tab.getScore(n).setScore(h); }
        }

        // sidebar with YOU
        if (BlueNavigator.beds.isEmpty()) { side.setDisplaySlot(null); return; }
        side.setDisplaySlot(DisplaySlot.SIDEBAR);
        int i = 0;
        line(sb, side, i++, ChatColor.GRAY + "U-version " + org.bukkit.plugin.java.JavaPlugin.getProvidingPlugin(PlayerBoards.class).getDescription().getVersion());
        String up = ResourceGens.nextUpgrade();
        line(sb, side, i++, up != null ? up : ChatColor.GRAY + "Generators maxed");
        line(sb, side, i++, "");
        for (String k : Game.ORDER) {
            BotTeam t = BotTeam.of(k);
            Location bl = BlueNavigator.beds.get(t.key);
            int n = Game.aliveCount(t);
            String st = (bl != null && BlueNavigator.isBedAlive(bl.getWorld(), t.key)) ? ChatColor.GREEN + "\u2714"
                    : n > 0 ? ChatColor.GREEN + "" + n : ChatColor.RED + "\u2716";
            line(sb, side, i++, t.chat + t.display.substring(0, 1) + " " + ChatColor.WHITE + t.display + ": " + st
                    + (t == mine ? ChatColor.GRAY + " YOU" : ""));
        }
        line(sb, side, i++, "");
        int[] stat = Game.statsOf(viewer);
        line(sb, side, i++, ChatColor.WHITE + "Kills: " + ChatColor.GREEN + stat[0]);
        line(sb, side, i++, ChatColor.WHITE + "Final Kills: " + ChatColor.GREEN + stat[1]);
        line(sb, side, i++, ChatColor.WHITE + "Beds Broken: " + ChatColor.GREEN + stat[2]);
    }

    private static void line(Scoreboard sb, Objective side, int i, String text) {
        Team t = sb.getTeam("bw_l" + i);
        String pre = text, suf = "";
        if (text.length() > 16) {
            int cut = text.charAt(15) == '\u00A7' ? 15 : 16;
            pre = text.substring(0, cut);
            suf = ChatColor.getLastColors(pre) + text.substring(cut);
            if (suf.length() > 16) suf = suf.substring(0, 16);
        }
        t.setPrefix(pre);
        t.setSuffix(suf);
        side.getScore(entry(i)).setScore(LINES - i);
    }

    // ---------------------------------------------------------------- bots in the tab list
    private static void syncTab(Player p) {
        Set<String> shown = tabShown.get(p.getUniqueId());
        if (shown == null) { shown = new HashSet<String>(); tabShown.put(p.getUniqueId(), shown); }
        PlayerConnection c = ((CraftPlayer) p).getHandle().playerConnection;
        for (TeamBot tb : BotManager.all()) {
            boolean want = Game.state == Game.State.PLAYING && tb.isAlive();
            String n = tb.botName();
            if (want && shown.add(n)) c.sendPacket(tabPacket(tb, true));
            else if (!want && shown.remove(n)) c.sendPacket(tabPacket(tb, false));
        }
    }

    @SuppressWarnings("unchecked")
    private static PacketPlayOutPlayerInfo tabPacket(TeamBot tb, boolean add) {
        try {
            PacketPlayOutPlayerInfo pk = new PacketPlayOutPlayerInfo(add
                    ? PacketPlayOutPlayerInfo.EnumPlayerInfoAction.ADD_PLAYER
                    : PacketPlayOutPlayerInfo.EnumPlayerInfoAction.REMOVE_PLAYER);
            Field b = PacketPlayOutPlayerInfo.class.getDeclaredField("b");
            b.setAccessible(true);
            List<PacketPlayOutPlayerInfo.PlayerInfoData> list = (List<PacketPlayOutPlayerInfo.PlayerInfoData>) b.get(pk);
            UUID id = tb.slot == 1 ? tabId(tb.team) : UUID.nameUUIDFromBytes(tb.botName().getBytes());
            list.add(pk.new PlayerInfoData(new GameProfile(id, tb.botName()), 0, WorldSettings.EnumGamemode.SURVIVAL, null));
            return pk;
        } catch (Exception e) { throw new RuntimeException(e); }
    }
}