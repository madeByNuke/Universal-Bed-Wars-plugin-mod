package com.mbn.USPBWP;

import org.bukkit.Location;
import org.bukkit.World;
import java.util.ArrayList;
import java.util.List;

public class BedDefense {
    public static List<int[]> layer(String team, int n) {
        Arena.T t = Arena.teams.get(team);
        if (t == null) return new ArrayList<int[]>();
        return new ArrayList<int[]>(n == 1 ? t.l1 : t.l2);
    }

    public static Location standSpot(String team, World w) {
        Arena.T t = Arena.teams.get(team);
        int[] f = Arena.forward(team);
        return new Location(w, (t.bed[0] + t.bed2[0]) / 2.0 + 0.5 + 3.5 * f[0], t.bed[1],
                (t.bed[2] + t.bed2[2]) / 2.0 + 0.5 + 3.5 * f[1]);
    }
}
