package com.mbn.USPBWP;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.*;

public class BlueNavigator {

    /** Bridging is slower/riskier than walking, so it costs more per block. */
    private static final double BRIDGE_COST_MULTIPLIER = 2.5;
    private static final double MIN_WEIGHT = 0.05;

    /** The middle island is NOT a free-walk zone (it has void in the middle), so it is wired by hand. */
    private static final String MIDDLE_ZONE = "middle";

    public static final String[] TEAMS = {"blue", "red", "green", "yellow", "aqua", "white", "pink", "gray"};

    public static class Node {
        public int idx = -1; // position in nodeList
        public final String id;
        public final Location loc;
        public final String zone; // island this node physically sits on
        public final List<Edge> edges = new ArrayList<>();
        public boolean virt;   // created by BridgeScan
        public Node(String id, Location loc, String zone) {
            this.id = id;
            this.loc = loc;
            this.zone = zone;
        }
    }

    public static class Edge {
        public final Node target;
        public final double weight;
        public final boolean isBridge;
        public final int need; // wool needed to cross (0 when walking)
        public int liveNeed, liveGap = -1, blocked;   // live state of the lane
        public long checkedAt = 0L;
        public int liveShift;
        public int ext;        // 0 = normal, 1 = built player/bot bridge (fixed cost), 2 = unfinished bridge continuing to an island

        public Edge(Node target, double weight, boolean isBridge) {
            this(target, weight, isBridge, 0);
        }

        public Edge(Node target, double weight, boolean isBridge, int need) {
            this.target = target;
            this.weight = weight;
            this.isBridge = isBridge;
            this.need = need;
            this.liveNeed = need;
        }
    }

    /** Result of a single-source Dijkstra run. */
    public static class PathResult {
        final double[] d;
        final int[] pv;

        PathResult(int n) {
            d = new double[n];
            pv = new int[n];
            Arrays.fill(d, Double.MAX_VALUE);
            Arrays.fill(pv, -1);
        }

        public boolean isReachable(Node n) {
            return n != null && n.idx >= 0 && n.idx < d.length && d[n.idx] != Double.MAX_VALUE;
        }

        public double costTo(Node n) {
            return isReachable(n) ? d[n.idx] : Double.MAX_VALUE;
        }

        public int reachableCount() {
            int c = 0;
            for (double v : d) if (v != Double.MAX_VALUE) c++;
            return c;
        }

        public List<Node> pathTo(Node target) {
            LinkedList<Node> path = new LinkedList<>();
            if (!isReachable(target)) return path;
            int cur = target.idx;
            while (cur >= 0) {
                path.addFirst(nodeList.get(cur));
                cur = pv[cur];
            }
            return path;
        }
    }

    private static class QItem {
        final Node node;
        final double cost;

        QItem(Node node, double cost) {
            this.node = node;
            this.cost = cost;
        }
    }

    public static final Map<String, Node> nodes = new HashMap<>();
    public static final List<Node> nodeList = new ArrayList<>();
    public static final Map<String, List<Node>> zones = new HashMap<>();
    public static final Map<String, Location> beds = new HashMap<>();
    public static final Map<String, Location> shops = new HashMap<>();
    public static final Map<String, Location> gens = new HashMap<>();

    // ------------------------------------------------------------------
    // GRAPH SETUP
    // ------------------------------------------------------------------

    public static void initGraph(World world) {
        nodes.clear();
        nodeList.clear();
        lockedBridges.clear();
        pairInfo.clear();
        zones.clear();
        beds.clear();
        shops.clear();
        gens.clear();

        Arena.ensure(world);
        for (Map.Entry<String, Arena.T> en : Arena.teams.entrySet()) {
            String t = en.getKey();
            Arena.T a = en.getValue();
            if (a.bed != null) beds.put(t, new Location(world, a.bed[0], a.bed[1], a.bed[2]));
            shops.put(t, Arena.itemShop(t, world));
            gens.put(t, new Location(world, a.iron[0], a.iron[1] + 1, a.iron[2]));
            connectWalk(createNode(t + "_shop", shops.get(t), t), createNode(t + "_gen", gens.get(t), "gen:" + t));
        }

        // --- bridges + walk edges are now found automatically from the map ---
        AutoBridge.install(world);
        BridgeScan.reset();

        // Sanity check in the console: from blue_shop every node should be reachable.
        PathResult check = dijkstra(nodeList.isEmpty() ? null : nodeList.get(0));
        Bukkit.getLogger().info("[BlueNavigator] Graph built: " + nodes.size() + " nodes, "
                + check.reachableCount() + " reachable from blue_shop.");
    }

    /**
     * Decides which side of the middle island a landing is on and connects it to that side's two corners.
     * |x| > |z|  -> west/east side (corners with the same x sign)
     * otherwise  -> north/south side (corners with the same z sign)
     */
    private static void linkLandingToSideCorners(Node landing, Node[] corners) {
        double lx = landing.loc.getX();
        double lz = landing.loc.getZ();
        boolean xSide = Math.abs(lx) > Math.abs(lz);

        for (Node corner : corners) {
            double cx = corner.loc.getX();
            double cz = corner.loc.getZ();
            boolean sameSide = xSide ? (Math.signum(cx) == Math.signum(lx))
                    : (Math.signum(cz) == Math.signum(lz));
            if (sameSide) connectWalk(landing, corner);
        }
    }

    private static Location loc(World w, double x, double y, double z) {
        return new Location(w, x, y, z);
    }

    static Node createNode(String id, Location loc, String zone) {
        Node n = new Node(id, loc, zone);
        n.idx = nodeList.size();
        nodeList.add(n);
        nodes.put(id, n);
        List<Node> list = zones.get(zone);
        if (list == null) {
            list = new ArrayList<>();
            zones.put(zone, list);
        }
        list.add(n);
        return n;
    }

    /** One physical bridge = two nodes (one per island) joined by a two-way bridge edge. */
    private static void addBridge(String prefix, Location start, String startZone, Location end, String endZone) {
        Node a = createNode(prefix + "_start", start, startZone);
        Node b = createNode(prefix + "_end", end, endZone);
        double w = Math.max(dist(a.loc, b.loc) * BRIDGE_COST_MULTIPLIER, MIN_WEIGHT);
        a.edges.add(new Edge(b, w, true));
        b.edges.add(new Edge(a, w, true));
    }

    static void connectWalk(Node a, Node b) {
        if (a == null || b == null || a == b) return;
        if (getEdge(a, b) != null) return;
        double w = Math.max(dist(a.loc, b.loc), MIN_WEIGHT);
        a.edges.add(new Edge(b, w, false));
        b.edges.add(new Edge(a, w, false));
    }

    public static Edge getEdge(Node from, Node to) {
        if (from == null || to == null) return null;
        for (Edge e : from.edges) {
            if (e.target == to) return e;
        }
        return null;
    }

    private static double dist(Location a, Location b) {
        double dx = a.getX() - b.getX();
        double dy = a.getY() - b.getY();
        double dz = a.getZ() - b.getZ();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    // ------------------------------------------------------------------
    // PATHFINDING
    // ------------------------------------------------------------------

    /** Single-source Dijkstra: gives the cost and route to every reachable node. */
    public static PathResult dijkstra(Node start) {
        return dijkstra(start, -1, 0);
    }

    /** blocks < 0 = ignore the bot's inventory (old behaviour). */
    public static PathResult dijkstra(Node start, int blocks, int iron) {
        PathResult result = new PathResult(nodeList.size());
        if (start == null || start.idx < 0) return result;

        PriorityQueue<QItem> pq = new PriorityQueue<>(64, new Comparator<QItem>() {
            @Override
            public int compare(QItem a, QItem b) {
                return Double.compare(a.cost, b.cost);
            }
        });

        result.d[start.idx] = 0.0;
        pq.add(new QItem(start, 0.0));

        while (!pq.isEmpty()) {
            QItem q = pq.poll();
            if (q.cost > result.d[q.node.idx]) continue;

            for (Edge e : q.node.edges) {
                double w;
                if (blocks >= 0 && e.isBridge) w = bridgeCost(q.node, e, blocks, iron);
                else {
                    w = e.weight;
                    double dy = e.target.loc.getY() - q.node.loc.getY();
                    if (dy > 0.5) w += dy * CLIMB_COST;        // uphill is slow: flat ground wins
                }
                if (w >= 1e8) continue;
                double nd = q.cost + w;
                int ti = e.target.idx;
                if (nd < result.d[ti]) {
                    result.d[ti] = nd;
                    result.pv[ti] = q.node.idx;
                    pq.add(new QItem(e.target, nd));
                }
            }
        }
        return result;
    }

    /** What a bridge costs THIS bot: rich bots find long bridges cheap, poor bots avoid them. */
    static int refreshBudget = 0, pairTick = 0;
    static final Map<String, double[]> pairInfo = new HashMap<>();   // {builtFlat, builtBlocked, shortestFlat, builtCost}
    /** One bridge per island pair for the whole game: pairKey -> {nodeId, nodeId}. */
    static final Map<String, String[]> lockedBridges = new HashMap<>();

    public static void lockBridge(Node a, Node b) {
        Edge f0 = getEdge(a, b); if (f0 != null && f0.ext != 0) return;
        String k = pairKey(a, b);
        if (lockedBridges.containsKey(k)) return;
        lockedBridges.put(k, new String[]{a.id, b.id});
        Edge fwd = null;
        for (Edge e : a.edges) if (e.target == b && e.isBridge) { fwd = e; break; }
        if (fwd == null) return;
        for (Edge e : b.edges) if (e.target == a && e.isBridge) return;
        b.edges.add(new Edge(a, fwd.weight, true, 0));        // the claimed bridge works both ways (walk it back)
    }

    /** The claimed lane between these two islands as {node on cur's island, node on the other}, or null if none yet. */
    public static Node[] lockedLane(Node cur, Node next) {
        Edge f1 = getEdge(cur, next); if (f1 != null && f1.ext != 0) return null;
        String[] l = lockedBridges.get(pairKey(cur, next));
        if (l == null) return null;
        Node n0 = nodes.get(l[0]), n1 = nodes.get(l[1]);
        if (n0 == null || n1 == null) return null;
        return n0.zone.equals(cur.zone) ? new Node[]{n0, n1} : new Node[]{n1, n0};
    }

    static boolean lockedOut(Node from, Edge e) {
        String[] l = lockedBridges.get(pairKey(from, e.target));
        if (l == null) return false;
        return !((l[0].equals(from.id) && l[1].equals(e.target.id)) || (l[1].equals(from.id) && l[0].equals(e.target.id)));
    }
    static final double CLIMB_COST = 2.5;                            // extra cost per block walked uphill

    static String pairKey(Node a, Node b) {
        return a.zone.compareTo(b.zone) < 0 ? a.zone + "|" + b.zone : b.zone + "|" + a.zone;
    }

    public static void newTick() {
        refreshBudget = 25;
        if (++pairTick < 10) return;
        pairTick = 0;
        Map<String, double[]> np = new HashMap<>();
        for (Node n : nodeList)
            for (Edge e : n.edges) {
                if (!e.isBridge || e.ext != 0) continue;
                double flat = e.weight / 2.5;
                String k = pairKey(n, e.target);
                double[] pi = np.get(k);
                if (pi == null) { pi = new double[]{0, 0, Double.MAX_VALUE, Double.MAX_VALUE}; np.put(k, pi); }
                if (flat < pi[2]) pi[2] = flat;
                if (e.liveGap >= 0 && e.liveGap <= flat * 0.25) {
                    double c = flat + e.blocked * 3.0;
                    if (c < pi[3]) { pi[3] = c; pi[0] = flat; pi[1] = e.blocked; }
                    if (e.liveGap == 0 && !lockedBridges.containsKey(k)) lockBridge(n, e.target);   // someone already built it: that's the bridge
                }
            }
        pairInfo.clear();
        pairInfo.putAll(np);
    }

    /** What a bridge costs THIS bot: built bridges are nearly free, a second bridge between the same islands is not. */
    static double bridgeCost(Node from, Edge e, int blocks, int iron) {
        if (e.ext == 1) return Math.max(e.weight, MIN_WEIGHT);          // built extension
        if (e.ext == 0 && lockedOut(from, e)) return Double.MAX_VALUE;
        long now = System.currentTimeMillis();
        if (now - e.checkedAt > 2500L && refreshBudget > 0) {
            refreshBudget--;
            e.checkedAt = now;
            int shift = 0;
            int[] best = BridgeBot.laneState(from.loc, e.target.loc);
            if (e.ext == 0 && best[0] > 0 && BridgeBot.corridorHasPlaced(from.loc, e.target.loc)) {
                for (int s : new int[]{-1, 1, -2, 2}) {
                    Location[] l = BridgeBot.shiftLane(from.loc, e.target.loc, s);
                    if (!BridgeBot.standable(l[0]) || !BridgeBot.standable(l[1])) continue;
                    int[] st = BridgeBot.laneState(l[0], l[1]);
                    if (st[0] < best[0]) { best = st; shift = s; }
                }
            }
            e.liveShift = shift;
            e.liveGap = best[0];
            e.blocked = best[1];
            Location[] fl = BridgeBot.shiftLane(from.loc, e.target.loc, shift);
            e.liveNeed = BridgeBot.needFor(fl[0], fl[1], best[0]);
        }
        double flat = e.weight / 2.5;
        if (e.liveGap == 0) return Math.max(flat * 1.1 + e.blocked * 3.0, MIN_WEIGHT);   // built: walk it, obstacles slow it down

        int need = e.liveNeed;
        double perBlock = blocks >= 64 ? 1.2 : (blocks >= need + 8 ? 1.6 : 2.2);
        double w = 6.0 + need * perBlock;
        int missing = need + 8 - blocks;
        if (missing > 0) {
            if (iron >= 4) w += 12 + missing * 0.4;
            else w += 40 + missing * 3.0;
        }
        boolean built = e.liveGap >= 0 && e.liveGap <= flat * 0.25;
        if (!built && e.ext == 0) {                                          // a good bridge between these islands exists: reuse it
            double[] pi = pairInfo.get(pairKey(from, e.target));
            if (pi != null && pi[3] != Double.MAX_VALUE && pi[1] < 6 && pi[0] <= pi[2] * 1.6 + 8) w += 80.0;
        }
        return Math.max(w, MIN_WEIGHT);
    }

    /** Nearest non-generator node to a location (its .zone is the island). */
    public static Node nearestNode(Location l) {
        if (l == null) return null;
        Node best = null;
        double bestD = Double.MAX_VALUE;
        for (Node n : nodes.values()) {
            if (n.zone.startsWith("gen:")) continue;
            if (n.loc.getWorld() != l.getWorld()) continue;
            double d = dist(n.loc, l);
            if (d < bestD) { bestD = d; best = n; }
        }
        return best;
    }

    public static List<Node> findPath(Node start, Node end) {
        if (start == null || end == null) return new ArrayList<>();
        return dijkstra(start).pathTo(end);
    }

    // ------------------------------------------------------------------
    // BEDS
    // ------------------------------------------------------------------

    public static boolean isBedAlive(World world, String team) {
        Location bedLoc = beds.get(team);
        if (bedLoc == null) return false;
        return bedLoc.getBlock().getType() == Material.BED_BLOCK;
    }

    public static List<String> getAliveEnemyBeds(World world, String self) {
        List<String> alive = new ArrayList<>();
        for (String team : beds.keySet()) {
            if (team.equals(self)) continue;
            if (isBedAlive(world, team)) alive.add(team);
        }
        return alive;
    }

    /** Nearest node you can reach on foot from l (no void in between), so routes never start across a gap. */
    public static Node nearestWalkable(Location l) {
        if (l == null) return null;
        List<Node> cand = new ArrayList<Node>();
        for (Node n : nodes.values())
            if (!n.zone.startsWith("gen:") && n.loc.getWorld() == l.getWorld()) cand.add(n);
        final Location from = l;
        Collections.sort(cand, new Comparator<Node>() {
            @Override public int compare(Node a, Node b) { return Double.compare(dist(a.loc, from), dist(b.loc, from)); }
        });
        int tried = 0;
        for (Node n : cand) {
            if (BridgeBot.voidGap(from, n.loc) <= 1) return n;
            if (++tried >= 10) break;
        }
        return nearestNode(l);
    }
}