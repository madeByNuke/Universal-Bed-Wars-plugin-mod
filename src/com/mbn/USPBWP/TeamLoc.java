package com.mbn.USPBWP;

import org.bukkit.Location;
import org.bukkit.World;
import java.util.Set;

public class TeamLoc {
    public static Set<String> keys() { return Arena.teams.keySet(); }
    public static Location spawn(String key, World w) { return Arena.spawn(key.toLowerCase(), w); }
    public static Float yaw(String key) {
        Location l = Arena.spawn(key.toLowerCase(), null);
        return l == null ? null : l.getYaw();
    }
    public static Location gen(String key, World w) {
        Arena.T t = Arena.teams.get(key.toLowerCase());
        return t == null ? null : new Location(w, t.iron[0] + 0.5, t.iron[1] + 1.2, t.iron[2] + 0.5);
    }
}