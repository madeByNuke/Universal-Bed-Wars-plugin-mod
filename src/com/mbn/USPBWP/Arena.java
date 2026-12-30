package com.mbn.USPBWP;

import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import java.io.File;
import java.util.*;

public class Arena {
    public static class T {
        public int[] iron, bed, bed2, item, upg, chest;
        public List<int[]> l1 = new ArrayList<int[]>(), l2 = new ArrayList<int[]>();
    }
    public static final Map<String, T> teams = new LinkedHashMap<String, T>();
    static final List<int[]> chests = new ArrayList<int[]>();
    static final List<int[]> enderChests = new ArrayList<int[]>();
    private static BitSet original;   // every block of the clean map
    public static boolean isOriginal(int x, int y, int z) {
        return original != null && inside(x, y, z) && original.get(idx(x, y, z));
    }
    private static File blocksFile(World w) { return new File(file(w).getParentFile(), "arena-" + w.getName() + ".blocks"); }
    private static final int R = 200, TOP = 201, W = 401;
    private static final String[][] SIDES = {{"red","blue"}, {"green","yellow"}, {"aqua","white"}, {"pink","gray"}}; // W,N,E,S
    private static final int[][] DIRS = {{1,0,0},{-1,0,0},{0,0,1},{0,0,-1},{0,1,0},{0,-1,0}};

    private static File file(World w) {
        return new File(JavaPlugin.getProvidingPlugin(Arena.class).getDataFolder(), "arena-" + w.getName() + ".yml");
    }

    /** Saved data still matches this map. */
    public static boolean ready(World w) {
        if (teams.isEmpty() || original == null) return false;
        for (T t : teams.values())
            if (t.bed == null || t.l1.isEmpty()
                    || w.getBlockAt(t.iron[0], t.iron[1], t.iron[2]).getType() != Material.IRON_BLOCK) return false;
        return true;
    }
    /** Load only, never scans. */
    public static void ensure(World w) {
        if (ready(w)) return;
        load(w);
        if (!ready(w)) teams.clear();
    }
    /** Used by repair: reuse the save, scan only for a new or changed map. */
    public static boolean prepare(World w) {
        ensure(w);
        return ready(w) || scan(w);
    }

    private static int idx(int x, int y, int z) { return ((x + R) * TOP + y) * W + (z + R); }
    private static boolean inside(int x, int y, int z) { return Math.abs(x) <= R && Math.abs(z) <= R && y > 0 && y < TOP; }
    private static boolean fail(String msg) {
        Bukkit.broadcastMessage("§c[Arena] " + msg);
        return false;
    }

    @SuppressWarnings("deprecation")
    public static boolean scan(World w) {
        byte[] id = new byte[W * TOP * W];
        List<int[]> iron = new ArrayList<int[]>(), lapis = new ArrayList<int[]>(), gold = new ArrayList<int[]>(),
                dia = new ArrayList<int[]>(), em = new ArrayList<int[]>(), beds = new ArrayList<int[]>(), ch = new ArrayList<int[]>();
        List<int[]> ender = new ArrayList<int[]>();
        BitSet orig = new BitSet(W * TOP * W);
        for (int cx = -13; cx <= 12; cx++) for (int cz = -13; cz <= 12; cz++) {
            ChunkSnapshot s = w.getChunkAt(cx, cz).getChunkSnapshot();
            for (int lx = 0; lx < 16; lx++) for (int lz = 0; lz < 16; lz++) for (int y = 1; y < TOP; y++) {
                int x = cx * 16 + lx, z = cz * 16 + lz, b = s.getBlockTypeId(lx, y, lz);
                if (b == 0 || !inside(x, y, z) || BlockTrack.has(x, y, z) || (y < 60 && Math.abs(x) <= 2 && Math.abs(z) <= 2)) continue;
                orig.set(idx(x, y, z));
                id[idx(x, y, z)] = (byte) b;
                int[] p = {x, y, z};
                if (b == 42) iron.add(p);
                else if (b == 22) lapis.add(p);
                else if (b == 41) gold.add(p);
                else if (b == 57) dia.add(p);
                else if (b == 133) em.add(p);
                else if (b == 54 || b == 146) ch.add(p);
                else if (b == 130) ender.add(p);
                else if (b == 26) beds.add(p);
            }
        }
        iron = isolated(iron, id); dia = isolated(dia, id); em = isolated(em, id);
        lapis = isolated(lapis, id); gold = isolated(gold, id);

        // islands = solid blocks separated by air
        short[] isl = new short[id.length];
        short n = 0;
        List<int[]> seeds = new ArrayList<int[]>(dia); seeds.addAll(em); seeds.addAll(iron);
        for (int[] s : seeds) {
            if (isl[idx(s[0], s[1], s[2])] != 0) continue;
            n++;
            ArrayDeque<int[]> q = new ArrayDeque<int[]>();
            q.add(s); isl[idx(s[0], s[1], s[2])] = n;
            while (!q.isEmpty()) {
                int[] c = q.poll();
                for (int[] d : DIRS) {
                    int x = c[0] + d[0], y = c[1] + d[1], z = c[2] + d[2];
                    if (!inside(x, y, z) || id[idx(x, y, z)] == 0 || isl[idx(x, y, z)] != 0) continue;
                    isl[idx(x, y, z)] = n;
                    q.add(new int[]{x, y, z});
                }
            }
        }
        Set<Short> resource = new HashSet<Short>(), seen = new HashSet<Short>();
        for (int[] p : dia) resource.add(isl[idx(p[0], p[1], p[2])]);
        for (int[] p : em) resource.add(isl[idx(p[0], p[1], p[2])]);
        List<int[]> home = new ArrayList<int[]>();
        for (int[] p : iron) {
            short i = isl[idx(p[0], p[1], p[2])];
            if (resource.contains(i)) continue;
            if (!seen.add(i)) return fail("Two iron blocks share an island (or islands are connected).");
            home.add(p);
        }
        if (home.isEmpty()) return fail("No team islands (iron blocks) found.");

        List<int[]> mid = new ArrayList<int[]>(dia); mid.addAll(em);
        if (mid.isEmpty()) mid = home;
        double mx = 0, mz = 0;
        for (int[] p : mid) { mx += p[0]; mz += p[2]; }
        mx /= mid.size(); mz /= mid.size();

        // sort team islands by side, then left to right (seen from the centre)
        List<List<double[]>> sides = new ArrayList<List<double[]>>();
        for (int i = 0; i < 4; i++) sides.add(new ArrayList<double[]>());
        for (int i = 0; i < home.size(); i++) {
            double dx = home.get(i)[0] - mx, dz = home.get(i)[2] - mz;
            boolean we = Math.abs(dx) > Math.abs(dz);
            int side = we ? (dx < 0 ? 0 : 2) : (dz < 0 ? 1 : 3);
            double right = side == 0 ? -dz : side == 1 ? dx : side == 2 ? dz : -dx;
            sides.get(side).add(new double[]{right, i});
        }
        Map<String, T> found = new HashMap<String, T>();
        Map<Short, T> byIsland = new HashMap<Short, T>();
        for (int s = 0; s < 4; s++) {
            List<double[]> l = sides.get(s);
            if (l.size() > 2) return fail("More than 2 team islands on one side.");
            Collections.sort(l, new Comparator<double[]>() {
                public int compare(double[] a, double[] b) { return Double.compare(a[0], b[0]); }
            });
            for (int i = 0; i < l.size(); i++) {
                T t = new T();
                t.iron = home.get((int) l.get(i)[1]);
                found.put(SIDES[s][l.size() == 1 ? (l.get(0)[0] < 0 ? 0 : 1) : i], t);
                byIsland.put(isl[idx(t.iron[0], t.iron[1], t.iron[2])], t);
            }
        }

        // beds: foot + head = one bed
        for (int[] f : beds) {
            int data = w.getBlockAt(f[0], f[1], f[2]).getData();
            T t = byIsland.get(isl[idx(f[0], f[1], f[2])]);
            if (t == null || (data & 8) != 0) continue;
            int d = data & 3;
            int hx = f[0] + (d == 1 ? -1 : d == 3 ? 1 : 0), hz = f[2] + (d == 0 ? 1 : d == 2 ? -1 : 0);
            if (!inside(hx, f[1], hz) || id[idx(hx, f[1], hz)] != 26) continue;
            int[] foot = {f[0], f[1], f[2], data}, head = {hx, f[1], hz, data | 8};
            boolean headOuter = Math.hypot(hx - mx, hz - mz) > Math.hypot(f[0] - mx, f[2] - mz);
            t.bed = headOuter ? head : foot;
            t.bed2 = headOuter ? foot : head;
        }
        for (int[] p : lapis) { T t = byIsland.get(isl[idx(p[0], p[1], p[2])]); if (t != null) t.item = p; }
        for (int[] p : gold) { T t = byIsland.get(isl[idx(p[0], p[1], p[2])]); if (t != null) t.upg = p; }
        for (int[] p : ch) {
            T t = byIsland.get(isl[idx(p[0], p[1], p[2])]);
            if (t != null && (t.chest == null || Math.hypot(p[0] - t.iron[0], p[2] - t.iron[2])
                    < Math.hypot(t.chest[0] - t.iron[0], t.chest[2] - t.iron[2]))) t.chest = p;
        }

        for (Map.Entry<String, T> e : found.entrySet()) {
            T t = e.getValue();
            if (t.bed == null) return fail(e.getKey() + " island has no bed. Scan a fully repaired map.");
            if (t.item == null || t.upg == null) fail(e.getKey() + " is missing lapis or gold.");
            Set<Integer> used = new HashSet<Integer>();
            used.add(idx(t.bed[0], t.bed[1], t.bed[2]));
            used.add(idx(t.bed2[0], t.bed2[1], t.bed2[2]));
            t.l1 = ring(Arrays.asList(t.bed, t.bed2), id, used);
            t.l2 = ring(t.l1, id, used);
        }

        teams.clear();
        for (String k : Game.ORDER) if (found.containsKey(k)) teams.put(k, found.get(k));
        chests.clear(); chests.addAll(ch);
        enderChests.clear(); enderChests.addAll(ender);
        ResourceGens.DIAMONDS = dia.toArray(new int[0][]);
        ResourceGens.EMERALDS = em.toArray(new int[0][]);
        original = orig;
        save(w);
        Bukkit.broadcastMessage("§a[Arena] saved: " + teams.keySet() + ", diamonds " + dia.size() + ", emeralds " + em.size());
        return true;
    }

    /** Air blocks on the sides and top of the given blocks. */
    private static List<int[]> ring(List<int[]> from, byte[] id, Set<Integer> used) {
        List<int[]> out = new ArrayList<int[]>();
        for (int[] c : from)
            for (int i = 0; i < 5; i++) {
                int x = c[0] + DIRS[i][0], y = c[1] + DIRS[i][1], z = c[2] + DIRS[i][2];
                if (inside(x, y, z) && id[idx(x, y, z)] == 0 && used.add(idx(x, y, z))) out.add(new int[]{x, y, z});
            }
        Collections.sort(out, new Comparator<int[]>() {
            public int compare(int[] a, int[] b) { return a[1] - b[1]; }
        });
        return out;
    }

    /** Keeps only blocks with no block of the same kind within 2 blocks. */
    private static List<int[]> isolated(List<int[]> in, byte[] id) {
        List<int[]> out = new ArrayList<int[]>();
        for (int[] p : in) {
            byte kind = id[idx(p[0], p[1], p[2])];
            boolean alone = true;
            for (int dx = -2; dx <= 2 && alone; dx++)
                for (int dy = -2; dy <= 2 && alone; dy++)
                    for (int dz = -2; dz <= 2 && alone; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        int x = p[0] + dx, y = p[1] + dy, z = p[2] + dz;
                        if (inside(x, y, z) && id[idx(x, y, z)] == kind) alone = false;
                    }
            if (alone) out.add(p);
        }
        return out;
    }

    /** Lowest standing level among the generators. */
    public static int floorY() {
        if (teams.isEmpty()) return 114;
        int y = 255;
        for (T t : teams.values()) y = Math.min(y, t.iron[1] + 1);
        for (int[] p : ResourceGens.DIAMONDS) y = Math.min(y, p[1] + 1);
        for (int[] p : ResourceGens.EMERALDS) y = Math.min(y, p[1] + 1);
        return y;
    }

    public static int[] forward(String key) {
        T t = teams.get(key);
        double dx = (t.bed[0] + t.bed2[0]) / 2.0 - t.iron[0], dz = (t.bed[2] + t.bed2[2]) / 2.0 - t.iron[2];
        return Math.abs(dx) > Math.abs(dz) ? new int[]{dx > 0 ? 1 : -1, 0} : new int[]{0, dz > 0 ? 1 : -1};
    }
    public static Location spawn(String key, World w) {
        T t = teams.get(key);
        if (t == null) return null;
        int[] f = forward(key);
        float yaw = f[0] == 1 ? -90f : f[0] == -1 ? 90f : f[1] == 1 ? 0f : 180f;
        Location l = new Location(w, t.iron[0] + 4 * f[0] + 0.5, t.iron[1] + 2, t.iron[2] + 4 * f[1] + 0.5, yaw, 0f);
        if (w != null)
            while (l.getY() < 250 && (l.getBlock().getType().isSolid() || l.getBlock().getRelative(0, 1, 0).getType().isSolid()))
                l.add(0, 1, 0);
        return l;
    }
    private static Location shop(String key, int[] m, World w) {
        Location s = spawn(key, w);
        if (m == null) return s;
        Location l = new Location(w, m[0] + 0.5, m[1] + 2, m[2] + 0.5);
        l.setYaw((float) Math.toDegrees(Math.atan2(-(s.getX() - l.getX()), s.getZ() - l.getZ())));
        return l;
    }
    public static Location itemShop(String key, World w) { T t = teams.get(key); return t == null ? null : shop(key, t.item, w); }
    public static Location upgradeShop(String key, World w) { T t = teams.get(key); return t == null ? null : shop(key, t.upg, w); }

    @SuppressWarnings("deprecation")
    public static void restoreBeds(World w) {
        for (T t : teams.values())
            for (int[] b : new int[][]{t.bed, t.bed2})
                w.getBlockAt(b[0], b[1], b[2]).setTypeIdAndData(26, (byte) b[3], false);
    }

    private static void save(World w) {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<String, T> e : teams.entrySet()) {
            T t = e.getValue();
            String k = "teams." + e.getKey() + ".";
            y.set(k + "iron", str(t.iron)); y.set(k + "bed", str(t.bed)); y.set(k + "bed2", str(t.bed2));
            y.set(k + "item", str(t.item)); y.set(k + "upg", str(t.upg)); y.set(k + "chest", str(t.chest));
            y.set(k + "l1", strs(t.l1)); y.set(k + "l2", strs(t.l2));
        }
        y.set("diamonds", strs(Arrays.asList(ResourceGens.DIAMONDS)));
        y.set("emeralds", strs(Arrays.asList(ResourceGens.EMERALDS)));
        y.set("chests", strs(chests));
        y.set("enderChests", strs(enderChests));
        try { y.save(file(w)); } catch (Exception ex) { ex.printStackTrace(); }
        try { java.nio.file.Files.write(blocksFile(w).toPath(), original.toByteArray()); }
        catch (Exception ex) { ex.printStackTrace(); }
    }
    private static void load(World w) {
        teams.clear();
        original = null;
        try { original = BitSet.valueOf(java.nio.file.Files.readAllBytes(blocksFile(w).toPath())); }
        catch (Exception ignored) { }
        if (!file(w).exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file(w));
        for (String n : Game.ORDER) {
            String k = "teams." + n + ".";
            if (y.getString(k + "iron") == null) continue;
            T t = new T();
            t.iron = arr(y.getString(k + "iron")); t.bed = arr(y.getString(k + "bed")); t.bed2 = arr(y.getString(k + "bed2"));
            t.item = arr(y.getString(k + "item")); t.upg = arr(y.getString(k + "upg")); t.chest = arr(y.getString(k + "chest"));
            t.l1 = list(y.getStringList(k + "l1")); t.l2 = list(y.getStringList(k + "l2"));
            teams.put(n, t);
        }
        ResourceGens.DIAMONDS = list(y.getStringList("diamonds")).toArray(new int[0][]);
        ResourceGens.EMERALDS = list(y.getStringList("emeralds")).toArray(new int[0][]);
        chests.clear(); chests.addAll(list(y.getStringList("chests")));
        enderChests.clear(); enderChests.addAll(list(y.getStringList("enderChests")));
    }
    private static String str(int[] a) {
        if (a == null) return null;
        StringBuilder s = new StringBuilder();
        for (int v : a) s.append(s.length() == 0 ? "" : ",").append(v);
        return s.toString();
    }
    private static int[] arr(String s) {
        if (s == null) return null;
        String[] p = s.split(",");
        int[] a = new int[p.length];
        for (int i = 0; i < p.length; i++) a[i] = Integer.parseInt(p[i]);
        return a;
    }
    private static List<String> strs(List<int[]> l) { List<String> o = new ArrayList<String>(); for (int[] a : l) o.add(str(a)); return o; }
    private static List<int[]> list(List<String> l) { List<int[]> o = new ArrayList<int[]>(); for (String s : l) o.add(arr(s)); return o; }
}