package com.mbn.USPBWP;

import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Location;
import org.bukkit.World;

import java.util.*;

public class AutoBridge {

    // ---- settings ----
    static final boolean ALLOW_DIAGONAL = false;   // diagonal lanes made bots build L-shaped squares in the air
    static final int MIN_ISLAND = 25;
    static final double MIN_FRACTION = 0.004;      // island must be this fraction of the biggest island
    static final int BAND = 3;                     // bridge ends must be within this of a walking level
    static final int REACH_Y = 14;
    static final int MAX_DY = 6;                   // max height difference between bridge ends
    static final int MAXLEN = 70;                  // longest bridge considered
    static final int LANE = 4;
    static final int PER_PAIR = 1;                 // bridges kept per island pair
    static final double MIN_FLAT_RATIO = 0.12;     // flat patch must be at least this share of the island's biggest (green or better)
    static final double CLOSE_RATIO = 2.5;         // only bridge islands within this many times an island's nearest neighbour
    static final int SPACING = 10;                 // min distance between two kept bridges of a pair
    static final int WALK_NEIGHBOURS = 5;
    static final double KEEP_RATIO = 1.6;
    static final int MAX_DROP = 1;     // bots never bridge down more than this
    static final int[] DX = {1, -1, 0, 0, 1, 1, -1, -1};
    static final int[] DZ = {0, 0, 1, -1, 1, -1, 1, -1};
    static final int INSET = 6;                    // bridge ends may sit this far behind the island rim, on a flat strip

    static class Def { String za, zb; int ax, ay, az, ex, ey, ez; boolean fwd, back; }

    static class Isl {
        int id, count, n;
        boolean valid;
        String zone;
        double minLen = Double.MAX_VALUE;
        int[] pts = new int[0];
        HashSet<Integer> good = new HashSet<Integer>();                    // flat levels (y) of this island
        HashMap<Integer, Double> levelRatio = new HashMap<Integer, Double>();
        HashMap<Long, Float> cellQ = new HashMap<Long, Float>();      // flat cell -> patch size / biggest patch (the thermal value)
        HashMap<Long, Byte> cellSq = new HashMap<Long, Byte>();       // flat cell -> side of the biggest clear square it sits in (max 4)
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        void add(int x, int z) {
            count++;
            if (x < minX) minX = x; if (x > maxX) maxX = x;
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z;
        }
        void addPt(int x, int y, int z) {
            if (n + 3 > pts.length) pts = Arrays.copyOf(pts, Math.max(192, pts.length * 2));
            pts[n++] = x; pts[n++] = y; pts[n++] = z;
        }
    }

    static class Lnk { int a, b, ax, ay, az, ex, ey, ez, type, sa, sb; boolean diag, strict; double len, qa, qb; }

    private static long flatKey(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    private static List<Def> cache = null;
    private static String cacheWorld = null;

    // ---- data of the last scan, used by /scan ----
    static List<Isl> viewIslands = new ArrayList<Isl>();
    static Map<Integer, Isl> viewById = new HashMap<Integer, Isl>();
    static List<Lnk> viewAll = new ArrayList<Lnk>(), viewPicked = new ArrayList<Lnk>();
    static int gx1, gz1, gsz;
    static int[] gOwn;
    static double[] gHeat;
    static World viewWorld;

    /** Call before initGraph when the map is clean to force a fresh scan. */
    public static void clearCache() { cache = null; }

    /** Called from BlueNavigator.initGraph after the shop/gen nodes exist. */
    public static void install(World w) {
        if (BlueNavigator.shops.isEmpty()) return;
        if (cache == null || !w.getName().equals(cacheWorld)) {
            long t0 = System.currentTimeMillis();
            List<Def> d = scanDefs(w);
            Bukkit.getLogger().info("[AutoBridge] scan took " + (System.currentTimeMillis() - t0) + "ms, bridges kept: " + d.size());
            if (d.isEmpty()) { Bukkit.getLogger().warning("[AutoBridge] no bridges found!"); return; }
            cache = d;
            cacheWorld = w.getName();
        }
        int k = 0;
        for (Def d : cache) {
            Location a = new Location(w, d.ax + 0.5, d.ay + 1, d.az + 0.5);
            Location b = new Location(w, d.ex + 0.5, d.ey + 1, d.ez + 0.5);
            BlueNavigator.Node na = BlueNavigator.createNode("ab" + k + "_s", a, d.za);
            BlueNavigator.Node nb = BlueNavigator.createNode("ab" + k + "_e", b, d.zb);
            k++;
            double dx = a.getX() - b.getX(), dy = a.getY() - b.getY(), dz = a.getZ() - b.getZ();
            double wgt = Math.max(Math.sqrt(dx * dx + dy * dy + dz * dz) * 2.5, 0.05);
            double downFwd = Math.max(0, d.ay - d.ey), downBack = Math.max(0, d.ey - d.ay);      // going down costs a bit more, but is allowed
            na.edges.add(new BlueNavigator.Edge(nb, wgt * (1 + 0.4 * downFwd), true, BridgeBot.neededBlocks(a, b)));
            nb.edges.add(new BlueNavigator.Edge(na, wgt * (1 + 0.4 * downBack), true, BridgeBot.neededBlocks(b, a)));
            Bukkit.getLogger().info("[AutoBridge] bridge " + d.za + " <-> " + d.zb + "  y " + d.ay + " -> " + d.ey
                    + "  (" + d.ax + "," + d.az + ") -> (" + d.ex + "," + d.ez + ")");
        }
        linkZones();
        for (String t0 : BlueNavigator.TEAMS) {            // can a bot reach every island from here?
            List<BlueNavigator.Node> zl = BlueNavigator.zones.get(t0);
            if (zl == null || zl.isEmpty()) break;
            BlueNavigator.PathResult pr = BlueNavigator.dijkstra(zl.get(0));
            StringBuilder miss = new StringBuilder();
            for (Map.Entry<String, List<BlueNavigator.Node>> en : BlueNavigator.zones.entrySet()) {
                if (en.getKey().startsWith("gen:")) continue;
                boolean ok = false;
                for (BlueNavigator.Node nn : en.getValue()) if (pr.isReachable(nn)) { ok = true; break; }
                if (!ok) miss.append(" ").append(en.getKey());
            }
            Bukkit.getLogger().info(miss.length() == 0 ? "[AutoBridge] connectivity OK: every island reachable from " + t0
                    : "[AutoBridge] NOT REACHABLE from " + t0 + ":" + miss);
            break;
        }
        StringBuilder sb = new StringBuilder("[AutoBridge] zones:");
        for (Map.Entry<String, List<BlueNavigator.Node>> en : BlueNavigator.zones.entrySet())
            if (!en.getKey().startsWith("gen:")) sb.append(" ").append(en.getKey()).append("=").append(en.getValue().size());
        Bukkit.getLogger().info(sb.toString());
        for (int i = 1; i <= 4; i++)
            if (BlueNavigator.zones.get("diamond" + i) == null) Bukkit.getLogger().warning("[AutoBridge] zone diamond" + i + " not found!");
        if (BlueNavigator.zones.get("middle") == null) Bukkit.getLogger().warning("[AutoBridge] zone middle not found!");
    }

    // ---------- walk edges ----------

    private static int find(int[] c, int i) { while (c[i] != i) { c[i] = c[c[i]]; i = c[i]; } return i; }

    private static void linkZones() {
        for (Map.Entry<String, List<BlueNavigator.Node>> en : BlueNavigator.zones.entrySet()) {
            if (en.getKey().startsWith("gen:")) continue;
            final List<BlueNavigator.Node> L = en.getValue();
            int n = L.size();
            int[] comp = new int[n];
            for (int i = 0; i < n; i++) comp[i] = i;
            for (int i = 0; i < n; i++) {
                final BlueNavigator.Node a = L.get(i);
                Integer[] order = new Integer[n];
                for (int j = 0; j < n; j++) order[j] = j;
                Arrays.sort(order, (p, q) -> Double.compare(a.loc.distanceSquared(L.get(p).loc), a.loc.distanceSquared(L.get(q).loc)));
                int linked = 0;
                for (int j : order) {
                    if (j == i) continue;
                    if (BridgeBot.voidGap(a.loc, L.get(j).loc) <= 1) {
                        BlueNavigator.connectWalk(a, L.get(j));
                        comp[find(comp, i)] = find(comp, j);
                        if (++linked >= WALK_NEIGHBOURS) break;
                    }
                }
            }
            while (true) {   // join separate pieces through their closest pair
                double best = Double.MAX_VALUE;
                int bi = -1, bj = -1;
                for (int i = 0; i < n; i++)
                    for (int j = i + 1; j < n; j++) {
                        if (find(comp, i) == find(comp, j)) continue;
                        double d = L.get(i).loc.distanceSquared(L.get(j).loc);
                        if (d < best) { best = d; bi = i; bj = j; }
                    }
                if (bi < 0) break;
                BlueNavigator.connectWalk(L.get(bi), L.get(bj));
                comp[find(comp, bi)] = find(comp, bj);
            }
        }
    }

    // ---------- scanning ----------

    private static boolean solidId(int id) { return id != 0 && !(id >= 8 && id <= 11) && id != 166; }

    private static boolean inside(Isl a, Isl b) {
        return b.minX >= a.minX && b.maxX <= a.maxX && b.minZ >= a.minZ && b.maxZ <= a.maxZ;
    }

    private static Isl claim(List<Isl> all, int[] p, String zone) {
        Isl best = null; double bd = 12;
        for (Isl i : all) {
            if (!i.valid || i.zone != null) continue;
            double d = Math.hypot(Math.max(Math.max(i.minX - p[0], 0), p[0] - i.maxX),
                    Math.max(Math.max(i.minZ - p[2], 0), p[2] - i.maxZ));
            if (d < bd) { bd = d; best = i; }
        }
        if (best != null) best.zone = zone;
        return best;
    }

    private static void assignZones(List<Isl> all) {
        for (Map.Entry<String, Arena.T> e : Arena.teams.entrySet()) claim(all, e.getValue().iron, e.getKey());
        Isl mid = null;
        for (int[] g : ResourceGens.emeralds()) if (mid == null) mid = claim(all, g, "middle");
        if (mid == null) {
            for (Isl i : all) if (i.valid && i.zone == null && (mid == null || i.count > mid.count)) mid = i;
            if (mid != null) mid.zone = "middle";
        }
        int[][] dg = ResourceGens.diamonds();
        for (int k = 0; k < dg.length; k++) claim(all, dg[k], "diamond" + (k + 1));
        int extra = 0;
        for (Isl i : all) if (i.valid && i.zone == null) i.zone = "extra" + (++extra);
    }

    private static boolean isTeamZone(String z) {
        for (String t : BlueNavigator.TEAMS) if (t.equals(z)) return true;
        return false;
    }

    private static double cx(Isl i) { return (i.minX + i.maxX) / 2.0; }
    private static double cz(Isl i) { return (i.minZ + i.maxZ) / 2.0; }
    private static double dist(Isl a, Isl b) { return Math.hypot(cx(a) - cx(b), cz(a) - cz(b)); }
    private static long pk(Isl a, Isl b) { return (long) Math.min(a.id, b.id) * 100000L + Math.max(a.id, b.id); }

    /** The ideal graph: diamond<->middle, each diamond<->its 2 nearest teams, team<->nearest team on a straight side. */
    private static Set<Long> allowedPairs(List<Isl> all) {
        List<Isl> teams = new ArrayList<Isl>(), diamonds = new ArrayList<Isl>();
        Isl mid = null;
        for (Isl i : all) {
            if (!i.valid || i.zone == null) continue;
            if (i.zone.equals("middle")) mid = i;
            else if (i.zone.startsWith("diamond")) diamonds.add(i);
            else if (isTeamZone(i.zone)) teams.add(i);
        }
        Set<Long> ok = new HashSet<Long>();
        for (final Isl d : diamonds) {
            if (mid != null) ok.add(pk(d, mid));
            List<Isl> sorted = new ArrayList<Isl>(teams);
            Collections.sort(sorted, (u, v) -> Double.compare(dist(u, d), dist(v, d)));
            for (int i = 0; i < Math.min(2, sorted.size()); i++) ok.add(pk(d, sorted.get(i)));
        }
        for (Isl t : teams) {
            Isl best = null;
            double bd = Double.MAX_VALUE;
            for (Isl u : teams) {
                if (u == t) continue;
                double dx = Math.abs(cx(u) - cx(t)), dz = Math.abs(cz(u) - cz(t));
                if (!(dx <= 0.35 * dz || dz <= 0.35 * dx)) continue;          // not on a straight side
                double dd = Math.hypot(dx, dz);
                if (dd < bd) { bd = dd; best = u; }
            }
            if (best != null) ok.add(pk(t, best));
        }
        for (final Isl e : all) {
            if (!e.valid || e.zone == null || !e.zone.startsWith("extra")) continue;
            List<Isl> near = new ArrayList<Isl>();
            for (Isl u : all) if (u != e && u.valid && u.zone != null) near.add(u);
            Collections.sort(near, (u, v) -> Double.compare(dist(u, e), dist(v, e)));
            for (int i = 0; i < Math.min(4, near.size()); i++) ok.add(pk(e, near.get(i)));
        }
        return ok;
    }

    private static void addDef(List<Def> defs, Lnk l, String za, String zb) {
        Def d = new Def();
        d.za = za; d.zb = zb;
        d.ax = l.ax; d.ay = l.ay; d.az = l.az; d.ex = l.ex; d.ey = l.ey; d.ez = l.ez;
        d.fwd = true; d.back = true;       // always two-way: the graph can never end up one-way and cut islands off
        defs.add(d);
    }

    /** Best lane for a pair: flat + clear square at both ends (diamond / middle ends on red), else the closest lane. */
    private static Lnk pickLane(List<Lnk> strictList, List<Lnk> weakList, String za, String zb) {
        boolean bigA = za.equals("middle") || za.startsWith("diamond"), bigB = zb.equals("middle") || zb.startsWith("diamond");
        double[][] tiers = {{0.80, 4}, {0.55, 4}, {0.30, 4}, {MIN_FLAT_RATIO, 4}, {MIN_FLAT_RATIO, 3}};
        List<Lnk> li = new ArrayList<Lnk>();
        if (strictList != null)
            for (double[] t : tiers) {
                for (Lnk l : strictList) {
                    double needA = bigA ? t[0] : MIN_FLAT_RATIO, needB = bigB ? t[0] : MIN_FLAT_RATIO;
                    if (l.qa >= needA && l.qb >= needB && l.sa >= t[1] && l.sb >= t[1]) li.add(l);
                }
                if (!li.isEmpty()) break;
            }
        if (li.isEmpty() && weakList != null) {
            Bukkit.getLogger().warning("[AutoBridge] no flat lane between " + za + " and " + zb + ": using the closest lane instead");
            li.addAll(weakList);
        }
        if (li.isEmpty()) return null;
        Collections.sort(li, (la, lb) -> Double.compare(la.len, lb.len));
        double shortest = li.get(0).len, sx2 = 0, sz2 = 0;
        List<Lnk> near = new ArrayList<Lnk>();
        for (Lnk l : li)
            if (l.len <= shortest + 2) { near.add(l); sx2 += (l.ax + l.ex) / 2.0; sz2 += (l.az + l.ez) / 2.0; }
        final double mx2 = sx2 / near.size(), mz2 = sz2 / near.size();
        Collections.sort(near, (la, lb) -> Double.compare(
                Math.hypot((la.ax + la.ex) / 2.0 - mx2, (la.az + la.ez) / 2.0 - mz2),
                Math.hypot((lb.ax + lb.ex) / 2.0 - mx2, (lb.az + lb.ez) / 2.0 - mz2)));        // most central lane first
        return near.get(0);
    }

    /** First flat cell (clear square, near walking height) walking inward from the rim column; {x, y, z, ratio, square} or null. */
    private static double[] flatEnd(Isl isl, int[] own, int[] surfY, int[] ld, int sx, int sz,
                                    int x, int z, int dx, int dz, int refY, int x1, int z1) {
        for (int i = 0; i <= INSET; i++) {
            int cx = x + dx * i, cz = z + dz * i;
            if (cx < 0 || cz < 0 || cx >= sx || cz >= sz || own[cx * sz + cz] != isl.id) return null;
            int y = surfY[cx * sz + cz];
            if (Math.abs(y - refY) > 3 || ld[y] > BAND) continue;
            long k = flatKey(cx + x1, y, cz + z1);
            Float q = isl.cellQ.get(k);
            Byte s = isl.cellSq.get(k);
            if (q != null && s != null && q >= MIN_FLAT_RATIO && s >= 3) return new double[]{cx + x1, y, cz + z1, q, s};
        }
        return null;
    }

    private static List<Def> scanDefs(World world) {
        double sumX = 0, sumZ = 0;
        for (Location s : BlueNavigator.shops.values()) { sumX += s.getX(); sumZ += s.getZ(); }
        int n = BlueNavigator.shops.size();
        int mx = (int) (sumX / n), mz = (int) (sumZ / n), r = 0;
        for (Location s : BlueNavigator.shops.values())
            r = Math.max(r, (int) Math.max(Math.abs(s.getX() - mx), Math.abs(s.getZ() - mz)));
        r = Math.min(300, r + 80);
        int x1 = mx - r, x2 = mx + r, z1 = mz - r, z2 = mz + r;

        int cxA = x1 >> 4, cxB = x2 >> 4, czA = z1 >> 4, czB = z2 >> 4;
        ChunkSnapshot[][] snaps = new ChunkSnapshot[cxB - cxA + 1][czB - czA + 1];
        int minY = 256, maxY = -1;
        for (int cx = cxA; cx <= cxB; cx++)
            for (int cz = czA; cz <= czB; cz++) {
                ChunkSnapshot s = world.getChunkAt(cx, cz).getChunkSnapshot();
                snaps[cx - cxA][cz - czA] = s;
                for (int sec = 0; sec < 16; sec++) {
                    if (s.isSectionEmpty(sec)) continue;
                    for (int y = sec * 16; y < sec * 16 + 16; y++)
                        for (int lx = 0; lx < 16; lx++)
                            for (int lz = 0; lz < 16; lz++)
                                if (solidId(s.getBlockTypeId(lx, y, lz))) { if (y < minY) minY = y; if (y > maxY) maxY = y; }
                }
            }
        if (maxY < 0) return new ArrayList<Def>();

        int y1 = minY, y2 = maxY;
        int sx = x2 - x1 + 1, sy = y2 - y1 + 1, sz = z2 - z1 + 1;
        boolean[] copy = new boolean[sx * sy * sz];
        int[] markers = new int[256];
        for (int cx = cxA; cx <= cxB; cx++)
            for (int cz = czA; cz <= czB; cz++) {
                ChunkSnapshot s = snaps[cx - cxA][cz - czA];
                for (int lx = 0; lx < 16; lx++) {
                    int wx = (cx << 4) + lx;
                    if (wx < x1 || wx > x2) continue;
                    for (int lz = 0; lz < 16; lz++) {
                        int wz = (cz << 4) + lz;
                        if (wz < z1 || wz > z2) continue;
                        for (int y = y1; y <= y2; y++) {
                            int id = s.getBlockTypeId(lx, y, lz);
                            if (solidId(id)) {
                                copy[((wx - x1) * sy + (y - y1)) * sz + (wz - z1)] = true;
                                if (id == 57 || id == 133 || id == 26 || id == 42) markers[y]++;
                            }
                        }
                    }
                }
            }
        snaps = null;

        // islands
        List<Isl> all = new ArrayList<Isl>();
        int[] lab = new int[copy.length];
        Arrays.fill(lab, -1);
        int[] stack = new int[4096];
        int largest = 0;
        for (int i = 0; i < copy.length; i++) {
            if (!copy[i] || lab[i] >= 0) continue;
            Isl isl = new Isl();
            isl.id = all.size();
            all.add(isl);
            int sp = 0;
            stack[sp++] = i;
            lab[i] = isl.id;
            while (sp > 0) {
                int idx = stack[--sp];
                int z = idx % sz, y = (idx / sz) % sy, x = idx / (sz * sy);
                isl.add(x + x1, z + z1);
                for (int d = 0; d < 6; d++) {
                    int nx = x, ny = y, nz = z;
                    if (d == 0) nx++; else if (d == 1) nx--; else if (d == 2) ny++; else if (d == 3) ny--; else if (d == 4) nz++; else nz--;
                    if (nx < 0 || ny < 0 || nz < 0 || nx >= sx || ny >= sy || nz >= sz) continue;
                    int nn = (nx * sy + ny) * sz + nz;
                    if (!copy[nn] || lab[nn] >= 0) continue;
                    lab[nn] = isl.id;
                    if (sp == stack.length) stack = Arrays.copyOf(stack, sp * 2);
                    stack[sp++] = nn;
                }
            }
            if (isl.count > largest) largest = isl.count;
        }
        int minSize = Math.max(MIN_ISLAND, (int) (largest * MIN_FRACTION));
        for (Isl i : all) i.valid = i.count >= minSize;
        for (Isl i : all) {                       // islands sitting inside a bigger island's footprint (centre structures) are ignored
            if (!i.valid) continue;
            for (Isl j : all) if (j.valid && j != i && j.count > i.count && inside(j, i)) { i.valid = false; break; }
        }

        // walking levels from beds / diamond blocks / emerald blocks
        List<Integer> levels = new ArrayList<Integer>();
        for (int y = y1; y <= y2; y++) if (markers[y] > 0) levels.add(y);
        if (levels.isEmpty()) {
            int[] hist = new int[256];
            int hmax = 0;
            for (int x = 0; x < sx; x++)
                for (int z = 0; z < sz; z++)
                    for (int y = y1; y <= y2; y++) {
                        int idx = (x * sy + (y - y1)) * sz + z;
                        if (!copy[idx] || !all.get(lab[idx]).valid) continue;
                        boolean a1 = y == y2 || !copy[idx + sz], a2 = y + 2 > y2 || !copy[idx + 2 * sz];
                        if (a1 && a2 && ++hist[y] > hmax) hmax = hist[y];
                    }
            for (int y = y1; y <= y2; y++) if (hist[y] > 0 && hist[y] >= hmax * 0.4) levels.add(y);
        }
        if (levels.isEmpty()) levels.add((y1 + y2) / 2);
        int[] ld = new int[256];
        Arrays.fill(ld, 999);
        for (int y = y1; y <= y2; y++) for (int L : levels) ld[y] = Math.min(ld[y], Math.abs(y - L));
        Bukkit.getLogger().info("[AutoBridge] walking levels: " + levels);

        // surface blocks of every real island (for painting) + their flat levels (same rules as /detect flat areas)
        for (int i = 0; i < copy.length; i++) {
            if (!copy[i]) continue;
            Isl isl = all.get(lab[i]);
            if (!isl.valid) continue;
            int z = i % sz, y = (i / sz) % sy, x = i / (sz * sy);
            boolean surface = false;
            for (int d = 0; d < 6 && !surface; d++) {
                int nx = x, ny = y, nz = z;
                if (d == 0) nx++; else if (d == 1) nx--; else if (d == 2) ny++; else if (d == 3) ny--; else if (d == 4) nz++; else nz--;
                if (nx < 0 || ny < 0 || nz < 0 || nx >= sx || ny >= sy || nz >= sz || !copy[(nx * sy + ny) * sz + nz]) surface = true;
            }
            if (surface) isl.addPt(x + x1, y + y1, z + z1);
        }
        int[] fdx = {1, -1, 0, 0}, fdz = {0, 0, 1, -1};
        for (Isl isl : all) {
            if (!isl.valid || isl.n == 0) continue;
            int cap = isl.n / 3;
            int[] px = new int[cap], py = new int[cap], pz = new int[cap];
            HashMap<Long, Integer> pidx = new HashMap<Long, Integer>();
            int m = 0;
            for (int k = 0; k < isl.n; k += 3) {
                int x = isl.pts[k], y = isl.pts[k + 1], z = isl.pts[k + 2];
                if (!world.getBlockAt(x, y + 1, z).getType().isSolid() && !world.getBlockAt(x, y + 2, z).getType().isSolid()) {
                    px[m] = x; py[m] = y; pz[m] = z;
                    pidx.put(flatKey(x, y, z), m);
                    m++;
                }
            }
            int[] patch = new int[m];
            Arrays.fill(patch, -1);
            List<Integer> sizes = new ArrayList<Integer>(), lvl = new ArrayList<Integer>();
            ArrayDeque<Integer> queue = new ArrayDeque<Integer>();
            for (int i = 0; i < m; i++) {
                if (patch[i] >= 0) continue;
                int id = sizes.size(), size = 0;
                patch[i] = id;
                queue.add(i);
                while (!queue.isEmpty()) {
                    int c = queue.poll();
                    size++;
                    for (int d = 0; d < 4; d++) {
                        Integer nb = pidx.get(flatKey(px[c] + fdx[d], py[c], pz[c] + fdz[d]));
                        if (nb != null && patch[nb] < 0) { patch[nb] = id; queue.add(nb); }
                    }
                }
                sizes.add(size);
                lvl.add(py[i]);
            }
            int max = 0;
            for (int s : sizes) if (s > max) max = s;

            // side of the biggest clear square (up to 4) ending at each cell
            int[] sq = new int[m];
            Integer[] ord = new Integer[m];
            for (int i = 0; i < m; i++) ord[i] = i;
            final int[] fx = px, fy = py, fz = pz;
            Arrays.sort(ord, (p1, p2) -> fy[p1] != fy[p2] ? fy[p1] - fy[p2] : fx[p1] != fx[p2] ? fx[p1] - fx[p2] : fz[p1] - fz[p2]);
            for (int oi = 0; oi < m; oi++) {
                int i = ord[oi];
                Integer nl = pidx.get(flatKey(px[i] - 1, py[i], pz[i]));
                Integer nu = pidx.get(flatKey(px[i], py[i], pz[i] - 1));
                Integer nd = pidx.get(flatKey(px[i] - 1, py[i], pz[i] - 1));
                sq[i] = (nl == null || nu == null || nd == null) ? 1 : Math.min(4, Math.min(sq[nl], Math.min(sq[nu], sq[nd])) + 1);
            }
            // every cell gets the side of the biggest square that covers it
            int[] cover = new int[m];
            for (int i = 0; i < m; i++) {
                int s = sq[i];
                if (s < 2) continue;
                for (int a = 0; a < s; a++)
                    for (int b = 0; b < s; b++) {
                        Integer ci = pidx.get(flatKey(px[i] - a, py[i], pz[i] - b));
                        if (ci != null && cover[ci] < s) cover[ci] = s;
                    }
            }
            for (int i = 0; i < m; i++) {
                long ck = flatKey(px[i], py[i], pz[i]);
                isl.cellQ.put(ck, (float) (max == 0 ? 0 : sizes.get(patch[i]) / (double) max));
                isl.cellSq.put(ck, (byte) Math.max(1, cover[i]));
            }
        }

        // ground surface per column
        int[] surfY = new int[sx * sz], own = new int[sx * sz];
        Arrays.fill(surfY, -1);
        Arrays.fill(own, -1);
        for (int x = 0; x < sx; x++)
            for (int z = 0; z < sz; z++) {
                int bestY = -1, bestD = 999;
                for (int y = y2; y >= y1; y--) {
                    int d = ld[y];
                    if (d > REACH_Y || d >= bestD) continue;
                    int idx = (x * sy + (y - y1)) * sz + z;
                    if (!copy[idx]) continue;
                    boolean a1 = y == y2 || !copy[idx + sz], a2 = y + 2 > y2 || !copy[idx + 2 * sz];
                    if (a1 && a2) { bestY = y; bestD = d; }
                }
                if (bestY >= 0) {
                    Isl isl = all.get(lab[(x * sy + (bestY - y1)) * sz + z]);
                    if (isl.valid) { surfY[x * sz + z] = bestY; own[x * sz + z] = isl.id; }
                }
            }

        // edge columns
        boolean[] edge = new boolean[sx * sz];
        for (int x = 0; x < sx; x++)
            for (int z = 0; z < sz; z++) {
                int c = x * sz + z;
                if (own[c] < 0) continue;
                for (int d = 0; d < 4; d++) {
                    int nx = x + DX[d], nz = z + DZ[d];
                    if (nx < 0 || nz < 0 || nx >= sx || nz >= sz || own[nx * sz + nz] != own[c]) { edge[c] = true; break; }
                }
            }

        // rays from edge columns: heat uses 8 directions; bridges are found from both islands, any direction
        double[] heat = new double[sx * sz];
        Arrays.fill(heat, Double.MAX_VALUE);
        Map<Long, Lnk> cand = new HashMap<Long, Lnk>();
        for (int x = 0; x < sx; x++)
            for (int z = 0; z < sz; z++) {
                int c = x * sz + z;
                if (!edge[c]) continue;
                Isl A = all.get(own[c]);
                int y = surfY[c];
                boolean startWalk = ld[y] <= BAND;
                for (int d = 0; d < 8; d++) {
                    int nx = x + DX[d], nz = z + DZ[d];
                    if (nx < 0 || nz < 0 || nx >= sx || nz >= sz || own[nx * sz + nz] >= 0) continue;
                    boolean diag = d >= 4;
                    for (int s = 1; s <= MAXLEN; s++) {
                        int rx = x + DX[d] * s, rz = z + DZ[d] * s;
                        if (rx < 0 || rz < 0 || rx >= sx || rz >= sz) break;
                        int o = own[rx * sz + rz];
                        if (o == A.id) break;
                        if (o >= 0) {
                            Isl B = all.get(o);
                            int ty = surfY[rx * sz + rz];
                            if (s < 2 || Math.abs(ty - y) > MAX_DY) break;
                            double len = (s - 1) * (diag ? 1.4142 : 1.0);
                            if (len < heat[c]) heat[c] = len;
                            if (len < A.minLen) A.minLen = len;
                            if (!diag || ALLOW_DIAGONAL) {
                                // bridge ends = first flat cell (clear square) at or just behind the rim; the rim itself is often bumpy
                                double[] ea = flatEnd(A, own, surfY, ld, sx, sz, x, z, -DX[d], -DZ[d], y, x1, z1);
                                double[] eb = flatEnd(B, own, surfY, ld, sx, sz, rx, rz, DX[d], DZ[d], ty, x1, z1);
                                boolean strict = ea != null && eb != null;
                                int ax0, ay0, az0, bx0, by0, bz0, sa0, sb0;
                                double qa0, qb0;
                                if (strict) {
                                    ax0 = (int) ea[0]; ay0 = (int) ea[1]; az0 = (int) ea[2]; qa0 = ea[3]; sa0 = (int) ea[4];
                                    bx0 = (int) eb[0]; by0 = (int) eb[1]; bz0 = (int) eb[2]; qb0 = eb[3]; sb0 = (int) eb[4];
                                } else {                                   // fallback lane: the plain rim cells
                                    ax0 = x + x1; ay0 = y; az0 = z + z1; bx0 = rx + x1; by0 = ty; bz0 = rz + z1;
                                    Float qA = A.cellQ.get(flatKey(ax0, ay0, az0)), qB = B.cellQ.get(flatKey(bx0, by0, bz0));
                                    Byte sA = A.cellSq.get(flatKey(ax0, ay0, az0)), sB = B.cellSq.get(flatKey(bx0, by0, bz0));
                                    qa0 = qA == null ? 0 : qA; qb0 = qB == null ? 0 : qB;
                                    sa0 = sA == null ? 0 : sA; sb0 = sB == null ? 0 : sB;
                                }
                                boolean swap = A.id > B.id;
                                int type = d < 2 ? 0 : d < 4 ? 1 : (d == 4 || d == 7) ? 2 : 3;
                                int coord = type == 0 ? z : type == 1 ? x : type == 2 ? x - z : x + z;
                                int lane = Math.floorDiv(coord, diag ? 6 : LANE);
                                int lo = Math.min(A.id, B.id), hi = Math.max(A.id, B.id);
                                long key = ((((long) lo * 100000L + hi) * 4 + type) * 8192L + (lane + 4096)) * 2 + (strict ? 1 : 0);
                                Lnk old = cand.get(key);
                                if (old == null || len < old.len) {
                                    Lnk l = new Lnk();
                                    l.a = lo; l.b = hi; l.len = len; l.diag = diag; l.type = type; l.strict = strict;
                                    if (!swap) {
                                        l.ax = ax0; l.ay = ay0; l.az = az0; l.ex = bx0; l.ey = by0; l.ez = bz0;
                                        l.qa = qa0; l.qb = qb0; l.sa = sa0; l.sb = sb0;
                                    } else {
                                        l.ax = bx0; l.ay = by0; l.az = bz0; l.ex = ax0; l.ey = ay0; l.ez = az0;
                                        l.qa = qb0; l.qb = qa0; l.sa = sb0; l.sb = sa0;
                                    }
                                    cand.put(key, l);
                                }
                            }
                            break;
                        }
                        int idx = (rx * sy + (y - y1)) * sz + rz;
                        if (copy[idx] || (y + 1 <= y2 && copy[idx + sz])) break;
                    }
                }
            }

        // spread heat 3 blocks inward from the edges
        for (int it = 0; it < 3; it++) {
            double[] nh = heat.clone();
            for (int x = 0; x < sx; x++)
                for (int z = 0; z < sz; z++) {
                    int c = x * sz + z;
                    if (own[c] < 0) continue;
                    for (int d = 0; d < 8; d++) {
                        int nx = x + DX[d], nz = z + DZ[d];
                        if (nx < 0 || nz < 0 || nx >= sx || nz >= sz) continue;
                        int nn = nx * sz + nz;
                        if (own[nn] == own[c] && heat[nn] < nh[c]) nh[c] = heat[nn];
                    }
                }
            heat = nh;
        }

        // zones, then the ideal graph: one centred bridge per pair; flat lanes first, closest lane only if a pair has none
        assignZones(all);
        Set<Long> allowed = allowedPairs(all);
        Map<Long, List<Lnk>> strictBy = new HashMap<Long, List<Lnk>>(), weakBy = new HashMap<Long, List<Lnk>>();
        for (Lnk l : cand.values()) {
            long k = (long) l.a * 100000L + l.b;
            Map<Long, List<Lnk>> tgt = l.strict ? strictBy : weakBy;
            List<Lnk> li = tgt.get(k);
            if (li == null) { li = new ArrayList<Lnk>(); tgt.put(k, li); }
            li.add(l);
        }

        List<Def> defs = new ArrayList<Def>();
        List<Lnk> vAll = new ArrayList<Lnk>();
        boolean[] linked = new boolean[all.size()];
        for (long k : allowed) {
            int ia = (int) (k / 100000L), ib = (int) (k % 100000L);
            String za = all.get(ia).zone, zb = all.get(ib).zone;
            if (za == null || zb == null) continue;
            boolean teamToTeam = isTeamZone(za) && isTeamZone(zb);        // team <-> team: flat lanes only, never the fallback
            Lnk l = pickLane(strictBy.get(k), teamToTeam ? null : weakBy.get(k), za, zb);
            if (l == null) { Bukkit.getLogger().warning("[AutoBridge] NO flat lane between " + za + " and " + zb + (teamToTeam ? " (team to team: skipped)" : "")); continue; }
            addDef(defs, l, za, zb);
            vAll.add(l);
            linked[ia] = true; linked[ib] = true;
        }
        for (Isl i : all) {                         // an island still without any bridge gets its closest connection
            if (!i.valid || i.zone == null || linked[i.id]) continue;
            long bk = -1;
            double bl = Double.MAX_VALUE;
            for (Map<Long, List<Lnk>> mp : Arrays.asList(strictBy, weakBy))
                for (Map.Entry<Long, List<Lnk>> en : mp.entrySet()) {
                    long k = en.getKey();
                    if ((int) (k / 100000L) != i.id && (int) (k % 100000L) != i.id) continue;
                    for (Lnk l : en.getValue()) if (l.len < bl) { bl = l.len; bk = k; }
                }
            if (bk < 0) { Bukkit.getLogger().warning("[AutoBridge] island " + i.zone + " has no lane to any other island"); continue; }
            int ia = (int) (bk / 100000L), ib = (int) (bk % 100000L);
            String za = all.get(ia).zone, zb = all.get(ib).zone;
            if (za == null || zb == null) continue;
            Lnk l = pickLane(strictBy.get(bk), weakBy.get(bk), za, zb);
            if (l == null) continue;
            addDef(defs, l, za, zb);
            vAll.add(l);
            linked[ia] = true; linked[ib] = true;
        }
        Collections.sort(vAll, (la, lb) -> Double.compare(la.len, lb.len));

        // keep everything for /scan
        List<Isl> vis = new ArrayList<Isl>();
        for (Isl i : all) if (i.valid) vis.add(i);
        Collections.sort(vis, (la, lb) -> lb.count - la.count);
        Map<Integer, Isl> byId = new HashMap<Integer, Isl>();
        for (Isl i : vis) byId.put(i.id, i);
        viewIslands = vis; viewById = byId; viewAll = vAll; viewPicked = vAll;
        gx1 = x1; gz1 = z1; gsz = sz; gOwn = own; gHeat = heat; viewWorld = world;
        return defs;
    }
}