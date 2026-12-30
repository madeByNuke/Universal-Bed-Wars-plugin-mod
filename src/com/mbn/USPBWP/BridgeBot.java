package com.mbn.USPBWP;

import net.minecraft.server.v1_8_R3.*;
import org.bukkit.Bukkit;
import org.bukkit.Effect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftZombie;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.ArrayDeque;
import java.util.Queue;

public class BridgeBot {

    // ------------------------------------------------------------------
    // TUNING
    // ------------------------------------------------------------------
    private static final int R = 4;                    // scan radius
    private static final int CEILING = -1;             // column height code: feet free, head blocked
    private static final double BRIDGE_STEP = 0.45;    // blocks per move while placing wool
    private static final double FAST_STEP = 0.62;      // blocks per move on long gaps
    private static final double WALK_STEP = 0.28;      // blocks per tick on solid ground / existing bridges
    private static final float PITCH = 85.0f;          // always look down
    private static final int MAX_DETOURS = 8;          // after this many sidesteps, tunnel instead
    private static final int STUCK_LIMIT_TICKS = 300;  // 15s without progress -> fallback
    private static final double FINISH_TRIGGER = 2.0;// start the jump this many blocks BEFORE the finish line (0 = exactly on it)
    private static final double JUMP_DISTANCE = 3.5;  // blocks jumped forward
    private static final double JUMP_HEIGHT = 1.0;    // peak height of the jump arc
    private static final int TURN_TICKS = 4;          // ticks for the 180 turn
    private static final int JUMP_TICKS = 10;         // ticks the jump lasts
    private static final int SLIDE_TICKS = 14;    // ticks of momentum slide after landing

    // ------------------------------------------------------------------
    // ENTRY POINT (same signature as before)
    // ------------------------------------------------------------------
    public static void startBridging(main plugin, TeamBot tb, Location startLoc, Location targetLoc, Zombie oldBot) {
        if (startLoc.distanceSquared(targetLoc) < 1.0) return;
        if (oldBot == null || !oldBot.isValid()) return;

        double hp = oldBot.getHealth();
        main.hideBot(oldBot);
        oldBot.remove();

        Zombie bridgeBot = plugin.spawnBot(tb, startLoc, null);
        bridgeBot.setHealth(Math.max(1.0, Math.min(hp, bridgeBot.getMaxHealth())));
        bridgeBot.setMetadata("is_bridging", new org.bukkit.metadata.FixedMetadataValue(plugin, true));
        bridgeBot.setTarget(null);

        EntityZombie nmsBot = ((CraftZombie) bridgeBot).getHandle();
        nmsBot.getNavigation().n();
        nmsBot.goalSelector.a();
        nmsBot.targetSelector.a();

        if (bridgeBot.getEquipment() != null) {
            bridgeBot.getEquipment().setItemInHand(tb.wool());
            bridgeBot.getEquipment().setItemInHandDropChance(0.0f);
        }

        int gap = voidGap(startLoc, targetLoc);
        boolean jump = canJump(startLoc, targetLoc);
        boolean reuse = !PlacedScan.route(startLoc, targetLoc).isEmpty();
        plugin.getLogger().info("[bridge] " + tb.key + " gap=" + gap + " -> "
                + (jump ? "sprint-jump" : gap >= 10 ? "fast-bridge" : "bridge"));
        if (jump && !reuse) {
            new SprintJumpTask(plugin, tb, bridgeBot, startLoc, targetLoc).runTaskTimer(plugin, 0L, 1L);
            return;
        }
        if (!reuse && gap >= 6 && shouldFireballJump(startLoc, targetLoc)) {
            new FireballJumpTask(plugin, tb, bridgeBot, startLoc, avoidShop(startLoc, targetLoc)).runTaskTimer(plugin, 0L, 1L);
            return;
        }
        BridgeTask task = new BridgeTask(plugin, tb, bridgeBot, startLoc, targetLoc);
        task.bridgeStep = gap >= 10 ? FAST_STEP : BRIDGE_STEP;
        task.runTaskTimer(plugin, 0L, 1L);
    }

    // ------------------------------------------------------------------
    // SCAN RESULT
    // ------------------------------------------------------------------
    public static class ScanResult {
        /** Column height per cell, indexed [forward + R][lateral + R]. See columnHeight(). */
        public final int[][] height = new int[R * 2 + 1][R * 2 + 1];
        /** Is there a solid block under the cell (at feetY - 1)? */
        public final boolean[][] floor = new boolean[R * 2 + 1][R * 2 + 1];
        /** Free blocks straight up from the bot's feet (max R). */
        public int headroom;
        /** Distance down to the first solid block under the bot (0 = nothing within R). */
        public int groundDepth;
        /** True if the next 3 cells ahead are an already-built, unobstructed bridge. */
        public boolean existingBridgeAhead;
        /** Signed lateral offset of the nearest free lane around an obstacle (0 = none within R). */
        public int clearLane;

        public int h(int forward, int lateral) {
            return height[forward + R][lateral + R];
        }

        public boolean floorAt(int forward, int lateral) {
            return floor[forward + R][lateral + R];
        }
    }

    /**
     * Scans the box around the bot.
     * forward = (hx, hz) heading axis, lateral = (-hz, hx). Positive lateral = lateral axis direction.
     */
    public static ScanResult scanEnvironment(Location at, int hx, int hz, int preferSign) {
        ScanResult r = new ScanResult();
        World w = at.getWorld();
        int bx = at.getBlockX(), by = at.getBlockY(), bz = at.getBlockZ();
        int lx = -hz, lz = hx;

        // Forward / back / sides + up (inside columnHeight) + floor
        for (int f = -R; f <= R; f++) {
            for (int l = -R; l <= R; l++) {
                int x = bx + hx * f + lx * l;
                int z = bz + hz * f + lz * l;
                r.floor[f + R][l + R] = isSolid(w, x, by - 1, z);
                r.height[f + R][l + R] = columnHeight(w, x, by, z);
            }
        }

        // Up: free blocks straight above the bot
        int free = 0;
        while (free < R && !isSolid(w, bx, by + free, bz)) free++;
        r.headroom = free;

        // Down: how far to the nearest ground
        for (int d = 1; d <= R; d++) {
            if (isSolid(w, bx, by - d, bz)) { r.groundDepth = d; break; }
        }

        // Existing bridge: next 3 cells have a floor and nothing in the way
        boolean line = true;
        for (int f = 1; f <= 3; f++) {
            if (!r.floorAt(f, 0) || r.h(f, 0) != 0) { line = false; break; }
        }
        r.existingBridgeAhead = line;

        r.clearLane = findLane(r, preferSign);
        return r;
    }

    /**
     * Height of the obstacle in a column, measured from the bot's feet level.
     * 0 = free, 1 = hop over, 2 = needs a step, 3 = too tall / won't fit (3+), CEILING = low ceiling.
     */
    private static int columnHeight(World w, int x, int feetY, int z) {
        int c = 0;
        while (c <= R && isSolid(w, x, feetY + c, z)) c++;
        if (c == 0) return isSolid(w, x, feetY + 1, z) ? CEILING : 0;
        if (c >= 3) return 3;
        // after climbing, the 2-tall body needs the block above the gap free too
        return isSolid(w, x, feetY + c + 1, z) ? 3 : c;
    }

    /** Nearest lateral lane (1..R blocks away) that is walkable sideways and free for the next 3 cells ahead. */
    private static int findLane(ScanResult r, int prefer) {
        int p = prefer >= 0 ? 1 : -1;
        for (int d = 1; d <= R; d++) {
            for (int sign : new int[]{p, -p}) {
                int s = sign * d;
                boolean ok = true;
                for (int i = 1; i <= d && ok; i++) {
                    if (r.h(0, sign * i) != 0) ok = false;       // path sideways must be clear
                }
                for (int f = 1; f <= 3 && ok; f++) {
                    if (r.h(f, s) != 0) ok = false;              // lane must be clear past the obstacle
                }
                if (ok) return s;
            }
        }
        return 0;
    }

    private static boolean isSolid(World w, int x, int y, int z) {
        return w.getBlockAt(x, y, z).getType().isSolid();
    }

    /** Number of cells with no floor along the line a -> b. */
    public static int voidGap(Location a, Location b) {
        World w = a.getWorld();
        double dx = b.getX() - a.getX(), dz = b.getZ() - a.getZ();
        int steps = Math.max(1, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz)));
        int y = (int) Math.floor(Math.min(a.getY(), b.getY()));
        int gap = 0;
        for (int i = 0; i <= steps; i++) {
            int x = (int) Math.floor(a.getX() + dx * i / steps), z = (int) Math.floor(a.getZ() + dz * i / steps);
            if (!isSolid(w, x, y - 1, z) && !isSolid(w, x, y - 2, z)) gap++;
        }
        return gap;
    }

    public static boolean canJump(Location a, Location b) {
        double dx = b.getX() - a.getX(), dz = b.getZ() - a.getZ(), dy = b.getY() - a.getY();
        return Math.sqrt(dx * dx + dz * dz) <= 6.0 && voidGap(a, b) <= 3 && dy <= 1.0 && dy >= -4.0;
    }

    /** Blocks needed for a lane a -> b with 'gap' cells missing. 0 = jumpable or already built. */
    public static int needFor(Location a, Location b, int gap) {
        double dx = Math.abs(b.getX() - a.getX()), dz = Math.abs(b.getZ() - a.getZ()), dy = b.getY() - a.getY();
        double h = Math.sqrt(dx * dx + dz * dz);
        if (h <= 6.0 && gap <= 3 && dy <= 1.0 && dy >= -4.0) return 0;     // sprint-jump
        if (gap == 0) return 0;                                             // already built
        double factor = h < 1 ? 1.0 : (dx + dz) / h;                        // diagonal bridges are built as an L
        int rise = Math.max(0, (int) Math.ceil(dy));
        return (int) Math.ceil(gap * factor) + rise + 4;
    }

    public static int neededBlocks(Location a, Location b) {
        return needFor(a, b, laneState(a, b)[0]);
    }

    /** One pass along a -> b: {cells without floor, cells blocked at feet/head height}. */
    public static int[] laneState(Location a, Location b) {
        World w = a.getWorld();
        double dx = b.getX() - a.getX(), dz = b.getZ() - a.getZ(), dy = b.getY() - a.getY();
        int steps = Math.max(1, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz)));
        int ys = (int) Math.floor(a.getY());
        int gap = 0, blocked = 0;
        for (int i = 1; i < steps; i++) {
            int x = (int) Math.floor(a.getX() + dx * i / steps), z = (int) Math.floor(a.getZ() + dz * i / steps);
            int yi = (int) Math.floor(a.getY() + dy * i / steps);
            int stand;
            if (isSolid(w, x, ys - 1, z)) stand = ys;
            else if (isSolid(w, x, yi - 1, z)) stand = yi;
            else if (isSolid(w, x, ys - 2, z)) stand = ys - 1;
            else if (isSolid(w, x, yi - 2, z)) stand = yi - 1;
            else { gap++; continue; }
            if (isSolid(w, x, stand, z) || isSolid(w, x, stand + 1, z)) blocked++;
        }
        return new int[]{gap, blocked};
    }

    /** Lane a -> b moved sideways by 'shift' blocks (across the main travel axis). */
    public static Location[] shiftLane(Location a, Location b, int shift) {
        Location a2 = a.clone(), b2 = b.clone();
        if (shift != 0) {
            boolean alongX = Math.abs(b.getX() - a.getX()) >= Math.abs(b.getZ() - a.getZ());
            if (alongX) { a2.add(0, 0, shift); b2.add(0, 0, shift); } else { a2.add(shift, 0, 0); b2.add(shift, 0, 0); }
        }
        return new Location[]{a2, b2};
    }

    public static boolean standable(Location l) {
        return isSolid(l.getWorld(), l.getBlockX(), l.getBlockY() - 1, l.getBlockZ());
    }

    /** Any block placed during the match within 2 blocks of the lane? (cheap: no world reads) */
    public static boolean corridorHasPlaced(Location a, Location b) {
        double dx = b.getX() - a.getX(), dz = b.getZ() - a.getZ();
        boolean alongX = Math.abs(dx) >= Math.abs(dz);
        int steps = Math.max(1, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz)));
        int yLo = (int) Math.floor(Math.min(a.getY(), b.getY())) - 2, yHi = (int) Math.floor(Math.max(a.getY(), b.getY())) + 1;
        for (int i = 1; i < steps; i++) {
            int x = (int) Math.floor(a.getX() + dx * i / steps), z = (int) Math.floor(a.getZ() + dz * i / steps);
            for (int l = -2; l <= 2; l++) {
                int cx = alongX ? x : x + l, cz = alongX ? z + l : z;
                for (int y = yLo; y <= yHi; y++) if (BlockTrack.has(cx, y, cz)) return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // BLOCK BREAKING
    // ------------------------------------------------------------------

    /** Edit this to restrict what the bot may break (e.g. only WOOL / WOOD / ENDER_STONE). */
    public static boolean isBreakable(Material m) {
        return m != Material.AIR
                && m != Material.BEDROCK
                && m != Material.BARRIER
                && m != Material.BED_BLOCK   // beds are handled by BlueBot, not by tunnelling
                && !m.name().contains("WATER")
                && !m.name().contains("LAVA");
    }

    private static final java.util.Map<java.util.UUID, Integer> STEP_GRACE = new java.util.HashMap<java.util.UUID, Integer>();

    /** How long a bot needs to break a block (ms). */
    public static long mineMs(Material m) {
        switch (m) {
            case GLASS: case STAINED_GLASS: return 500L;
            case WOOL: return 1000L;
            case WOOD: case ENDER_STONE: return 2000L;
            default: return 1500L;
        }
    }

    /** Breaks one block with swing animation + break particles/sound. Returns true if it was broken. */
    public static boolean breakBlock(Zombie bot, Block block) {
        Material type = block.getType();
        if (!isBreakable(type) || !BlockTrack.has(block)) return false;
        triggerArmSwing(bot);
        block.getWorld().playEffect(block.getLocation(), Effect.STEP_SOUND, type.getId());
        BlockTrack.breakAndDrop(block);
        return true;
    }

    // ------------------------------------------------------------------
    // THE BRIDGING TASK (state machine)
    // ------------------------------------------------------------------
    private static class BridgeTask extends BukkitRunnable {

        private enum Act { WALK, CLIMB, BRIDGE, STEP, BREAK }

        private final TeamBot tb;
        private final main plugin;
        private final Zombie bot;
        private final EntityZombie nms;
        private Location target;
        private final Location cur;
        private boolean primaryX;
        private Block brkBlock = null;
        private long brkStart = 0L;
        private int hx, hz;          // current heading (unit axis vector)
        private float yaw;           // bot yaw (faces AWAY from the heading, bridging backwards)

        // Phases: 0 = decide, 1 = execute (place / break), 2 = move / rise, 3 = buffer tick
        private int phase = 0;
        private Act act = Act.WALK;

        private double riseLeft = 0;                // remaining jump height
        private int sideLeft = 0, sideX = 0, sideZ = 0;  // active sidestep (cells left + direction)
        private int detours = 0;
        private final Queue<Block> breakQueue = new ArrayDeque<>();

        private double bestDist;
        private int stuckTicks = 0;
        private final java.util.LinkedList<Location> legs = new java.util.LinkedList<Location>();
        private int pieceTick = 0;
        private boolean done = false;
        private double bridgeStep = BRIDGE_STEP, startDist = 0, lastHp = 0;
        private boolean rush = false;
        private boolean faceFwd = false;   // true while just walking: face forward, no crouch
        private int baseY = Integer.MIN_VALUE;   // bridge level; never bridge a second layer above it
        private final int startFeetY;                  // elevation is counted from here
        private final boolean elevate;                 // this bridge builds stairs by itself
        private int flatLeft;                          // flat cells to place before the next rise
        private int riseX = Integer.MIN_VALUE, riseZ = Integer.MIN_VALUE;
        private static final int ELEV_MAX = 6;         // max blocks a bridge climbs by itself
        private int travelSign;          // +1 / -1 direction of travel on the primary axis
        private float pitch = PITCH;
        private int jumpPhase = 0;             // 0 = none, 1 = turning, 2 = jumping
        private int jumpTick = 0;
        private float turnFrom;
        private double jumpStartX, jumpStartY, jumpStartZ, jumpEndX, jumpEndZ;

        private double stepNow() { return Math.min(0.85, bridgeStep * (rush ? 1.3 : 1.0)); }

        /** Enemy close or we got hit: fight, unless we're nearly across and healthy (then speed-bridge to the end). */
        private boolean threatened() {
            boolean hit = bot.getHealth() < lastHp - 0.1;
            lastHp = bot.getHealth();
            if (tb.bridgeImmune()) return false;   // just resumed after a fight: keep bridging for a few seconds
            if (!hit && !tb.enemyWithin(bot, 4.5)) { rush = false; return false; }
            double prog = startDist <= 0 ? 1.0 : 1.0 - hDist() / startDist;
            if (prog >= 0.6 && bot.getHealth() >= 8.0) { rush = true; return false; }
            return true;
        }

        /** Out of wool: step back onto the last block and walk back to the bridge start (it will buy blocks there). */
        private void abortNoBlocks() {
            cur.subtract(hx * 0.7, 0, hz * 0.7);
            done = true;
            jumpPhase = 0;
            setBotCrouchPacket(bot, false);
            double hp = bot.getHealth();
            Location at = cur.clone();
            at.setYaw(yaw + 180f);
            at.setPitch(0f);
            main.hideBot(bot);
            bot.remove();
            Zombie nb = plugin.spawnBot(tb, at, null);
            nb.setHealth(Math.max(1.0, Math.min(hp, nb.getMaxHealth())));
            tb.bridgeOutOfBlocks();
            cancel();
        }

        BridgeTask(main plugin, TeamBot tb, Zombie bot, Location start, Location target) {
            this.tb = tb;
            this.plugin = plugin;
            this.bot = bot;
            this.nms = ((CraftZombie) bot).getHandle();
            this.target = target;
            this.cur = start.clone();

            double dx = target.getX() - start.getX();
            double dz = target.getZ() - start.getZ();
            this.primaryX = Math.abs(dx) >= Math.abs(dz);
            this.travelSign = (primaryX ? dx : dz) >= 0 ? 1 : -1;
            this.bestDist = hDist();
            this.startDist = this.bestDist;
            this.lastHp = bot.getHealth();
            this.startFeetY = start.getBlockY();
            this.elevate = Math.random() < (tb.pers == TeamBot.Personality.AGGRESSIVE ? 0.85 : 0.35);
            this.flatLeft = (int) (Math.random() * 5);
            updateHeading();
            this.yaw = headingYaw();

            Location setup = cur.clone();
            setup.setYaw(yaw);
            setup.setPitch(PITCH);
            bot.teleport(setup);
            hold();
        }

        private void retarget(Location t) {
            target = t;
            double dx = t.getX() - cur.getX(), dz = t.getZ() - cur.getZ();
            primaryX = Math.abs(dx) >= Math.abs(dz);
            travelSign = (primaryX ? dx : dz) >= 0 ? 1 : -1;
            bestDist = startDist = Math.hypot(dx, dz);
            stuckTicks = 0;
        }

        private int scanTick = 0;

        private void abortForFight() {
            done = true;
            jumpPhase = 0;
            setBotCrouchPacket(bot, false);
            double hp = bot.getHealth();
            Location at = cur.clone();
            at.setYaw(yaw + 180f);
            at.setPitch(0f);
            main.hideBot(bot);
            bot.remove();
            Zombie nb = plugin.spawnBot(tb, at, null);
            nb.setHealth(Math.max(1.0, Math.min(hp, nb.getMaxHealth())));
            tb.bridgeInterrupted();
            cancel();
        }

        // ---------------- main loop ----------------
        @Override
        public void run() {
            if (bot == null || !bot.isValid() || bot.isDead()) {
                cancel();
                return;
            }

            hold();

            if (bot.getTicksLived() % 4 == 0) breakSuffocating(bot);
            if (jumpPhase == 0 && (++scanTick & 1) == 0
                    && (!bot.hasMetadata("is_bridging") || threatened())) {
                abortForFight();
                return;
            }

            if (jumpPhase != 0) { runJump(); return; }
            if (phase == 0 && crossedFinishLine()) { startJump(); return; }
            if (isStuck()) { finish(true); return; }

            switch (phase) {
                case 0: decide(); break;
                case 1: execute(); break;
                case 2: afterExecute(); break;
                default: phase = 0; break;
            }

            if (done) return;
            updateBotLookPackets(bot, viewYaw(), viewPitch());
        }

        // ---------------- phase 0: scan + decide ----------------
        private void decide() {
            // A jump in progress always finishes first
            if (riseLeft > 0) {
                act = Act.CLIMB;
                move(WALK_STEP);
                return;
            }
            if (legs.isEmpty() && hDist() <= 8) {               // above the target island: drop down
                Location g = PlacedScan.ground(cur);
                if (g != null && Math.abs(g.getY() - target.getY()) <= 3) { finishAt(g, false, null); return; }
            }
            if (!legs.isEmpty()) {
                if (hDist() <= 0.75) retarget(legs.removeFirst());
            } else if (pieceTick % 8 == 0) {
                java.util.List<Location> r = PlacedScan.route(cur, target);
                if (!r.isEmpty()) { r.add(target); retarget(r.remove(0)); legs.addAll(r); }
            }
            pieceTick++;

        // target is higher and we're next to it: jump + place blocks under ourselves to reach it
            if (target.getY() - cur.getY() >= 1.5 && hDist() <= 2.6 && tb.blocks > 0 && cur.getBlockY() - startFeetY < 16
                    && isSolid(cur.getWorld(), cur.getBlockX(), cur.getBlockY() - 1, cur.getBlockZ())
                    && !isSolid(cur.getWorld(), cur.getBlockX(), cur.getBlockY() + 1, cur.getBlockZ())
                    && !isSolid(cur.getWorld(), cur.getBlockX(), cur.getBlockY() + 2, cur.getBlockZ())) {
                act = Act.STEP; phase = 1; setBotCrouchPacket(bot, true);
                return;
            }
            updateHeading();
            if (hx == 0 && hz == 0) { startJump(); return; }
            yaw = headingYaw();

            // Keep breaking until the tunnel cell is clear
            if (!breakQueue.isEmpty()) {
                act = Act.BREAK;
                phase = 1;
                return;
            }

            ScanResult scan = scanEnvironment(cur, hx, hz, preferredSide());
            boolean floorHere = isSolid(cur.getWorld(), cur.getBlockX(), cur.getBlockY() - 1, cur.getBlockZ());
            // ---- an existing placed bridge is just below us: step down onto it, never build a layer on top ----
            if (baseY == Integer.MIN_VALUE) baseY = cur.getBlockY();
            if (!isSolid(cur.getWorld(), cur.getBlockX(), cur.getBlockY() - 1, cur.getBlockZ())) {
                int drop = 0;
                for (int d = 2; d <= 4 && drop == 0; d++)
                    if (BlockTrack.has(cur.getBlockX(), cur.getBlockY() - d, cur.getBlockZ())) drop = d - 1;
                if (drop > 0) {
                    cur.add(0, -drop, 0);
                    baseY = Math.min(baseY, cur.getBlockY());
                    act = Act.WALK;
                    faceFwd = true;
                    move(WALK_STEP);
                    return;
                }
            }
            boolean walking = floorHere || scan.existingBridgeAhead;
            double step = walking ? WALK_STEP : stepNow();
            boolean crossing = willCross(step);
            int ahead = scan.h(1, 0);

            // ---- obstacle reactions (only when we are about to enter the obstacle's cell) ----
            if (crossing && ahead != 0) {
                if (ahead == CEILING) {
                    if (queueAhead(1, 1)) { act = Act.BREAK; phase = 1; }
                    return;
                }
                if (ahead <= 2 && scan.headroom >= 3) {
                    if (ahead == 1) {                       // 1 block: jump over
                        riseLeft = 1.0;
                        act = Act.CLIMB;
                        move(step);
                    } else {                                // 2 blocks: place a step under ourselves
                        act = Act.STEP;
                        phase = 1;
                        setBotCrouchPacket(bot, true);
                    }
                    return;
                }
                avoid(scan);                                // 3+ (or no room to climb)
                return;
            }
            if (crossing && ahead == 0 && floorHere && !scan.floorAt(1, 0) && wantRise(scan)) {
                riseX = cur.getBlockX(); riseZ = cur.getBlockZ();
                act = Act.STEP; phase = 1; setBotCrouchPacket(bot, true);
                return;
            }

            // ---- floor handling ----
            if (!walking) {
                act = Act.BRIDGE;
                phase = 1;
                setBotCrouchPacket(bot, true);
                return;
            }

            act = Act.WALK;                                 // solid floor or existing bridge: just walk
            faceFwd = true;
            setBotCrouchPacket(bot, false);
            move(WALK_STEP);
        }

        /** Should this cell become a step up? Random stairs (max ELEV_MAX) or a climb toward a higher target. */
        private boolean wantRise(ScanResult scan) {
            if (scan.headroom < 3 || tb.blocks < 2) return false;
            if (cur.getBlockX() == riseX && cur.getBlockZ() == riseZ) return false;     // one rise per cell = stairs, not a tower
            int up = cur.getBlockY() - startFeetY;
            double need = target.getY() - cur.getY();
            if (need >= 1.5) return up < 16 && (hDist() <= need * 1.5 + 2.0 || Math.random() < 0.4);
            if (!elevate || up >= ELEV_MAX || hDist() < 5.0) return false;
            if (flatLeft > 0) { flatLeft--; return false; }
            flatLeft = (int) (Math.random() * 5);                                        // 0-4 flat cells before the next rise
            return true;
        }

        /** 3+ block obstacle: sidestep around it if a lane exists, otherwise tunnel. */
        private void avoid(ScanResult scan) {
            if (scan.clearLane != 0 && detours < MAX_DETOURS) {
                detours++;
                int sgn = Integer.signum(scan.clearLane);
                sideLeft = Math.abs(scan.clearLane);
                sideX = sgn * (-hz);
                sideZ = sgn * hx;
                return; // heading switches on the next decide()
            }
            // Surrounded: break the 2 blocks directly in front (feet + head)
            if (queueAhead(0, 1)) {
                act = Act.BREAK;
                phase = 1;
            }
            // If nothing is breakable the stuck timer will trigger the fallback.
        }

        // ---------------- phase 1: place / break ----------------
        private void execute() {
            faceFwd = false;   // placing or breaking = bridge pose
            World w = cur.getWorld();
            int bx = cur.getBlockX(), by = cur.getBlockY(), bz = cur.getBlockZ();

            switch (act) {
                case BRIDGE: {
                    Block b = w.getBlockAt(bx, by - 1, bz);
                    if (!b.getType().isSolid()) {
                        if (tb.blocks <= 0) { abortNoBlocks(); return; }
                        placeWool(b);
                    }
                    triggerArmSwing(bot);
                    break;
                }
                case STEP: {
                    STEP_GRACE.put(bot.getUniqueId(), bot.getTicksLived() + 12);
                    Block b = w.getBlockAt(bx, by, bz);
                    if (!b.getType().isSolid()) {
                        if (tb.blocks <= 0) { abortNoBlocks(); return; }
                        placeWool(b);
                    }
                    triggerArmSwing(bot);
                    break;
                }
                case BREAK: {
                    Block b = breakQueue.peek();
                    if (b != null) {
                        long nowMs = System.currentTimeMillis();
                        if (brkBlock == null || !brkBlock.equals(b)) { brkBlock = b; brkStart = nowMs; }
                        triggerArmSwing(bot);
                        if (nowMs - brkStart >= mineMs(b.getType())) { breakBlock(bot, b); breakQueue.poll(); brkBlock = null; }
                    }
                    break;
                }
                default:
                    break;
            }
            phase = 2;
        }

        // ---------------- phase 2: move / rise ----------------
        private void afterExecute() {
            switch (act) {
                case BRIDGE:
                    setBotCrouchPacket(bot, false);
                    move(stepNow());
                    break;
                case STEP:
                    setBotCrouchPacket(bot, false);
                    cur.add(0, 1, 0);                    // stand on the step; next decide() sees a 1-block climb
                    hold();
                    sendTeleportPacket(bot, cur);
                    break;
                default:
                    break;
            }
            phase = 3;
        }

        // ---------------- movement helpers ----------------
        private void move(double step) {
            int ox = cur.getBlockX(), oz = cur.getBlockZ();

            cur.add(hx * step, 0, hz * step);
            if (riseLeft > 0) {
                double r = Math.min(0.5, riseLeft);
                cur.add(0, r, 0);
                riseLeft -= r;
            }
            if (sideLeft > 0 && (cur.getBlockX() != ox || cur.getBlockZ() != oz)) sideLeft--;

            hold();
            sendTeleportPacket(bot, cur);
        }

        private boolean willCross(double step) {
            int nx = (int) Math.floor(cur.getX() + hx * step);
            int nz = (int) Math.floor(cur.getZ() + hz * step);
            return nx != cur.getBlockX() || nz != cur.getBlockZ();
        }

        private float viewYaw() { return faceFwd ? yaw + 180f : yaw; }
        private float viewPitch() { return faceFwd ? 0f : pitch; }

        /** Keeps the NMS entity exactly where we want it (no gravity drift). */
        private void hold() {
            nms.motX = 0;
            nms.motY = 0;
            nms.motZ = 0;
            nms.fallDistance = 0f;
            nms.setLocation(cur.getX(), cur.getY(), cur.getZ(), viewYaw(), viewPitch());
        }

        private void updateHeading() {
            if (sideLeft > 0) { hx = sideX; hz = sideZ; return; }

            double dx = target.getX() - cur.getX();
            double dz = target.getZ() - cur.getZ();
            double major = primaryX ? dx : dz;
            double minor = primaryX ? dz : dx;

            boolean useX;
            double v;
            if (Math.abs(major) >= 0.5)      { useX = primaryX;  v = major; }
            else if (Math.abs(minor) >= 0.5) { useX = !primaryX; v = minor; }
            else { hx = 0; hz = 0; return; }

            int s = v > 0 ? 1 : -1;
            hx = useX ? s : 0;
            hz = useX ? 0 : s;
        }

        /** Bot faces AWAY from its travel direction (it bridges backwards). */
        private float headingYaw() {
            return (float) Math.toDegrees(Math.atan2(hx, -hz));
        }

        /** Which lateral side to try first when going around an obstacle (the side nearer the target). */
        private int preferredSide() {
            double dx = target.getX() - cur.getX();
            double dz = target.getZ() - cur.getZ();
            double dot = dx * (-hz) + dz * hx;
            return dot >= 0 ? 1 : -1;
        }

        private boolean queueAhead(int fromK, int toK) {
            World w = cur.getWorld();
            int x = cur.getBlockX() + hx;
            int z = cur.getBlockZ() + hz;
            int y = cur.getBlockY();
            for (int k = fromK; k <= toK; k++) {
                Block b = w.getBlockAt(x, y + k, z);
                if (b.getType().isSolid() && isBreakable(b.getType()) && BlockTrack.has(b)) breakQueue.add(b);
            }
            return !breakQueue.isEmpty();
        }

        private void placeWool(Block b) {
            Material cm = b.getType();
            if (cm != Material.AIR && !cm.name().contains("WATER") && !cm.name().contains("LAVA") && !BlockTrack.has(b)) return;   // never overwrite arena blocks
            tb.blocks--;
            b.setType(Material.WOOL);
            b.setData(tb.team.wool); BlockTrack.add(b);
            b.getWorld().playSound(b.getLocation(), Sound.DIG_WOOL, 1.0f, 1.0f);
        }

        // ---------------- end conditions ----------------
        private double hDist() {
            double dx = target.getX() - cur.getX();
            double dz = target.getZ() - cur.getZ();
            return Math.sqrt(dx * dx + dz * dz);
        }

        private boolean arrived() {
            double dx = target.getX() - cur.getX();
            double dz = target.getZ() - cur.getZ();
            return dx * dx + dz * dz <= 2.0 && Math.abs(target.getY() - cur.getY()) <= 2.0;
        }

        private boolean isStuck() {
            double d = hDist();
            if (d < bestDist - 0.2) { bestDist = d; stuckTicks = 0; }
            else stuckTicks++;
            return stuckTicks > STUCK_LIMIT_TICKS;
        }

        // ---------------- finish line + jump ----------------
        /** Finish line = the straight line through the target on the primary axis. Y and lateral position are ignored. */
        private boolean crossedFinishLine() {
            if (!legs.isEmpty()) return false;
            if (sideLeft > 0 || riseLeft > 0) return false;
            if (target.getY() - cur.getY() >= 1.5 && tb.blocks > 0 && cur.getBlockY() - startFeetY < 16) return false;   // climb first, then jump
            double remaining = (primaryX ? target.getX() - cur.getX() : target.getZ() - cur.getZ()) * travelSign;
            double lateral = Math.abs(primaryX ? target.getZ() - cur.getZ() : target.getX() - cur.getX());
            if (remaining <= FINISH_TRIGGER && lateral <= 2.0) return true;
            return remaining <= 0 && lateral <= 8.0
                    && isSolid(cur.getWorld(), cur.getBlockX(), cur.getBlockY() - 1, cur.getBlockZ());
        }

        private void startJump() {
            setBotCrouchPacket(bot, false);
            breakQueue.clear();
            hx = primaryX ? travelSign : 0;
            hz = primaryX ? 0 : travelSign;
            turnFrom = yaw;
            jumpStartX = cur.getX();
            jumpStartY = cur.getY();
            jumpStartZ = cur.getZ();
            // aim the jump at the target's block centre (never further than JUMP_DISTANCE)
            double[] ld = safeLanding(target, jumpStartX, jumpStartZ);   // best safe cell within 2 blocks of the target
            if (ld != null) { jumpEndX = ld[0]; jumpEndZ = ld[1]; }
            else {
                double ex = Math.floor(target.getX()) + 0.5, ez = Math.floor(target.getZ()) + 0.5;
                double jdx = ex - jumpStartX, jdz = ez - jumpStartZ;
                double jd = Math.sqrt(jdx * jdx + jdz * jdz);
                if (jd > JUMP_DISTANCE) { ex = jumpStartX + jdx / jd * JUMP_DISTANCE; ez = jumpStartZ + jdz / jd * JUMP_DISTANCE; }
                jumpEndX = ex; jumpEndZ = ez;
            }
            jumpTick = 0;
            jumpPhase = faceFwd ? 2 : 1;
        }

        private void runJump() {
            jumpTick++;
            if (jumpPhase == 1) {
                // turn 180 to face forward and look straight
                float t = Math.min(1f, jumpTick / (float) TURN_TICKS);
                yaw = turnFrom + 180f * t;
                pitch = PITCH * (1f - t);
                if (t >= 1f) { jumpPhase = 2; jumpTick = 0; }
            } else {
                double t = Math.min(1.0, jumpTick / (double) JUMP_TICKS);
                cur.setX(jumpStartX + (jumpEndX - jumpStartX) * t);
                cur.setZ(jumpStartZ + (jumpEndZ - jumpStartZ) * t);
                cur.setY(jumpStartY + 4 * JUMP_HEIGHT * t * (1 - t));
                if (t >= 1.0) { finishJump(); return; }
            }
            hold();
            sendTeleportPacket(bot, cur);
            updateBotLookPackets(bot, viewYaw(), viewPitch());
        }

        private void finishJump() {
            World w = cur.getWorld();
            int x = cur.getBlockX(), z = cur.getBlockZ();
            int startY = (int) Math.floor(jumpStartY);
            Location land = cur.clone();
            land.setY(jumpStartY); // fallback: gravity takes over
            for (int y = startY + 2; y >= startY - 6; y--) {
                if (isSolid(w, x, y, z) && !isSolid(w, x, y + 1, z) && !isSolid(w, x, y + 2, z)) {
                    land.setY(y + 1);
                    break;
                }
            }
            land.setYaw(viewYaw());
            land.setPitch(0f);

            // Per-tick speed of the jump's last step, capped
            LandingMomentum m = slide(land, hx, hz, viewYaw(), 0.2);   // null if there isn't solid floor to slide on
            finishAt(land, false, m);
        }

        private void finish(boolean forced) {
            finishAt(target, forced, null);
        }

        private void finishAt(Location spawnAt, boolean forced, LandingMomentum momentum) {
            done = true;
            jumpPhase = 0;
            setBotCrouchPacket(bot, false);
            double hp = bot.getHealth();               // damage taken or healing done while bridging
            main.hideBot(bot);
            bot.remove();
            Zombie nb = plugin.spawnBot(tb, spawnAt, momentum);
            nb.setHealth(Math.max(1.0, Math.min(hp, nb.getMaxHealth())));
            tb.resumeRoute();
            cancel();
        }
    }

    // ------------------------------------------------------------------
    // PACKET HELPERS (unchanged behaviour)
    // ------------------------------------------------------------------

    /** If a placed block is inside the bot's head or feet, break it. Arena blocks are never touched. */
    public static boolean breakSuffocating(Zombie z) {
        if (z == null || !z.isValid() || z.isDead()) return false;
        Integer gr = STEP_GRACE.get(z.getUniqueId());
        if (gr != null && z.getTicksLived() < gr) return false;     // we just placed a step: don't smash it
        boolean broke = false;
        Location eye = z.getEyeLocation();
        World w = eye.getWorld();
        for (int i = 0; i < 4; i++) {                                        // the 4 head corners the game checks for suffocation
            double ox = (i & 1) == 0 ? -0.24 : 0.24, oz = (i & 2) == 0 ? -0.24 : 0.24;
            Block b = w.getBlockAt((int) Math.floor(eye.getX() + ox), (int) Math.floor(eye.getY()), (int) Math.floor(eye.getZ() + oz));
            if (b.getType().isSolid() && BlockTrack.has(b)) { smash(z, b); broke = true; }
        }
        Block f = z.getLocation().getBlock();
        if (f.getType().isSolid() && BlockTrack.has(f)) { smash(z, f); broke = true; }
        return broke;
    }

    private static Location avoidShop(Location start, Location t) {
        java.util.List<Location> shops = new java.util.ArrayList<Location>(BlueNavigator.shops.values());
        for (String k : Arena.teams.keySet()) shops.add(Arena.upgradeShop(k, t.getWorld()));
        for (Location s : shops) {
            if (Math.hypot(t.getX() - s.getX(), t.getZ() - s.getZ()) >= 3 || Math.abs(t.getY() - s.getY()) >= 4) continue;
            double dx = start.getX() - s.getX(), dz = start.getZ() - s.getZ(), n = Math.hypot(dx, dz);
            if (n < 0.1) continue;
            return new Location(t.getWorld(), s.getX() + dx / n * 4, t.getY(), s.getZ() + dz / n * 4, t.getYaw(), 0f);
        }
        return t;
    }

    private static void smash(Zombie z, Block b) {
        triggerArmSwing(z);
        b.getWorld().playEffect(b.getLocation(), Effect.STEP_SOUND, b.getType().getId());
        BlockTrack.breakAndDrop(b);
    }

    private static void triggerArmSwing(Zombie bot) {
        try {
            PacketPlayOutAnimation packet = new PacketPlayOutAnimation();
            java.lang.reflect.Field aField = PacketPlayOutAnimation.class.getDeclaredField("a");
            aField.setAccessible(true);
            aField.set(packet, bot.getEntityId());
            java.lang.reflect.Field bField = PacketPlayOutAnimation.class.getDeclaredField("b");
            bField.setAccessible(true);
            bField.set(packet, 0); // 0 = swing arm

            for (Player p : Bukkit.getOnlinePlayers()) {
                ((CraftPlayer) p).getHandle().playerConnection.sendPacket(packet);
            }
        } catch (Exception ignored) {}
    }

    private static void sendTeleportPacket(Zombie bot, Location loc) {
        try {
            EntityZombie n = ((CraftZombie) bot).getHandle();
            PacketPlayOutEntityTeleport packet = new PacketPlayOutEntityTeleport(
                    bot.getEntityId(),
                    MathHelper.floor(loc.getX() * 32.0D),
                    MathHelper.floor(loc.getY() * 32.0D),
                    MathHelper.floor(loc.getZ() * 32.0D),
                    (byte) ((int) (n.yaw * 256.0F / 360.0F)),
                    (byte) ((int) (n.pitch * 256.0F / 360.0F)),
                    true
            );
            for (Player p : Bukkit.getOnlinePlayers()) {
                ((CraftPlayer) p).getHandle().playerConnection.sendPacket(packet);
            }
        } catch (Exception ignored) {}
    }

    private static void updateBotLookPackets(Zombie bot, float yaw, float pitch) {
        try {
            net.minecraft.server.v1_8_R3.Entity nmsEntity =
                    ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftEntity) bot).getHandle();
            byte encodedYaw = (byte) ((int) (yaw * 256.0F / 360.0F));
            byte encodedPitch = (byte) ((int) (pitch * 256.0F / 360.0F));

            PacketPlayOutEntity.PacketPlayOutEntityLook lookPacket =
                    new PacketPlayOutEntity.PacketPlayOutEntityLook(bot.getEntityId(), encodedYaw, encodedPitch, true);
            PacketPlayOutEntityHeadRotation headPacket = new PacketPlayOutEntityHeadRotation(nmsEntity, encodedYaw);

            for (Player p : Bukkit.getOnlinePlayers()) {
                PlayerConnection conn = ((CraftPlayer) p).getHandle().playerConnection;
                conn.sendPacket(lookPacket);
                conn.sendPacket(headPacket);
            }
        } catch (Exception ignored) {}
    }

    private static void setBotCrouchPacket(Zombie bot, boolean crouched) {
        try {
            DataWatcher dw = new DataWatcher(null);
            byte b0 = 0;
            if (crouched) {
                b0 = (byte) (b0 | 0x02);
            }
            dw.a(0, b0);

            PacketPlayOutEntityMetadata packet = new PacketPlayOutEntityMetadata(bot.getEntityId(), dw, true);
            for (Player p : Bukkit.getOnlinePlayers()) {
                ((CraftPlayer) p).getHandle().playerConnection.sendPacket(packet);
            }
        } catch (Exception ignored) {}
    }

    /** After 1 min of play, gaps under 20 blocks: 35% chance the bridge bot fireball-jumps instead of bridging. */
    private static boolean shouldFireballJump(Location a, Location b) {
        if (Game.playingSince <= 0 || System.currentTimeMillis() - Game.playingSince < 300000L) return false;
        double dx = b.getX() - a.getX(), dz = b.getZ() - a.getZ();
        if (Math.sqrt(dx * dx + dz * dz) >= 20.0) return false;
        return Math.random() < Difficulty.current.fbJumpPct / 100.0;
    }

    /** Landing slide, but only if there is solid, unobstructed floor for the next 4 blocks. Otherwise no slide. */
    /** Nearest solid, free-headroom cell within 2 blocks of the target that the jump can reach. Null if none. */
    private static double[] safeLanding(Location target, double fx, double fz) {
        World w = target.getWorld();
        int tx = target.getBlockX(), ty = target.getBlockY(), tz = target.getBlockZ();
        double best = Double.MAX_VALUE;
        double[] out = null;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int x = tx + dx, z = tz + dz;
                boolean ok = false;
                for (int y = ty + 1; y >= ty - 2 && !ok; y--)
                    ok = isSolid(w, x, y - 1, z) && !isSolid(w, x, y, z) && !isSolid(w, x, y + 1, z);
                if (!ok) continue;
                double cx = x + 0.5, cz = z + 0.5;
                if (Math.sqrt((cx - fx) * (cx - fx) + (cz - fz) * (cz - fz)) > JUMP_DISTANCE) continue;
                double d = dx * dx + dz * dz;                       // prefer the cell closest to the real target
                if (d < best) { best = d; out = new double[]{cx, cz}; }
            }
        }
        return out;
    }

    /** Fireball-jump straight from start to target (used by the stuck watchdog). */
    public static void fireballJump(main plugin, TeamBot tb, Location start, Location target, Zombie oldBot) {
        target = avoidShop(start, target);
        if (oldBot == null || !oldBot.isValid()) return;
        double hp = oldBot.getHealth();
        main.hideBot(oldBot);
        oldBot.remove();

        Zombie b = plugin.spawnBot(tb, start, null);
        b.setHealth(Math.max(1.0, Math.min(hp, b.getMaxHealth())));
        b.setMetadata("is_bridging", new org.bukkit.metadata.FixedMetadataValue(plugin, true));
        b.setTarget(null);
        EntityZombie nms = ((CraftZombie) b).getHandle();
        nms.getNavigation().n();
        nms.goalSelector.a();
        nms.targetSelector.a();
        new FireballJumpTask(plugin, tb, b, start, target).runTaskTimer(plugin, 0L, 1L);
    }

    /** Landing slide, but only if there is solid, unobstructed floor for the next 4 blocks. Otherwise no slide. */
    private static LandingMomentum slide(Location at, double ux, double uz, float yaw, double speed) {
        World w = at.getWorld();
        int fy = at.getBlockY() - 1;
        for (int k = 1; k <= 4; k++) {
            int x = (int) Math.floor(at.getX() + ux * k), z = (int) Math.floor(at.getZ() + uz * k);
            if (!isSolid(w, x, fy, z) || isSolid(w, x, fy + 1, z)) return null;
        }
        return new LandingMomentum(yaw, 0f, ux * speed, uz * speed, SLIDE_TICKS);
    }

    private static class SprintJumpTask extends BukkitRunnable {
        private final main plugin;
        private final TeamBot tb;
        private final Zombie bot;
        private final Location start, end;
        private final float yaw;
        private final double ux, uz;
        private final int total;
        private int tick = 0;

        SprintJumpTask(main plugin, TeamBot tb, Zombie bot, Location start, Location target) {
            this.plugin = plugin; this.tb = tb; this.bot = bot;
            this.start = start.clone(); this.end = target.clone();
            double dx = target.getX() - start.getX(), dz = target.getZ() - start.getZ();
            double d = Math.sqrt(dx * dx + dz * dz);
            ux = d > 0 ? dx / d : 0; uz = d > 0 ? dz / d : 0;
            yaw = (float) Math.toDegrees(Math.atan2(-ux, uz));
            total = Math.max(8, (int) (d / 0.5) + 2);
            if (bot.getEquipment() != null) bot.getEquipment().setItemInHand(tb.swordItem());
        }

        @Override
        public void run() {
            if (bot == null || !bot.isValid() || bot.isDead()) { cancel(); return; }
            tick++;
            double t = Math.min(1.0, tick / (double) total);
            double x = start.getX() + (end.getX() - start.getX()) * t;
            double z = start.getZ() + (end.getZ() - start.getZ()) * t;
            double y = start.getY() + (end.getY() - start.getY()) * t + 4.4 * t * (1.0 - t);   // ~1.1 block arc
            bot.teleport(new Location(start.getWorld(), x, y, z, yaw, 0f));
            ((CraftZombie) bot).getHandle().fallDistance = 0f;
            if (t >= 1.0) land();
        }

        private void land() {
            double hp = bot.getHealth();
            main.hideBot(bot);
            bot.remove();
            LandingMomentum m = slide(end, ux, uz, yaw, 0.3);
            Zombie nb = plugin.spawnBot(tb, end, m);
            nb.setHealth(Math.max(1.0, Math.min(hp, nb.getMaxHealth())));
            tb.resumeRoute();
            cancel();
        }
    }

    private static class FireballJumpTask extends BukkitRunnable {
        private static final int WINDUP = 8;       // ticks looking down before the "throw"
        private final main plugin;
        private final TeamBot tb;
        private final Zombie bot;
        private final Location start;
        private final Location end;                // landing spot (may be PAST the destination)
        private final float yaw;
        private final int total;
        private final double height;
        private int tick = 0;

        FireballJumpTask(main plugin, TeamBot tb, Zombie bot, Location start, Location target) {
            this.plugin = plugin; this.tb = tb; this.bot = bot; this.start = start.clone();
            double dx = target.getX() - start.getX(), dz = target.getZ() - start.getZ();
            double d = Math.sqrt(dx * dx + dz * dz);
            double ux = d > 0 ? dx / d : 0, uz = d > 0 ? dz / d : 0;
            this.yaw = (float) Math.toDegrees(Math.atan2(-ux, uz));

            // overshoot up to 3 blocks past the destination, but only onto safe ground
            World w = target.getWorld();
            Location e = target.clone();
            for (int k = 3; k >= 1; k--) {
                double ex = target.getX() + ux * k, ez = target.getZ() + uz * k;
                int bx = (int) Math.floor(ex), bz = (int) Math.floor(ez), by = target.getBlockY();
                if (w.getBlockAt(bx, by - 1, bz).getType().isSolid()
                        && !w.getBlockAt(bx, by, bz).getType().isSolid()
                        && !w.getBlockAt(bx, by + 1, bz).getType().isSolid()) {
                    e = new Location(w, ex, target.getY(), ez);
                    break;
                }
            }
            e.setYaw(yaw);
            this.end = e;
            double fd = Math.sqrt(Math.pow(e.getX() - start.getX(), 2) + Math.pow(e.getZ() - start.getZ(), 2));
            this.total = Math.max(16, Math.min(28, (int) fd + 10));
            this.height = 2.0 + 0.12 * fd;
        }

        @Override
        public void run() {
            if (bot == null || !bot.isValid() || bot.isDead()) { cancel(); return; }
            EntityZombie nms = ((CraftZombie) bot).getHandle();

            if (tick < WINDUP) {                                   // wind-up: look down, fireball in hand
                if (tick == 0 && bot.getEquipment() != null)
                    bot.getEquipment().setItemInHand(new org.bukkit.inventory.ItemStack(Material.FIREBALL));
                Location l = start.clone(); l.setYaw(yaw); l.setPitch(90f);
                bot.teleport(l);
                if (tick == WINDUP - 2) triggerArmSwing(bot);
                tick++;
                return;
            }

            int i = tick - WINDUP;
            if (i == 0) {                                          // the "explosion" under its feet
                Location fx = bot.getLocation();
                fx.getWorld().playEffect(fx, org.bukkit.Effect.EXPLOSION_LARGE, 0);
                fx.getWorld().playSound(fx, org.bukkit.Sound.EXPLODE, 1.0f, 1.0f);
                bot.setHealth(Math.max(1.0, bot.getHealth() - 4.0));   // 4 dmg, never lethal
                bot.playEffect(org.bukkit.EntityEffect.HURT);
                plugin.blastBlocks(fx.clone().add(0, 0.2, 0), 2.8);   // damages nearby wool/planks like a real fireball
                plugin.blastKnockback(fx, bot, bot);                  // pushes nearby players and bots (not the jumper itself)
            }
            if (i >= total) { land(); return; }

            double t = (i + 1.0) / total;
            double x = start.getX() + (end.getX() - start.getX()) * t;
            double z = start.getZ() + (end.getZ() - start.getZ()) * t;
            double y = start.getY() + (end.getY() - start.getY()) * t + 4.0 * height * t * (1.0 - t);
            Location l = new Location(start.getWorld(), x, y, z, yaw, 10f);
            bot.teleport(l);
            nms.fallDistance = 0f;
            tick++;
        }

        private void land() {
            double hp = bot.getHealth();
            main.hideBot(bot);
            bot.remove();
            Zombie nb = plugin.spawnBot(tb, end, null);
            nb.setHealth(Math.max(1.0, Math.min(hp, nb.getMaxHealth())));
            tb.resumeRoute();       // counts as arrived at the destination -> normal bot again
            cancel();
        }
    }
}