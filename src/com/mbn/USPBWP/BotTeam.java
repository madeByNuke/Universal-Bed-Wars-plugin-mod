package com.mbn.USPBWP;

import org.bukkit.ChatColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.World;

public enum BotTeam {
    BLUE  ("Blue",   ChatColor.BLUE,         Color.BLUE,    11, -94, -40, -90f),
    RED   ("Red",    ChatColor.RED,          Color.RED,     14, -94,  40, -90f),
    GREEN ("Green",  ChatColor.GREEN,        Color.GREEN,    5, -40, -94,   0f),
    YELLOW("Yellow", ChatColor.YELLOW,       Color.YELLOW,   4,  40, -94,   0f),
    AQUA  ("Aqua",   ChatColor.AQUA,         Color.AQUA,     3,  94, -40,  90f),
    WHITE ("White",  ChatColor.WHITE,        Color.WHITE,    0,  94,  40,  90f),
    PINK  ("Pink",   ChatColor.LIGHT_PURPLE, Color.FUCHSIA,  6,  40,  94, 180f),
    GRAY  ("Gray",   ChatColor.GRAY,         Color.GRAY,     7, -40,  94, 180f);

    public final String key, display;
    public final ChatColor chat;
    public final Color color;
    public final byte wool;
    private final double x, z;
    private final float yaw;

    BotTeam(String display, ChatColor chat, Color color, int wool, double x, double z, float yaw) {
        this.key = name().toLowerCase();
        this.display = display; this.chat = chat; this.color = color;
        this.wool = (byte) wool; this.x = x; this.z = z; this.yaw = yaw;
    }

    public Location spawn(World w) {
        Location l = Arena.spawn(key, w);
        return l != null ? l : new Location(w, 0.5, 186, 0.5);
    }
    public String botName() { return display + "_Bot"; }

    public static BotTeam of(String key) {
        if (key == null) return null;
        for (BotTeam t : values()) if (t.key.equalsIgnoreCase(key)) return t;
        return null;
    }
}