package com.mbn.USPBWP;

import org.bukkit.Location;
import org.bukkit.World;

import java.util.*;

/** Own scanner for blocks placed during the match. Finds bridges/extensions and adds them as virtual routes.
 *  Never touches AutoBridge, the island zones or the nodes/zones maps. */
public class BridgeScan {
    private static final int EVERY = 20;          // BotManager calls tick() every 2 ticks -> scan every 2 s
    private static final int MIN_LEN = 4;         // an extension must reach this far from its island
    private static final double MAX_LINK = 60.0;  // max distance from a tip to an island it can continue to

    private static int counter = 0, base = -1;
    private static String lastSig = "";
    private static final List<BlueNavigator.Node> virt = new ArrayList<BlueNavigator.Node>();
    private static final List<Object[]> added = new ArrayList<Object[]>();

    private static class Desc { boolean complete; String zoneA; Location a, b; }

    /** Called by BlueNavigator.initGraph after the real graph is built. */
    public static void reset() {
        base = BlueNavigator.nodeList.size();
        virt.clear(); added.clear(); lastSig = ""; counter = 0;
    }

    public static void tick(World w) {
        if (base < 0 || w == null) return;
        if (Game.state != Game.State.PLAYING) { if (!virt.isEmpty()) clear(); return; }
        if (++counter < EVERY) return;
        counter = 0;
        scan(w);
    }

    private static void clear() {
        for (Object[] o : added) ((BlueNavigator.Node) o[0]).edges.remove(o[1]);
        added.clear();
        while (BlueNavigator.nodeList.size() > base) BlueNavigator.nodeList.remove(BlueNavigator.nodeList.size() - 1);
        virt.clear();
        lastSig = "";
    }

    private static void scan(World w) {
        long[] keys = BlockTrack.snapshot();
        int[] xs = new int[keys.length], ys = new int[keys.length], zs = new int[keys.length];
        HashMap<Long, Integer> idx = new HashMap<Long, Integer>(keys.length * 2 + 4);
        int n = 0;
        for (long k : keys) {
            int y = BlockTrack.ky(k);
            if (y < Arena.floorY() - 24) continue;
            xs[n] = BlockTrack.kx(k); ys[n] = y; zs[n] = BlockTrack.kz(k);
            idx.put(k, n); n++;
        }
        List<Desc> found = new ArrayList<Desc>();
        boolean[] seen = new boolean[n];
        for (int s = 0; s < n; s++) {
            if (seen[s]) continue;
            List<Integer> comp = new ArrayList<Integer>();
            ArrayDeque<Integer> q = new ArrayDeque<Integer>();
            q.add(s); seen[s] = true;
            while (!q.isEmpty()) {
                int c = q.poll();
                comp.add(c);
                for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    Integer o = idx.get(BlockTrack.key(xs[c] + dx, ys[c] + dy, zs[c] + dz));
                    if (o != null && !seen[o]) { seen[o] = true; q.add(o); }
                }
            }
            if (comp.size() >= MIN_LEN) analyse(w, comp, xs, ys, zs, found);
        }
        apply(w, found);
    }

    private static void analyse(World w, List<Integer> comp, int[] xs, int[] ys, int[] zs, List<Desc> out) {
        double cx = 0, cz = 0;
        for (int c : comp) { cx += xs[c]; cz += zs[c]; }
        cx /= comp.size(); cz /= comp.size();
        List<Integer> anchors = new ArrayList<Integer>();
        Map<String, Integer> repOf = new HashMap<String, Integer>();     // island zone -> its anchor cell nearest the centre
        for (int c : comp) {
            if (!arenaAdj(w, xs[c], ys[c], zs[c])) continue;
            anchors.add(c);
            BlueNavigator.Node nn = nearestReal(stand(w, xs[c], ys[c], zs[c]));
            if (nn == null) continue;
            Integer old = repOf.get(nn.zone);
            if (old == null || hyp(xs[c] - cx, zs[c] - cz) < hyp(xs[old] - cx, zs[old] - cz)) repOf.put(nn.zone, c);
        }
        if (repOf.isEmpty()) return;
        Desc d = new Desc();

        if (repOf.size() >= 2) {                                           // touches two islands: a finished bridge
            List<String> zl = new ArrayList<String>(repOf.keySet());
            String bestA = null, bestB = null; double bd = -1;
            for (int i = 0; i < zl.size(); i++) for (int j = i + 1; j < zl.size(); j++) {
                int p = repOf.get(zl.get(i)), r = repOf.get(zl.get(j));
                double dd = hyp(xs[p] - xs[r], zs[p] - zs[r]);
                if (dd > bd) { bd = dd; bestA = zl.get(i); bestB = zl.get(j); }
            }
            if (bd < 6.0) return;
            int p = repOf.get(bestA), r = repOf.get(bestB);
            if (!room(w, xs[p], ys[p], zs[p]) || !room(w, xs[r], ys[r], zs[r])) return;
            d.complete = true; d.zoneA = bestA;
            d.a = stand(w, xs[p], ys[p], zs[p]); d.b = stand(w, xs[r], ys[r], zs[r]);
            out.add(d);
            return;
        }

        // one island: find the tip = the cell furthest from every anchor that hangs over the void
        String zone = repOf.keySet().iterator().next();
        boolean[] bad = new boolean[comp.size()];
        int tip = -1;
        for (int tries = 0; tries < 8 && tip < 0; tries++) {
            int bi = -1; double bdist = -1;
            for (int i = 0; i < comp.size(); i++) {
                if (bad[i]) continue;
                int c = comp.get(i);
                double md = Double.MAX_VALUE;
                for (int a : anchors) md = Math.min(md, hyp(xs[c] - xs[a], zs[c] - zs[a]));
                if (md > bdist) { bdist = md; bi = i; }
            }
            if (bi < 0 || bdist < MIN_LEN) return;
            int c = comp.get(bi);
            if (overVoid(w, xs[c], ys[c], zs[c]) && room(w, xs[c], ys[c], zs[c])) tip = c; else bad[bi] = true;
        }
        if (tip < 0) return;
        int rep = -1; double rd = Double.MAX_VALUE;
        for (int a : anchors) { double dd = hyp(xs[a] - xs[tip], zs[a] - zs[tip]); if (dd < rd) { rd = dd; rep = a; } }
        if (rep < 0 || !room(w, xs[rep], ys[rep], zs[rep])) return;
        d.complete = false; d.zoneA = zone;
        d.a = stand(w, xs[rep], ys[rep], zs[rep]); d.b = stand(w, xs[tip], ys[tip], zs[tip]);
        out.add(d);
    }

    private static void apply(World w, List<Desc> found) {
        StringBuilder sb = new StringBuilder();
        for (Desc d : found)
            sb.append(d.complete ? 'C' : 'O').append(d.zoneA).append(d.a.getBlockX()).append(',').append(d.a.getBlockY()).append(',').append(d.a.getBlockZ())
                    .append('>').append(d.b.getBlockX()).append(',').append(d.b.getBlockY()).append(',').append(d.b.getBlockZ()).append(';');
        String sig = sb.toString();
        if (sig.equals(lastSig)) return;               // nothing changed: keep the current routes
        clear();
        lastSig = sig;
        for (Desc d : found) build(w, d);
    }

    private static void build(World w, Desc d) {
        BlueNavigator.Node rA = nearestReal(d.a);
        if (rA == null) return;
        BlueNavigator.Node eA = vnode("ext_a", d.a, d.zoneA);
        link(rA, eA, Math.max(dist(rA.loc, eA.loc), 0.5), false, 0);        // walk from the island to the bridge start

        if (d.complete) {
            BlueNavigator.Node rB = nearestReal(d.b);
            if (rB == null) return;
            BlueNavigator.Node eB = vnode("ext_b", d.b, rB.zone);
            link(rB, eB, Math.max(dist(rB.loc, eB.loc), 0.5), false, 0);
            link(eA, eB, Math.max(dist(d.a, d.b) * 1.05, 0.5), true, 1);   // built: nearly free
            return;
        }

        BlueNavigator.Node tip = vnode("ext_tip", d.b, d.zoneA);
        link(eA, tip, Math.max(dist(d.a, d.b) * 1.05, 0.5), true, 1);      // the part that is already built

        double ux = d.b.getX() - d.a.getX(), uz = d.b.getZ() - d.a.getZ();
        double ul = Math.sqrt(ux * ux + uz * uz);
        if (ul < 0.1) return;
        ux /= ul; uz /= ul;
        Map<String, BlueNavigator.Node> best = new HashMap<String, BlueNavigator.Node>();
        Map<String, Double> bestD = new HashMap<String, Double>();
        for (BlueNavigator.Node nn : BlueNavigator.nodes.values()) {
            if (nn.zone.startsWith("gen:") || nn.zone.equals(d.zoneA) || nn.loc.getWorld() != w) continue;
            double dd = dist(nn.loc, d.b);
            Double o = bestD.get(nn.zone);
            if (o == null || dd < o) { bestD.put(nn.zone, dd); best.put(nn.zone, nn); }
        }
        List<BlueNavigator.Node> cand = new ArrayList<BlueNavigator.Node>();
        for (BlueNavigator.Node nn : best.values()) {                      // only islands the bridge points at and gets closer to
            double dd = dist(nn.loc, d.b);
            double vx = nn.loc.getX() - d.b.getX(), vz = nn.loc.getZ() - d.b.getZ();
            double vl = Math.sqrt(vx * vx + vz * vz);
            if (vl < 0.1) continue;
            if (dd > MAX_LINK || (vx * ux + vz * uz) / vl < 0.3 || dd >= dist(d.a, nn.loc) - 2.0) continue;
            cand.add(nn);
        }
        final Location tl = d.b;
        Collections.sort(cand, new Comparator<BlueNavigator.Node>() {
            @Override public int compare(BlueNavigator.Node a, BlueNavigator.Node b) { return Double.compare(dist(a.loc, tl), dist(b.loc, tl)); }
        });
        for (int i = 0; i < cand.size() && i < 3; i++)
            link(tip, cand.get(i), dist(tip.loc, cand.get(i).loc) * 2.5, true, 2);   // finish it (and reach it from that island)
    }

    // ---------------- helpers ----------------
    private static BlueNavigator.Node vnode(String id, Location loc, String zone) {
        BlueNavigator.Node n = new BlueNavigator.Node(id, loc, zone);
        n.virt = true;
        n.idx = BlueNavigator.nodeList.size();
        BlueNavigator.nodeList.add(n);
        virt.add(n);
        return n;
    }

    private static void link(BlueNavigator.Node a, BlueNavigator.Node b, double w, boolean bridge, int ext) {
        BlueNavigator.Edge e1 = new BlueNavigator.Edge(b, w, bridge); e1.ext = ext; a.edges.add(e1); added.add(new Object[]{a, e1});
        BlueNavigator.Edge e2 = new BlueNavigator.Edge(a, w, bridge); e2.ext = ext; b.edges.add(e2); added.add(new Object[]{b, e2});
    }

    private static BlueNavigator.Node nearestReal(Location l) {
        BlueNavigator.Node best = null; double bd = Double.MAX_VALUE;
        for (BlueNavigator.Node n : BlueNavigator.nodes.values()) {
            if (n.zone.startsWith("gen:") || n.loc.getWorld() != l.getWorld()) continue;
            double d = dist(n.loc, l);
            if (d < bd) { bd = d; best = n; }
        }
        return best;
    }

    private static Location stand(World w, int x, int y, int z) { return new Location(w, x + 0.5, y + 1, z + 0.5); }
    private static boolean room(World w, int x, int y, int z) {
        return !w.getBlockAt(x, y + 1, z).getType().isSolid() && !w.getBlockAt(x, y + 2, z).getType().isSolid();
    }
    /** Touches island ground (a solid block that was NOT placed during the match). */
    private static boolean arenaAdj(World w, int x, int y, int z) {
        int[][] f = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] o : f) {
            org.bukkit.block.Block b = w.getBlockAt(x + o[0], y + o[1], z + o[2]);
            if (b.getType().isSolid() && !BlockTrack.has(b)) return true;
        }
        return false;
    }
    /** No island ground within 8 blocks below (so it is really hanging over the void). */
    private static boolean overVoid(World w, int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
            for (int k = 1; k <= 8; k++) {
                org.bukkit.block.Block b = w.getBlockAt(x + dx, y - k, z + dz);
                if (b.getType().isSolid() && !BlockTrack.has(b)) return false;
            }
        return true;
    }
    private static double hyp(double a, double b) { return Math.sqrt(a * a + b * b); }
    private static double dist(Location a, Location b) {
        double dx = a.getX() - b.getX(), dy = a.getY() - b.getY(), dz = a.getZ() - b.getZ();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}