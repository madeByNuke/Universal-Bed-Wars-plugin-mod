package com.mbn.USPBWP;

import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;
import java.util.*;

public class PlacedScan {
    private static final int[][] SIDE = {{1,0},{-1,0},{0,1},{0,-1}};

    private static boolean solid(World w, int x, int y, int z) { return w.getBlockAt(x, y, z).getType().isSolid(); }
    private static boolean arena(World w, int x, int y, int z) { return solid(w, x, y, z) && !BlockTrack.has(x, y, z); }
    private static boolean walkable(World w, int x, int y, int z) {
        if (!BlockTrack.has(x, y, z) || !solid(w, x, y, z) || solid(w, x, y + 1, z) || solid(w, x, y + 2, z)) return false;
        for (int k = 1; k <= 6; k++) if (arena(w, x, y - k, z)) return false;   // bed defenses aren't bridges
        return true;
    }

    private static class N {
        final int x, y, z; final N parent; final double entry, cost;
        N(int x, int y, int z, N parent, double entry, double cost) {
            this.x = x; this.y = y; this.z = z; this.parent = parent; this.entry = entry; this.cost = cost;
        }
    }

    /** Corner points along placed blocks that cut the bridging needed to reach dest. Empty = none useful. */
    public static List<Location> route(Location from, Location dest) {
        World w = from.getWorld();
        int fx = from.getBlockX(), fy = from.getBlockY(), fz = from.getBlockZ();
        double direct = Math.hypot(dest.getX() - from.getX(), dest.getZ() - from.getZ());
        PriorityQueue<N> q = new PriorityQueue<N>(64, new Comparator<N>() {
            public int compare(N a, N b) { return Double.compare(a.cost, b.cost); }
        });
        for (int x = fx - 10; x <= fx + 10; x++)
            for (int z = fz - 10; z <= fz + 10; z++) {
                double d = Math.hypot(x + 0.5 - from.getX(), z + 0.5 - from.getZ());
                if (d > 10) continue;
                for (int y = fy; y >= fy - 5; y--)
                    if (walkable(w, x, y, z)) { q.add(new N(x, y, z, null, d, d)); break; }
            }
        Set<Long> seen = new HashSet<Long>();
        N best = null;
        double bestScore = direct - 3;
        while (!q.isEmpty() && seen.size() < 1500) {
            N c = q.poll();
            if (!seen.add(BlockTrack.key(c.x, c.y, c.z))) continue;
            double score = c.entry + Math.hypot(dest.getX() - c.x - 0.5, dest.getZ() - c.z - 0.5);
            if (score < bestScore) { bestScore = score; best = c; }
            for (int[] s : SIDE)
                for (int dy = -1; dy <= 1; dy++) {
                    int x = c.x + s[0], y = c.y + dy, z = c.z + s[1];
                    if (!seen.contains(BlockTrack.key(x, y, z)) && walkable(w, x, y, z))
                        q.add(new N(x, y, z, c, c.entry, c.cost + 0.01));
                }
        }
        List<N> path = new ArrayList<N>();
        for (N n = best; n != null; n = n.parent) path.add(n);
        Collections.reverse(path);
        List<Location> out = new ArrayList<Location>();
        for (int i = 0; i < path.size(); i++) {
            N n = path.get(i);
            boolean corner = i == 0 || i == path.size() - 1
                    || n.x - path.get(i - 1).x != path.get(i + 1).x - n.x
                    || n.z - path.get(i - 1).z != path.get(i + 1).z - n.z;
            if (corner && Math.hypot(n.x + 0.5 - from.getX(), n.z + 0.5 - from.getZ()) > 0.8)
                out.add(new Location(w, n.x + 0.5, n.y + 1, n.z + 0.5));
        }
        return out;
    }

    /** If l is elevated 2+ blocks above island ground, the spot to drop to; otherwise null. */
    public static Location ground(Location l) {
        World w = l.getWorld();
        int x = l.getBlockX(), y = l.getBlockY(), z = l.getBlockZ();
        for (int d = 1; d <= 10; d++) {
            if (!arena(w, x, y - d, z)) continue;
            int g = y - d + 1;
            if (d < 3 || solid(w, x, g, z) || solid(w, x, g + 1, z)) return null;
            return new Location(w, x + 0.5, g, z + 0.5, l.getYaw(), 0f);
        }
        return null;
    }

    // ---------------- live thermal view ----------------
    private static final Map<UUID, BukkitRunnable> tasks = new HashMap<UUID, BukkitRunnable>();
    private static final Map<UUID, Map<Location, Byte>> shown = new HashMap<UUID, Map<Location, Byte>>();

    public static void start(main plugin, final Player p) {
        stop(p);
        final UUID id = p.getUniqueId();
        shown.put(id, new HashMap<Location, Byte>());
        BukkitRunnable r = new BukkitRunnable() {
            @SuppressWarnings("deprecation")
            public void run() {
                if (!p.isOnline()) { tasks.remove(id); shown.remove(id); cancel(); return; }
                Map<Location, Byte> old = shown.get(id), now = heat(p.getWorld());
                for (Map.Entry<Location, Byte> e : now.entrySet())
                    p.sendBlockChange(e.getKey(), Material.WOOL, e.getValue());
                for (Location l : old.keySet())
                    if (!now.containsKey(l)) p.sendBlockChange(l, l.getBlock().getType(), l.getBlock().getData());
                shown.put(id, now);
            }
        };
        tasks.put(id, r);
        r.runTaskTimer(plugin, 1L, 20L);
    }

    @SuppressWarnings("deprecation")
    public static void stop(Player p) {
        BukkitRunnable r = tasks.remove(p.getUniqueId());
        if (r != null) r.cancel();
        Map<Location, Byte> old = shown.remove(p.getUniqueId());
        if (old != null)
            for (Location l : old.keySet()) p.sendBlockChange(l, l.getBlock().getType(), l.getBlock().getData());
    }

    private static Map<Location, Byte> heat(World w) {
        Set<Long> left = new HashSet<Long>();
        for (long k : BlockTrack.snapshot())
            if (solid(w, BlockTrack.kx(k), BlockTrack.ky(k), BlockTrack.kz(k))) left.add(k);
        Map<Location, Byte> out = new HashMap<Location, Byte>();
        while (!left.isEmpty()) {
            Set<Long> comp = new HashSet<Long>();
            ArrayDeque<Long> q = new ArrayDeque<Long>();
            long first = left.iterator().next();
            left.remove(first); q.add(first);
            while (!q.isEmpty()) {
                long k = q.poll();
                comp.add(k);
                for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
                    long n = BlockTrack.key(BlockTrack.kx(k) + dx, BlockTrack.ky(k) + dy, BlockTrack.kz(k) + dz);
                    if (left.remove(n)) q.add(n);
                }
            }
            Map<Long, Integer> dist = new HashMap<Long, Integer>();
            int best = 999;
            for (long k : comp) {
                int d = distance(w, BlockTrack.kx(k), BlockTrack.ky(k), BlockTrack.kz(k), comp);
                dist.put(k, d);
                best = Math.min(best, d);
            }
            for (long k : comp) {
                int d = dist.get(k), over = d - best;
                int color = d == 999 ? 11 : over == 0 ? 14 : over <= 2 ? 1 : over <= 5 ? 4 : over <= 10 ? 5 : 3;
                out.put(new Location(w, BlockTrack.kx(k), BlockTrack.ky(k), BlockTrack.kz(k)), (byte) color);
            }
        }
        return out;
    }

    /** Gap from this edge block to an island or another bridge. 0 = touching or above an island, 999 = nothing. */
    private static int distance(World w, int x, int y, int z, Set<Long> own) {
        for (int k = 1; k <= 6; k++) if (arena(w, x, y - k, z)) return 0;
        int best = 999;
        for (int[] s : SIDE) {
            if (arena(w, x + s[0], y, z + s[1])) return 0;
            ray:
            for (int k = 1; k <= 40 && k - 1 < best; k++)
                for (int dy = 0; dy >= -4; dy--) {
                    int nx = x + s[0] * k, nz = z + s[1] * k;
                    if (!solid(w, nx, y + dy, nz)) continue;
                    if (!own.contains(BlockTrack.key(nx, y + dy, nz))) best = k - 1;
                    break ray;
                }
        }
        return best;
    }
}