package com.mbn.USPBWP;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.*;

/** Flat-ground path finder: plans routes that avoid hills, bumps and island rims. */
public class FlatPath {

    static final double CLIMB = 6.0;    // per block climbed (stairs/slabs only cost 0.5)
    static final double DROP = 0.5;     // per block dropped
    static final double BUMP = 1.5;     // per neighbouring column at a different height
    static final double EDGE = 1.0;     // per neighbouring column with no floor (island rim)
    static final int MARGIN = 12;
    static final int MAX_NODES = 3000;
    static final int SPACING = 3;       // a waypoint every 3 cells

    private static final int[] DX = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DZ = {0, 0, 1, -1, 1, -1, 1, -1};

    private static class N {
        final int x, y, z;
        final double g, f;
        final N parent;
        N(int x, int y, int z, double g, double f, N parent) { this.x = x; this.y = y; this.z = z; this.g = g; this.f = f; this.parent = parent; }
    }

    private static boolean solid(World w, int x, int y, int z) { return w.getBlockAt(x, y, z).getType().isSolid(); }

    private static boolean passable(World w, int x, int y, int z) {
        Material m = w.getBlockAt(x, y, z).getType();
        return !m.isSolid() && m != Material.LAVA && m != Material.STATIONARY_LAVA;
    }

    private static boolean gentle(Material m) {
        return m.name().endsWith("_STAIRS") || m == Material.STEP || m == Material.WOOD_STEP;
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0xFFFFF) << 40) | ((long) (z & 0xFFFFF) << 20) | (y & 0xFFFFF);
    }

    private static class Ctx {
        final World w;
        final HashMap<Long, Integer> floor = new HashMap<Long, Integer>();
        Ctx(World w) { this.w = w; }

        /** Feet height of the walkable cell at (x,z): same level first, then one up, then down to 3. MIN_VALUE = none. */
        int floorY(int x, int z, int ref) {
            long k = key(x, ref, z);
            Integer c = floor.get(k);
            if (c != null) return c;
            int res = Integer.MIN_VALUE;
            int[] order = {ref, ref + 1, ref - 1, ref - 2, ref - 3};
            for (int y : order)
                if (solid(w, x, y - 1, z) && passable(w, x, y, z) && passable(w, x, y + 1, z)) { res = y; break; }
            floor.put(k, res);
            return res;
        }
    }

    /** Waypoints from -> to over the flattest ground, or null (too close / too far / no path). */
    public static List<Location> find(World w, Location from, Location to) {
        int sx = from.getBlockX(), sz = from.getBlockZ(), tx = to.getBlockX(), tz = to.getBlockZ();
        int sy = from.getBlockY(), ty = to.getBlockY();
        double dist = Math.hypot(tx - sx, tz - sz);
        if (dist < 6.0 || dist > 90.0 || Math.abs(sy - ty) > 12) return null;
        int minX = Math.min(sx, tx) - MARGIN, maxX = Math.max(sx, tx) + MARGIN;
        int minZ = Math.min(sz, tz) - MARGIN, maxZ = Math.max(sz, tz) + MARGIN;

        Ctx c = new Ctx(w);
        int startY = c.floorY(sx, sz, sy);
        if (startY == Integer.MIN_VALUE) return null;

        PriorityQueue<N> open = new PriorityQueue<N>(64, (a, b) -> Double.compare(a.f, b.f));
        HashMap<Long, Double> best = new HashMap<Long, Double>();
        open.add(new N(sx, startY, sz, 0, dist, null));
        best.put(key(sx, startY, sz), 0.0);

        N goal = null;
        int expanded = 0;
        while (!open.isEmpty() && expanded++ < MAX_NODES) {
            N cur = open.poll();
            Double bg = best.get(key(cur.x, cur.y, cur.z));
            if (bg != null && cur.g > bg + 1e-9) continue;
            if (Math.abs(cur.x - tx) <= 1 && Math.abs(cur.z - tz) <= 1 && Math.abs(cur.y - ty) <= 2) { goal = cur; break; }

            for (int d = 0; d < 8; d++) {
                int nx = cur.x + DX[d], nz = cur.z + DZ[d];
                if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) continue;
                boolean diag = d >= 4;
                if (diag && (!passable(w, cur.x + DX[d], cur.y, cur.z) || !passable(w, cur.x + DX[d], cur.y + 1, cur.z)
                        || !passable(w, cur.x, cur.y, cur.z + DZ[d]) || !passable(w, cur.x, cur.y + 1, cur.z + DZ[d]))) continue;
                int ny = c.floorY(nx, nz, cur.y);
                if (ny == Integer.MIN_VALUE) continue;
                if (ny > cur.y && !passable(w, cur.x, cur.y + 2, cur.z)) continue;     // no headroom to step up

                double cost = diag ? 1.414 : 1.0;
                if (ny > cur.y) cost += gentle(w.getBlockAt(nx, ny - 1, nz).getType()) ? 0.5 : CLIMB * (ny - cur.y);
                else if (ny < cur.y) cost += DROP * (cur.y - ny);
                int bump = 0, edge = 0;
                for (int k = 0; k < 4; k++) {
                    int fy = c.floorY(nx + DX[k], nz + DZ[k], ny);
                    if (fy == Integer.MIN_VALUE) edge++; else if (fy != ny) bump++;
                }
                cost += bump * BUMP + edge * EDGE;

                double g = cur.g + cost;
                long k = key(nx, ny, nz);
                Double old = best.get(k);
                if (old != null && old <= g) continue;
                best.put(k, g);
                open.add(new N(nx, ny, nz, g, g + Math.hypot(tx - nx, tz - nz), cur));
            }
        }
        if (goal == null) return null;

        ArrayList<N> cells = new ArrayList<N>();
        for (N n = goal; n != null; n = n.parent) cells.add(n);
        Collections.reverse(cells);
        List<Location> out = new ArrayList<Location>();
        for (int i = SPACING; i < cells.size() - 1; i += SPACING) {
            N n = cells.get(i);
            out.add(new Location(w, n.x + 0.5, n.y, n.z + 0.5));
        }
        out.add(to.clone());
        return out;
    }
}