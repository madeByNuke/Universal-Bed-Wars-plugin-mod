package com.mbn.USPBWP;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.metadata.FixedMetadataValue;

import java.util.List;
import java.util.Map;

public class TeamBot {

    public enum Stage { GENERATOR, ITEM_SHOP, ROUTE, POST_BREAK_BED, POST_BREAK_GEN, POST_BREAK_SHOP, HUNT_TRAVEL, HUNT_FOLLOW, DEFEND, GATHER, CHAT }
    public enum Goal { COLLECT, SHOP, DEFEND, RUSH_BED, ATTACK, HEAL, GATHER }
    private static final long[] GOAL_MIN_MS = {8000L, 4000L, 20000L, 25000L, 12000L, 6000L, 10000L};
    private static final boolean DEBUG = true;
    private static final boolean SHOW_STANDS = false;
    private static final boolean VISIT_BED_FIRST = true;
    private static final long RESPAWN_DELAY_TICKS = 100L;
    private static final double HUNT_STAND_HEIGHT = 4.0;
    private static final int ZONE_CONFIRM_CHECKS = 10;
    private static final double ENGAGE_RANGE = 8.0, DISENGAGE_RANGE = 11.0, MAX_DY = 4.0;
    private static final long ATTACKER_MEMORY_MS = 5000L;

    public final BotTeam team;
    public final String key;
    private final main plugin;
    private final String huntName;

    // equipment / shop
    public Material sword = Material.WOOD_SWORD;
    public int pickTier = 0, axeTier = 0;     // 0 none, 1 wood ... 4 diamond
    public boolean hasShears = false;
    public boolean hasBow = false;
    public int arrows = 0;
    public int tnt = 0;
    private boolean tntFan = false;
    public int bugs = 0, golems = 0;
    private boolean bugFan = false, golemFan = false;
    private long bugNext = 0L, golemNext = 0L;
    private long tntNext = 0L, tntHold = 0L;
    private String tntBed = null;        // bed we last decided about
    private boolean tntMode = false;     // true = use TNT on that bed, false = break it by hand
    private boolean bowFan = false;
    /** Chance (%) that this bot decides to shoot at a new target. */
    public int bowPct() { return pers == Personality.DEFENSIVE ? 90 : pers == Personality.GREEDY ? 45 : 35; }
    private String mineBedTeam;
    private static final Material[] PICKS = {null, Material.WOOD_PICKAXE, Material.STONE_PICKAXE, Material.IRON_PICKAXE, Material.DIAMOND_PICKAXE};
    private static final Material[] AXES  = {null, Material.WOOD_AXE, Material.STONE_AXE, Material.IRON_AXE, Material.DIAMOND_AXE};
    public int armorTier = 0, gapples = 0, gapplesEaten = 0;
    private int shopVisits = 0;
    public int pillarUses = 0;   // idle jump+place tries used
    private boolean homeShopVisited = false;
    private boolean shopStandUsed = false;
    public long fatigueUntil = 0L;

    private final java.util.LinkedList<Location> guide = new java.util.LinkedList<Location>();
    private Location lastGuideTarget = null;
    private long lastGuideAt = 0L;

    // state machine
    public boolean isBridgeActive = false;
    private Zombie live;
    private ArmorStand stand;
    private Stage stage = Stage.GENERATOR;
    private BlueRoute route;
    private String island;           // island the bot is physically on
    private boolean respawnPending = false, announcedNoBeds = false;
    private long nextSearchTime = 0L;
    private String lastDetour = null;

    // hunting / combat memory
    private LivingEntity huntTarget;
    private String huntZone;
    private int zoneMismatch = 0;
    private boolean huntingFinalKill = false;
    private boolean resumeFromHunt = false;
    private long nextFinalKillCheck = 0L;
    private LivingEntity lastAttacker;
    private long lastAttackedAt = 0L;
    public final int slot;
    public final String id;

    public TeamBot(main plugin, BotTeam team, int slot) {
        this.plugin = plugin;
        this.team = team;
        this.slot = slot;
        this.key = team.key;
        this.id = slot == 1 ? team.key : team.key + slot;
        this.island = team.key;
        this.huntName = ChatColor.DARK_RED + team.display + " Hunt Stand";
    }

    public String botName() { return team.botName() + (slot == 1 ? "" : String.valueOf(slot)); }
    public String label() { return team.display + " Bot" + (slot == 1 ? "" : " " + slot); }

    // ---- teamwork
    private Location brTo;
    private boolean bridgeTried = false;
    private TeamBot mateBridging(Location to) {
        for (TeamBot o : BotManager.all())
            if (o != this && o.key.equals(key) && o.isBridgeActive && o.bot() != null && o.brTo != null
                    && o.brTo.getWorld() == to.getWorld() && o.brTo.distanceSquared(to) < 4.0) return o;
        return null;
    }

    private boolean mateDefending() {
        for (TeamBot o : BotManager.all())
            if (o != this && o.key.equals(key) && o.bot() != null && o.stage == Stage.DEFEND) return true;
        return false;
    }

    private void followMate(final Zombie zb, final TeamBot mate, final BlueNavigator.Node cur, final BlueNavigator.Node next) {
        pendFrom = cur.zone; pendTo = next.zone;
        brTo = null;
        zb.setMetadata("is_bridging", new FixedMetadataValue(plugin, true));
        new org.bukkit.scheduler.BukkitRunnable() {
            int ticks = 0, stalled = 0;
            @Override public void run() {
                if (bot() != zb || Game.state != Game.State.PLAYING) { cancel(); return; }
                boolean done = !mate.isBridgeActive || mate.bot() == null;
                if (!zb.hasMetadata("is_bridging") || enemyWithin(zb, 5.0) || stalled > 60 || ++ticks > 800) {
                    stop(); abortBridge(); return;
                }
                Location goal = done ? next.loc : mate.bot().getLocation(), me = zb.getLocation();
                double dx = goal.getX() - me.getX(), dz = goal.getZ() - me.getZ(), d = Math.hypot(dx, dz);
                if (done && d < 1.5) { stop(); resumeRoute(); return; }
                if (d < (done ? 1.5 : 2.5)) return;
                double ux = dx / d, uz = dz / d;
                Block ahead = me.clone().add(ux * 0.6, 0, uz * 0.6).getBlock();
                boolean step = ahead.getType().isSolid();
                boolean floor = ahead.getRelative(0, -1, 0).getType().isSolid()
                        || ahead.getRelative(0, -2, 0).getType().isSolid();
                if (!step && !floor) { if (done) stalled++; return; }
                lookAt(zb, goal.getBlock());
                double vy = step && Math.abs(zb.getVelocity().getY()) < 0.1 ? 0.42 : zb.getVelocity().getY();
                zb.setVelocity(new org.bukkit.util.Vector(ux * 0.21, vy, uz * 0.21));
            }
            private void stop() { zb.removeMetadata("is_bridging", plugin); cancel(); }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    // ------------------------------------------------------------------ bed defense + mining
    private static final java.util.Random RNG = new java.util.Random();
    private static final int DEFEND_CHANCE = 60;      // % chance to build when it has the option
    private boolean defenseChecked = false, placing = false, toolEquipped = false;
    private int defLayers = 0;                          // 0 = not decided yet, then 1 or 2
    private final Material[] defMat = new Material[2];
    private final byte[] defData = new byte[2];
    private final List<DefBlock> defQueue = new java.util.ArrayList<DefBlock>();
    private long defDeadline = 0L;
    private Block mineBlock;
    private int mineProgress, mineNeed;

    private static class DefBlock {
        final Block b; final Material m; final byte d;
        DefBlock(Block b, Material m, byte d) { this.b = b; this.m = m; this.d = d; }
    }

    /** True while the bot must stand still (building or mining). Used by main's navigation loop. */
    public boolean isBusy() { return mineBlock != null || placing; }

    private void pickMat(int i) {
        switch (RNG.nextInt(i == 1 ? 4 : 3)) {      // glass (case 3) only exists on layer 2: ~25%
            case 0:  defMat[i] = Material.WOOL;        defData[i] = team.wool; break;
            case 1:  defMat[i] = Material.ENDER_STONE; defData[i] = 0;         break;
            case 2:  defMat[i] = Material.WOOD;        defData[i] = 0;         break;
            default: defMat[i] = Material.STAINED_GLASS; defData[i] = team.wool; break;
        }
    }

    /** Fills defQueue with every missing block. Returns false if the defense is already complete. */
    private boolean planDefense(World w) {
        if (mateDefending()) return false;
        if (defLayers == 0) {
            defLayers = RNG.nextInt(100) < 40 ? 1 : 2;   // layer 2 is never built without layer 1
            pickMat(0); pickMat(1);
        }
        defQueue.clear();
        for (int l = 0; l < defLayers; l++) {
            List<int[]> pos = BedDefense.layer(key, l + 1);
            List<Block> missing = new java.util.ArrayList<Block>();
            for (int[] p : pos) {
                Block b = w.getBlockAt(p[0], p[1], p[2]);
                if (b.getType() == Material.AIR) missing.add(b);
            }
            boolean patch = missing.size() < pos.size();  // holes -> any material
            for (Block b : missing) {
                if (patch) {
                    int r = RNG.nextInt(l == 1 ? 4 : 3);
                    Material m = r == 0 ? Material.WOOL : r == 1 ? Material.ENDER_STONE : r == 2 ? Material.WOOD : Material.STAINED_GLASS;
                    defQueue.add(new DefBlock(b, m, (byte) ((m == Material.WOOL || m == Material.STAINED_GLASS) ? team.wool : 0)));
                } else defQueue.add(new DefBlock(b, defMat[l], defData[l]));
            }
        }
        return !defQueue.isEmpty();
    }

    private void beginDefense(World w) {
        stage = Stage.DEFEND;
        placing = false;
        defDeadline = System.currentTimeMillis() + 20000L;
        moveStand(BedDefense.standSpot(key, w), ChatColor.GOLD + team.display + " Defense Stand");
    }

    private void endDefense(Zombie bot) {
        placing = false;
        defQueue.clear();
        if (bot != null && bot.getEquipment() != null) bot.getEquipment().setItemInHand(swordItem());
        stage = Stage.ITEM_SHOP;
        moveStand(BlueNavigator.shops.get(key), ChatColor.AQUA + team.display + " Item Shop Stand");
        shopStandUsed = true;    // no extra upgrade for walking back to the shop
    }

    private void tickDefense(Zombie bot, World w) {
        if (!BlueNavigator.isBedAlive(w, key) || enemyWithin(bot, 8.0) || System.currentTimeMillis() > defDeadline) {
            endDefense(bot); return;
        }
        if (bot.getLocation().distanceSquared(stand.getLocation()) > 9.0) return;   // still walking there
        placing = true;
        if (defQueue.isEmpty()) { endDefense(bot); return; }
        DefBlock d = defQueue.remove(0);
        if (d.b.getType() != Material.AIR) return;
        bot.getEquipment().setItemInHand(new ItemStack(d.m, 1, (short) d.d));
        lookAt(bot, d.b);
        d.b.setTypeIdAndData(d.m.getId(), d.d, false); BlockTrack.add(d.b);
        w.playSound(d.b.getLocation(), d.m == Material.WOOL ? Sound.DIG_WOOL : d.m == Material.WOOD ? Sound.DIG_WOOD
                : d.m == Material.STAINED_GLASS ? Sound.GLASS : Sound.DIG_STONE, 1.0f, 1.0f);
        swing(bot);
    }

// ---- mining enemy defenses
    /** Nearest defense block in the bot's way (feet/head level, on the line to an enemy bed). */
    private Block findMineTarget(Zombie bot) {
        mineBedTeam = null;
        Location me = bot.getLocation();
        World w = me.getWorld();
        Block best = null; double bestT = 99;
        for (Map.Entry<String, Location> en : BlueNavigator.beds.entrySet()) {
            String t = en.getKey();
            if (t.equals(key) || !BlueNavigator.isBedAlive(w, t)) continue;
            Location bl = en.getValue();
            double dx = bl.getBlockX() + 0.5 - me.getX(), dz = bl.getBlockZ() + 0.5 - me.getZ();
            double len = Math.sqrt(dx * dx + dz * dz);
            if (len > 9.0 || len < 2.5 || Math.abs(bl.getY() - me.getY()) > 4) continue;  // <2.5 = bed is reachable
            double ux = dx / len, uz = dz / len;
            int fy = me.getBlockY();
            for (int layer = 1; layer <= 2; layer++) {
                for (int[] p : BedDefense.layer(t, layer)) {
                    if (p[1] != fy && p[1] != fy + 1) continue;
                    Block b = w.getBlockAt(p[0], p[1], p[2]);
                    if (b.getType() == Material.AIR) continue;
                    double px = p[0] + 0.5 - me.getX(), pz = p[2] + 0.5 - me.getZ();
                    double along = px * ux + pz * uz, perp = Math.abs(px * uz - pz * ux);
                    if (along <= 0 || along > 4.5 || perp > 0.9) continue;
                    if (along < bestT) { bestT = along; best = b; }
                }
            }
        }
        if (best != null) return best;
        for (Map.Entry<String, Location> en : BlueNavigator.beds.entrySet()) {
            String t = en.getKey();
            if (t.equals(key) || !BlueNavigator.isBedAlive(w, t)) continue;
            Location bl = en.getValue();
            double dx = bl.getBlockX() + 0.5 - me.getX(), dz = bl.getBlockZ() + 0.5 - me.getZ();
            if (dx * dx + dz * dz <= 9.0 && Math.abs(bl.getY() - me.getY()) <= 3) {
                mineBedTeam = t;
                return bl.getBlock();
            }
        }
        return null;
    }


    /** Returns true while mining (bot must not move). tick() runs every 2 ticks. */
    @SuppressWarnings("deprecation")
    /** Bed TNT. Returns true while we are throwing / waiting for TNT; false = break the bed by hand. */
    private boolean bedTnt(Zombie bot) {
        if (mineBlock != null || mineBedTeam != null || !bot.isOnGround()) return false;
        long now = System.currentTimeMillis();
        World w = bot.getWorld();
        Location me = bot.getLocation();
        String t = null; Location bl = null; double bd = 100.0;          // bot within 10 blocks
        for (Map.Entry<String, Location> en : BlueNavigator.beds.entrySet()) {
            if (en.getKey().equals(key) || !BlueNavigator.isBedAlive(w, en.getKey())) continue;
            Location l = en.getValue();
            double dx = l.getX() + 0.5 - me.getX(), dz = l.getZ() + 0.5 - me.getZ();
            double d2 = dx * dx + dz * dz;
            if (d2 <= bd && Math.abs(l.getY() - me.getY()) <= 5) { bd = d2; t = en.getKey(); bl = l; }
        }
        if (t == null) return false;
        if (!t.equals(tntBed)) {                                         // decide once per bed
            tntBed = t;
            tntMode = RNG.nextInt(100) < (pers == Personality.AGGRESSIVE ? 90 : 30);
        }
        if (!tntMode || tnt <= 0) return false;

        java.util.List<int[]> wall = new java.util.ArrayList<int[]>();
        for (int layer = 1; layer <= 2; layer++)
            for (int[] p : BedDefense.layer(t, layer)) {
                Block b = w.getBlockAt(p[0], p[1], p[2]);
                Material m = b.getType();
                if (m == Material.AIR) continue;
                if ((m == Material.GLASS || m == Material.STAINED_GLASS) && BlockTrack.has(b)) return false;
                wall.add(p);
            }
        if (wall.isEmpty()) return false;                                // already open
        if (now < tntNext) return true;                                  // 6 s cooldown

        Block spot = null; double best = Double.MAX_VALUE;
        for (int dx = -6; dx <= 6; dx++) for (int dy = -1; dy <= 4; dy++) for (int dz = -6; dz <= 6; dz++) {
            int sq = dx * dx + dy * dy + dz * dz;
            if (sq < 1 || sq > 36) continue;                             // 1 to 6 blocks from the bed
            Block b = w.getBlockAt(bl.getBlockX() + dx, bl.getBlockY() + dy, bl.getBlockZ() + dz);
            if (b.getType() != Material.AIR || !b.getRelative(0, -1, 0).getType().isSolid()) continue;
            double reach = b.getLocation().add(0.5, 0, 0.5).distance(me);
            if (reach > 6.0) continue;                                   // bot must be able to reach it
            double near = Double.MAX_VALUE;
            for (int[] p : wall) {
                double x = p[0] - b.getX(), y = p[1] - b.getY(), z = p[2] - b.getZ();
                near = Math.min(near, Math.sqrt(x * x + y * y + z * z));
            }
            double score = near + (reach < 2.5 ? 3.0 : 0.0);             // avoid blowing itself up
            if (score < best) { best = score; spot = b; }
        }
        if (spot == null) return false;
        tnt--;
        tntNext = now + 6000L;
        tntHold = now + 3300L;                                           // fuse is 3 s
        bot.getEquipment().setItemInHand(new ItemStack(Material.TNT));
        lookAt(bot, spot);
        swing(bot);
        plugin.spawnTnt(spot.getLocation().add(0.5, 0.0, 0.5), bot);
        return true;
    }

    private boolean nearEnemyBed(Block b, double r) {
        for (java.util.Map.Entry<String, Location> en : BlueNavigator.beds.entrySet()) {
            if (en.getKey().equals(key)) continue;
            Location l = en.getValue();
            if (l.getWorld() == b.getWorld() && l.distanceSquared(b.getLocation()) <= r * r) return true;
        }
        return false;
    }
    private boolean tickMining(Zombie bot) {
        if (System.currentTimeMillis() < tntHold) return true;     // waiting for our TNT to blow
        if (enemyWithin(bot, 8.0)) { stopMining(bot); return false; }
        if (bedTnt(bot)) return true;
        if (mineBlock != null && mineBlock.getType() == Material.AIR) { mineBlock = null; mineStage = -1; }
        if (mineBlock == null) {
            Block t = findMineTarget(bot);
            if (t == null) { stopMining(bot); return false; }
            mineBlock = t; mineProgress = 0; mineStage = -1;
            Material m = t.getType();
            // end stone 2s, planks 2s, wool 1s, bed 1s
            mineNeed = (m == Material.ENDER_STONE || m == Material.WOOD) ? 40 : 20;
            bot.getEquipment().setItemInHand(new ItemStack(toolFor(m)));
            toolEquipped = true;
        }
        boolean wall = mineBedTeam == null;          // crouch only for bed defenses
        if (wall != crouching) { crouching = wall; sendFlags(bot, wall ? 2 : 0); }

        lookAt(bot, mineBlock);
        mineProgress += 2;
        if (mineProgress % 6 == 0) swing(bot);
        int need = mineNeed + (System.currentTimeMillis() < fatigueUntil ? 60 : 0);
        int st = Math.min(9, mineProgress * 10 / need);

        if (mineProgress >= need) {
            Block b = mineBlock;
            String bt = mineBedTeam;
            sendCrack(bot, b, -1);
            b.getWorld().playEffect(b.getLocation(), Effect.STEP_SOUND, b.getTypeId());
            Game.recordBed(bot());
            if (bt != null) BotManager.removeBed(b, bt, team.chat + team.display + " Bot");
            else if (BlockTrack.has(b)) BlockTrack.breakAndDrop(b);   // arena blocks stay
            mineBlock = null; mineBedTeam = null; mineStage = -1;
        }
        return true;
    }

    private void stopMining(Zombie bot) {
        if (mineBlock != null && bot != null) sendCrack(bot, mineBlock, -1);
        mineBlock = null; mineBedTeam = null; mineStage = -1;
        if (crouching) { crouching = false; if (bot != null) sendFlags(bot, 0); }
        if (toolEquipped) {
            toolEquipped = false;
            if (bot != null && bot.getEquipment() != null) bot.getEquipment().setItemInHand(swordItem());
        }
    }

    private void lookAt(Zombie z, Block b) {
        ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftZombie) z).getHandle().getControllerLook()
                .a(b.getX() + 0.5, b.getY() + 0.5, b.getZ() + 0.5, 30f, 60f);
    }

    private void swing(Zombie z) {
        net.minecraft.server.v1_8_R3.PacketPlayOutAnimation pk = new net.minecraft.server.v1_8_R3.PacketPlayOutAnimation(
                ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftZombie) z).getHandle(), 0);
        for (Player p : Bukkit.getOnlinePlayers())
            ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer) p).getHandle().playerConnection.sendPacket(pk);
    }

    // ------------------------------------------------------------------ basics

    private void log(String s) {
        if (DEBUG) plugin.getLogger().info("[" + team.botName() + "] " + s);
    }
    private void con(String s) { plugin.getLogger().info("[" + team.botName() + "] " + s); }
    private World world() {
        Location g = BlueNavigator.gens.get(key);
        return g == null ? null : g.getWorld();
    }
    public Zombie bot() { return (live != null && live.isValid() && !live.isDead()) ? live : null; }
    public void setBot(Zombie z) { live = z; }
    public ArmorStand getGuideStand() { return stand; }
    public ItemStack wool() { return new ItemStack(Material.WOOL, 1, (short) team.wool); }
    private String genName()   { return team.chat + team.display + " Generator Stand"; }
    private String routeName() { return ChatColor.LIGHT_PURPLE + team.display + " Route Stand -> " + (route != null ? route.targetBedTeam : ""); }
    private boolean kitted = false, combatFocus = true;

    private void resetState() {
        kitted = false;
        voiding = false;
        combatFocus = RNG.nextInt(100) < 80;
        bowFan = pers == Personality.DEFENSIVE || RNG.nextInt(100) < (pers == Personality.AGGRESSIVE ? 45 : 30);
        tntFan = RNG.nextInt(100) < (pers == Personality.AGGRESSIVE ? 95 : 25);
        tntBed = null;
        bugFan = RNG.nextInt(100) < (pers == Personality.AGGRESSIVE ? 50 : 30);
        golemFan = RNG.nextInt(100) < (pers == Personality.DEFENSIVE ? 70 : 25);
        route = null; stage = Stage.GENERATOR; island = key;
        order = null; orderBot = null; orderPlayer = null;
        defenseChecked = false; placing = false; defQueue.clear(); mineBlock = null; toolEquipped = false;
        isBridgeActive = false; nextSearchTime = 0L; announcedNoBeds = false;
        crouching = false; mineStage = -1;
        shopVisits = 1;                               // next shop visit = #2 = stone sword again
        sword = Material.WOOD_SWORD; gapples = 0; gapplesEaten = 0;
        pillarUses = 0;
        mineBedTeam = null;
        lastDetour = null;
        clearHunt();
        // armorTier is deliberately NOT reset here: armor survives death
        resumeTo = null; resumeFrom = null; brTo = null;
        guide.clear(); lastGuideTarget = null;
        idleAnchor = null; stuckStrikes = 0; lastBrDoneAt = 0L; pausedRoute = null;
    }

    private Location afkAt;
    private long afkSince;

    @SuppressWarnings("deprecation")
    private java.util.List<Location> genSpots(World w) {
        java.util.List<Location> out = new java.util.ArrayList<Location>();
        for (Location g : BlueNavigator.gens.values()) out.add(g);
        for (int[] g : ResourceGens.diamonds()) out.add(new Location(w, g[0] + 0.5, g[1] + 1, g[2] + 0.5));
        for (int[] g : ResourceGens.emeralds()) out.add(new Location(w, g[0] + 0.5, g[1] + 1, g[2] + 0.5));
        return out;
    }
    /** Shared generator items from a teammate who picked them up. */
    public void receive(Material m, int a) {
        if (m == Material.IRON_INGOT) iron += a;
        else if (m == Material.GOLD_INGOT) gold += a;
        else if (m == Material.EMERALD) emerald += a;
    }

    /** Uses bed bugs on nearby enemies and a Dream Defender when enemies reach the bed. */
    public void toys() {
        Zombie z = bot();
        if (z == null || z.isDead() || Game.state != Game.State.PLAYING) return;
        long now = System.currentTimeMillis();
        World w = z.getWorld();
        if (golems > 0 && now >= golemNext && enemyNearBed(w) && TeamUpgrades.onIsland(z, key)) {
            golems--; golemNext = now + 240000L;
            UtilityItems.summonGolem(z.getLocation(), team, z);
        }
        if (bugs > 0 && now >= bugNext) {
            for (Entity e : z.getNearbyEntities(12, 5, 12)) {
                if (!(e instanceof Player || e instanceof Zombie) || !isEnemy((LivingEntity) e) || e.getLocation().distanceSquared(z.getLocation()) < 16.0) continue;
                bugs--; bugNext = now + 20000L;
                UtilityItems.summonBugs(e.getLocation(), team, z);
                break;
            }
        }
    }

    private Location jumpAnchor;
    private long jumpSince;

    private boolean quickJump() {
        Zombie z = bot();
        if (z == null || Game.state != Game.State.PLAYING) { jumpAnchor = null; return false; }
        long now = System.currentTimeMillis();
        Location l = z.getLocation();
        if (jumpAnchor == null || jumpAnchor.getWorld() != l.getWorld() || flat(l, jumpAnchor) > 1.5) {
            jumpAnchor = l; jumpSince = now; return false;
        }
        if (now - jumpSince < 5000L) return false;
        jumpSince = now;
        if (stage == Stage.GENERATOR || stage == Stage.ITEM_SHOP || stage == Stage.POST_BREAK_BED
                || stage == Stage.POST_BREAK_GEN || stage == Stage.POST_BREAK_SHOP || stage == Stage.DEFEND
                || stage == Stage.CHAT || mineBlock != null || mineBedTeam != null
                || z.hasMetadata("landing_momentum") || enemyWithin(z, 6.0)) return false;
        for (String t : BlueNavigator.getAliveEnemyBeds(l.getWorld(), key)) {
            Location bl = BlueNavigator.beds.get(t);
            if (bl != null && flat(l, bl) < 7.0) return false;          // breaking a bed
        }

        Location g = PlacedScan.ground(l);
        if (g != null) { jumpAnchor = null; lastGuideAt = 0L; z.teleport(g); return true; }   // drop down
        Location dest = route != null && !route.isFinished() ? route.getCurrentNode().loc : lastGuideTarget;
        if (!bridgeTried && dest != null && dest.getWorld() == l.getWorld() && flat(l, dest) > 3.0
                && BlockTrack.has(l.getBlock().getRelative(0, -1, 0))) {
            bridgeTried = true; jumpAnchor = null; isBridgeActive = true; brTo = dest.clone();
            z.removeMetadata("is_bridging", plugin);
            BridgeBot.startBridging(plugin, this, l, brTo, z);      // continue from this edge
            return true;
        }
        bridgeTried = false;                                        // second time: fireball

        Location tgt = isBridgeActive && inJumpRange(l, brTo) ? brTo : null;
        if (tgt == null && route != null && !route.isFinished()) {
            BlueNavigator.Node next = route.peekNext(), cur = route.getCurrentNode();
            if (next != null && inJumpRange(l, next.loc)) { tgt = next.loc; route.advance(); }
            else if (inJumpRange(l, cur.loc)) tgt = cur.loc;
        }
        if (tgt == null && inJumpRange(l, lastGuideTarget)) tgt = lastGuideTarget;
        if (tgt == null) return false;

        tgt = tgt.clone();
        z.removeMetadata("is_bridging", plugin);
        isBridgeActive = true; resumeTo = null; jumpAnchor = null;
        moveStand(tgt, stage == Stage.HUNT_TRAVEL ? huntName : routeName());
        BridgeBot.fireballJump(plugin, this, l, tgt, z);
        return true;
    }

    private boolean inJumpRange(Location from, Location to) {
        return to != null && to.getWorld() == from.getWorld() && flat(from, to) > 3.0 && flat(from, to) < 20.0;
    }

    public void idleCheck() {
        if (quickJump()) return;
        Zombie z = bot();
        if (z == null || z.isDead() || Game.state != Game.State.PLAYING) { afkAt = null; return; }
        long now = System.currentTimeMillis();
        Location l = z.getLocation();
        if (afkAt == null || afkAt.getWorld() != l.getWorld()
                || Math.hypot(l.getX() - afkAt.getX(), l.getZ() - afkAt.getZ()) > 3.0) {
            afkAt = l; afkSince = now; return;
        }
        if (stage == Stage.GENERATOR || stage == Stage.ITEM_SHOP || stage == Stage.POST_BREAK_BED
                || stage == Stage.POST_BREAK_GEN || stage == Stage.POST_BREAK_SHOP || stage == Stage.CHAT) { afkSince = now; return; }
        if (now - afkSince < (stage == Stage.DEFEND ? 30000L : 12000L)) return;
        afkSince = now;
        if (enemyWithin(z, 6.0)) return;
        World w = l.getWorld();
        java.util.List<Location> gens = genSpots(w);
        for (Location g : gens) if (g.getWorld() == w && g.distanceSquared(l) <= 12.25) return;     // standing at a generator
        for (Location b : BlueNavigator.beds.values()) if (b.getWorld() == w && b.distanceSquared(l) <= 36.0) return;  // at a bed
        if (stand == null || !stand.isValid()) return;
        // Never teleport (it dropped bots at shops where they got stuck again): jump toward the goal and re-plan the flat path from here.
        Location sl = stand.getLocation();
        org.bukkit.util.Vector dir = new org.bukkit.util.Vector(sl.getX() - l.getX(), 0, sl.getZ() - l.getZ());
        if (dir.lengthSquared() > 0.01) dir.normalize();
        afkAt = null;
        if (lastGuideTarget != null) {
            lastGuideAt = 0L;                                   // forget the cached path so it is planned again from where the bot stands
            moveStand(lastGuideTarget.clone(), stand.getCustomName());
        }
    }

    /** Safety net: if our bot died/vanished without onDeath firing, handle it now. */
    public void watchdog() {
        if (live != null && (!live.isValid() || live.isDead())) {
            plugin.killFeed(live, null);   // kill message first, then elimination
            onDeath(live);
        }
    }

    private boolean elimAnnounced = false;

    public boolean enemyWithin(Entity bot, double r) {
        for (Entity en : bot.getNearbyEntities(r, r, r)) {
            if (en instanceof LivingEntity && isEnemy((LivingEntity) en)
                    && en.getLocation().distanceSquared(bot.getLocation()) <= r * r) return true;
        }
        return false;
    }

    private Location resumeTo = null, resumeFrom = null;
    private long interruptedAt = 0L, bridgeImmuneUntil = 0L, coverBreakAt = 0L;
    private Block coverBlock = null;
    private long coverStart = 0L, coverLastCall = 0L;
    private int coverStage = -1;

    public boolean bridgeImmune() { return System.currentTimeMillis() < bridgeImmuneUntil; }

    /** Bridge cancelled for a fight: stay where we are, fight, then carry on bridging from here (no walking back). */
    public void bridgeInterrupted() {
        if (brTo == null) { abortBridge(); return; }
        isBridgeActive = false;
        resumeTo = brTo;
        Zombie z = bot();
        resumeFrom = z != null ? z.getLocation() : null;
        interruptedAt = System.currentTimeMillis();
    }

    /** After the fight: restart the bridge from the current position. Returns true if bridging restarted. */
    private boolean tickResume(Zombie bot) {
        if (resumeTo == null) return false;
        long now = System.currentTimeMillis();
        Location bl = bot.getLocation();
        if (resumeFrom == null || flat(bl, resumeFrom) > 10.0 || now - interruptedAt > 90000L
                || (stage != Stage.ROUTE && stage != Stage.HUNT_TRAVEL)) { resumeTo = null; return false; }
        if (flat(bl, resumeTo) <= 3.0) { resumeTo = null; return false; }           // already across
        if (enemyWithin(bot, 7.0) && now - interruptedAt < 6000L) return false;     // fight first
        if (!bot.isOnGround()) return false;
        Location start = new Location(bl.getWorld(), bl.getBlockX() + 0.5, Math.round(bl.getY()), bl.getBlockZ() + 0.5, bl.getYaw(), 0f);
        Location to = resumeTo;
        resumeTo = null;
        bridgeImmuneUntil = now + 5000L;
        brTo = to;
        BridgeBot.startBridging(plugin, this, start, to, bot);
        return true;
    }

    /** Enemy walled in or hiding behind blocks: break the placed block in the way (one every 0.4 s). */
    private static long coverBreakMs(Material m) {
        switch (m) {
            case GLASS: case STAINED_GLASS: return 500L;
            case WOOL: return 1000L;
            case WOOD: case ENDER_STONE: return 2000L;
            default: return 1500L;
        }
    }

    @SuppressWarnings("deprecation")
    public boolean breakCover(Zombie bot, org.bukkit.entity.Entity target) {
        long now = System.currentTimeMillis();
        Block hit = null;
        if (target != null && target.getWorld() == bot.getWorld()) {
            Location eye = bot.getEyeLocation(), tl = target.getLocation().add(0, 1.0, 0);
            double dx = tl.getX() - eye.getX(), dy = tl.getY() - eye.getY(), dz = tl.getZ() - eye.getZ();
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist <= 6.0 && dist >= 0.8) {
                World w = bot.getWorld();
                for (double t = 0.4; t < dist; t += 0.4) {
                    Block b = w.getBlockAt((int) Math.floor(eye.getX() + dx / dist * t),
                            (int) Math.floor(eye.getY() + dy / dist * t), (int) Math.floor(eye.getZ() + dz / dist * t));
                    if (!b.getType().isSolid()) continue;
                    if (BlockTrack.has(b)) hit = b;      // arena block: indestructible, leave hit null
                    break;
                }
            }
        }
        if (hit == null) {
            if (coverBlock != null) sendCrack(bot, coverBlock, -1);
            coverBlock = null; coverStage = -1;
            return false;
        }
        if (coverBlock == null || !coverBlock.equals(hit) || now - coverLastCall > 300L) {
            if (coverBlock != null) sendCrack(bot, coverBlock, -1);
            coverBlock = hit; coverStart = now; coverStage = -1;
        }
        coverLastCall = now;
        long need = coverBreakMs(hit.getType()) + (now < fatigueUntil ? 3000L : 0L);
        long el = now - coverStart;
        int st = (int) Math.min(9, el * 10 / need);
        if (st != coverStage) { coverStage = st; sendCrack(bot, hit, st); swing(bot); }
        if (el >= need) {
            sendCrack(bot, hit, -1);
            hit.getWorld().playEffect(hit.getLocation(), Effect.STEP_SOUND, hit.getTypeId());
            BlockTrack.breakAndDrop(hit);
            coverBlock = null; coverStage = -1;
        }
        return true;
    }

    /** Bridge cancelled for a fight: put the stand back on the bridge's start node. */
    public void abortBridge() {
        isBridgeActive = false;
        if (route != null && route.currentIndex > 0) {
            route.currentIndex--;
            moveStand(route.getCurrentNode().loc, stage == Stage.HUNT_TRAVEL ? huntName : routeName());
        }
    }

    private void announceEliminated() {
        if (Game.aliveCount(team) == 0) Game.announceElim(team);
    }

    /** Wipes everything (used by /setupgame). */
    public void clear() {
        wipeWallet();
        stashed = false; voiding = false; splitAfterRespawn = false; wantUpgrade = null;
        Zombie b = bot();
        if (b != null) { main.hideBot(b); b.remove(); }
        live = null;
        if (stand != null && stand.isValid()) stand.remove();
        stand = null;
        respawnPending = false;
        defLayers = 0;
        armorTier = 0;                 // new game: back to leather
        fatigueUntil = 0L;
        homeShopVisited = false;       // new game: first shop visit gives nothing
        elimAnnounced = false;
        resetState();
        pickTier = 0; axeTier = 0; hasShears = false;
        pers = Difficulty.current.rollPersonality(); goal = Goal.COLLECT; goalMinUntil = 0L; lastDefenseAt = 0L;
        opened = false; openShopped = false;
    }

    private boolean opened = false, openShopped = false;       // opening rush done / first shopping done
    private long gatherUntil = 0L, gatherSince = 0L;
    private int[] gatherGen = null;
    private Material gatherMat = Material.DIAMOND;
    private BlueNavigator.Node gatherNode = null;

    private long minsPlayed(long now) { return Game.state == Game.State.PLAYING ? (now - Game.playingSince) / 60000L : 0L; }

    // ---- team chest = the bot's savings (survives death, players can raid it)
    private org.bukkit.block.Chest bankChest(World w) {
        Block b = ChestManager.chestOf(w, key);
        return (b != null && b.getType() == Material.CHEST) ? (org.bukkit.block.Chest) b.getState() : null;
    }
    private int[] bankCounts(World w) {
        int[] c = new int[4];
        org.bukkit.block.Chest ch = bankChest(w);
        if (ch == null) return c;
        for (ItemStack s : ch.getInventory().getContents()) {
            if (s == null) continue;
            switch (s.getType()) {
                case IRON_INGOT: c[0] += s.getAmount(); break;
                case GOLD_INGOT: c[1] += s.getAmount(); break;
                case EMERALD:    c[2] += s.getAmount(); break;
                case DIAMOND:    c[3] += s.getAmount(); break;
                default: break;
            }
        }
        return c;
    }
    private void bankWithdraw(World w) {
        org.bukkit.block.Chest ch = bankChest(w);
        if (ch == null) return;
        org.bukkit.inventory.Inventory inv = ch.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s == null) continue;
            switch (s.getType()) {
                case IRON_INGOT: iron += s.getAmount(); break;
                case GOLD_INGOT: gold += s.getAmount(); break;
                case EMERALD:    emerald += s.getAmount(); break;
                case DIAMOND:    diamond += s.getAmount(); break;
                default: continue;
            }
            inv.setItem(i, null);
        }
    }
    private int bankPut(org.bukkit.inventory.Inventory inv, Material m, int n) {
        if (n <= 0) return 0;
        java.util.Map<Integer, ItemStack> left = inv.addItem(new ItemStack(m, n));
        return left.isEmpty() ? 0 : left.values().iterator().next().getAmount();
    }
    private void bankDeposit(World w) {
        org.bukkit.block.Chest ch = bankChest(w);
        if (ch == null) return;
        org.bukkit.inventory.Inventory inv = ch.getInventory();
        iron = bankPut(inv, Material.IRON_INGOT, iron);
        gold = bankPut(inv, Material.GOLD_INGOT, gold);
        emerald = bankPut(inv, Material.EMERALD, emerald);
        diamond = bankPut(inv, Material.DIAMOND, diamond);
    }

    private int cheapestUpgrade() {
        int best = 99;
        for (String u : new String[]{"forge", "haste", "sharp", "prot", "blind", "fatigue", "heal"}) {
            int c = TeamUpgrades.cost(key, u);
            if (c > 0 && c < best) best = c;
        }
        return best == 99 ? 0 : best;
    }

    /** Picks the generator worth walking to (diamonds if an upgrade is missing, emeralds later). Returns its path cost or MAX. */
    private double pickGather(World w, BlueNavigator.PathResult res, int bankDiamonds, long mins) {
        boolean scav = !BlueNavigator.isBedAlive(w, key);                        // no bed: loot everything
        if (scav) rollScavPlan();
        boolean wantD = scav ? diamond < scavDia : (cheapestUpgrade() > 0 && diamond + bankDiamonds < 8);
        boolean wantE = scav ? emerald < scavEm : (cheapestUpgrade() > 0 && mins >= 2 && emerald < 10);
        boolean firstRush = !scav && openingTarget != null && !openingDone;
        int nearDia = -1;
        if (firstRush) {                              // until the first rush is dead: only the diamond gen we share with them
            wantE = false;
            Location mine = BlueNavigator.beds.get(key);
            int[][] dg = ResourceGens.diamonds();
            double bdn = Double.MAX_VALUE;
            for (int i = 0; i < dg.length; i++) {
                double d = mine == null ? 0 : Math.hypot(dg[i][0] - mine.getX(), dg[i][2] - mine.getZ());
                if (d < bdn) { bdn = d; nearDia = i; }
            }
        }
        if (!wantD && !wantE) return Double.MAX_VALUE;
        double best = Double.MAX_VALUE;
        for (int kind = 0; kind < 2; kind++) {
            boolean dia = kind == 0;
            if (dia ? !wantD : !wantE) continue;
            int[][] gens = dia ? ResourceGens.diamonds() : ResourceGens.emeralds();
            for (int i = 0; i < gens.length; i++) {
                int[] g = gens[i];
                Location gl = new Location(w, g[0] + 0.5, g[1] + 1, g[2] + 0.5);
                if (firstRush && dia && i != nearDia) continue;
                java.util.List<BlueNavigator.Node> zl = BlueNavigator.zones.get(dia ? "diamond" + (i + 1) : "middle");
                if (zl == null) continue;
                BlueNavigator.Node bn = null;
                double bd = Double.MAX_VALUE;
                for (BlueNavigator.Node n : zl) { double d = n.loc.distanceSquared(gl); if (d < bd) { bd = d; bn = n; } }
                double c = nodeCost(res, bn);
                if (c == Double.MAX_VALUE) continue;
                c += Math.sqrt(bd);
                Material m = dia ? Material.DIAMOND : Material.EMERALD;
                if (ResourceGens.itemsAt(w, g, m) == 0 && ResourceGens.secsToDrop(dia) > c / 4.0 + 8) continue;
                if (c < best) { best = c; gatherGen = g; gatherMat = m; gatherNode = bn; }
            }
        }
        return best;
    }

    private List<BlueNavigator.Node> gatherPath, gatherHome;

    private void startGather(Zombie bot, World w) {
        if (gatherGen == null || gatherNode == null) return;
        con("gathering " + gatherMat + " (stack need " + stackNeed() + ")");
        stopMining(bot); clearHunt(); route = null;
        BlueNavigator.Node start = BlueNavigator.nearestWalkable(bot.getLocation());
        if (start == null) return;
        List<BlueNavigator.Node> p = BlueNavigator.findPath(start, gatherNode);
        gatherPath = p;
        gatherHome = null;
        if (p.size() < 2) { arriveGather(bot); return; }
        route = new BlueRoute("@gather", p);
        route.currentIndex = 0;
        resumeFromHunt = false;
        moveStand(route.getCurrentNode().loc, routeName());
        stage = Stage.ROUTE;
    }

    private void arriveGather(Zombie bot) {
        route = null;
        isBridgeActive = false;
        stage = Stage.GATHER;
        gatherSince = System.currentTimeMillis();
        gatherUntil = gatherSince + 14000L;
        moveStand(new Location(bot.getWorld(), gatherGen[0] + 0.5, gatherGen[1] + 1, gatherGen[2] + 0.5), ChatColor.AQUA + "Gather Stand");
    }

    /** Done collecting: shop for an upgrade if we can afford one, otherwise back to the rush. */
    private void afterGather(Zombie bot, World w) {
        long now = System.currentTimeMillis();
        int c = cheapestUpgrade();
        con("gathered, diamonds " + diamond + " emeralds " + emerald);
        if (pausedRoute != null && System.currentTimeMillis() < pausedUntil) {       // we were only passing through: carry on
            route = pausedRoute; pausedRoute = null;
            stage = Stage.ROUTE;
            moveStand(route.getCurrentNode().loc, routeName());
            return;
        }
        pausedRoute = null;
        if (gatherHome != null && gatherHome.size() > 1 && BlueNavigator.isBedAlive(w, key)) {
            route = new BlueRoute(key, gatherHome);
            route.currentIndex = 0;
            gatherHome = null;
            lastBrDoneAt = 0L;     // allow crossing straight back
            stage = Stage.ROUTE;
            moveStand(route.getCurrentNode().loc, routeName());
            return;
        }
        if (!BlueNavigator.isBedAlive(w, key)) {                  // no bed: keep looting while it's free, then trade somewhere safe
            if (gensEmpty(w) && RNG.nextInt(100) < 65) {                 // 35% of the time it just calls it done and goes to trade
                BlueNavigator.Node here = BlueNavigator.nearestWalkable(bot.getLocation());
                if (here != null && pickGather(w, pathsFrom(here), bankCounts(w)[3], minsPlayed(now)) != Double.MAX_VALUE) {
                    enter(Goal.GATHER, bot, w, now);
                    return;
                }
            }
            if (!startSafeTrade(bot, w)) enter(Goal.SHOP, bot, w, now);
            return;
        }
        if (gatherChain < 3 && !bedUnsafe(w) && RNG.nextInt(100) < 75) {            // grab more than one generator per trip
            BlueNavigator.Node here = BlueNavigator.nearestWalkable(bot.getLocation());
            if (here != null && pickGather(w, pathsFrom(here), bankCounts(w)[3], minsPlayed(now)) != Double.MAX_VALUE) {
                gatherChain++;
                enter(Goal.GATHER, bot, w, now);
                return;
            }
        }
        gatherChain = 0;
        gatherBanUntil = now + 45000L;
        boolean canBuy = c > 0 && diamond >= c;
        boolean worthHome = diamond >= 2 || (emerald >= 4 && stackNeed() >= 2);
        if (canBuy || worthHome) enter(Goal.SHOP, bot, w, now);
        else enter(Goal.RUSH_BED, bot, w, now);
    }

    private void interceptHunt(Zombie bot, LivingEntity target) {
        BlueNavigator.Node start = BlueNavigator.nearestWalkable(bot.getLocation());
        BlueNavigator.Node end = BlueNavigator.nearestWalkable(target.getLocation());
        clearHunt();
        huntTarget = target;
        huntZone = end != null ? end.zone : null;
        route = null;
        if (start != null && end != null && !start.zone.equals(end.zone)) {
            BlueNavigator.PathResult res = pathsFrom(start);
            if (res.isReachable(end)) { launchHunt(bot, target, start, res.pathTo(end)); return; }
        }
        startFollow();
    }

    /** /spawnbot <team> */
    public void spawnFresh(World w) {
        clear();
        elimAnnounced = false;
        stand = spawnStand(BlueNavigator.gens.get(key), genName());
        plugin.spawnBot(this, team.spawn(w), null);
    }

    // ================= ECONOMY (step 2)
    private static final boolean SHOW_BUYS = true;   // ops see every purchase; set false when done testing
    private static final double PICK_R = 2.2;        // pickup reach in blocks
    public int iron, gold, emerald, diamond, blocks;
    private int pickTick = 0;
    private long genWaitUntil = 0L;
    private static final Material[] SWORDS = {Material.WOOD_SWORD, Material.STONE_SWORD, Material.IRON_SWORD, Material.DIAMOND_SWORD};
    private static final int[] SWORD_COST = {0, 10, 7, 4}, SWORD_CUR = {0, 0, 1, 2};   // currency: 0 iron, 1 gold, 2 emerald
    private static final int[] ARMOR_COST = {0, 40, 12, 6}, ARMOR_CUR = {0, 0, 1, 2};  // index = armor tier after buying
    private static final int[] TOOL_COST = {0, 10, 10, 3, 6}, TOOL_CUR = {0, 0, 0, 1, 1};
    private static final int WOOL_IRON = 4, WOOL_QTY = 16, GAPPLE_GOLD = 3, SHEARS_IRON = 20;

    private int bal(int c) { return c == 0 ? iron : c == 1 ? gold : c == 2 ? emerald : diamond; }
    private void take(int c, int n) { if (c == 0) iron -= n; else if (c == 1) gold -= n; else if (c == 2) emerald -= n; else diamond -= n; }
    private final boolean[] saving = new boolean[4];                       // currencies reserved for a better item this visit
    private final java.util.Set<String> bought = new java.util.HashSet<String>();   // categories already upgraded this visit

    /** 0 = can pay now, 1 = can't yet, 2 = that currency is reserved for something better. */
    private int pay(int c, int cost) {
        if (saving[c]) return 2;
        return bal(c) >= cost ? 0 : 1;
    }

    /** Highest affordable tier above `have` (skips cheaper tiers), or -1. */
    private int bestTier(int have, int[] cur, int[] cost, int max) {
        for (int t = max; t > have; t--) if (!saving[cur[t]] && bal(cur[t]) >= cost[t]) return t;
        return -1;
    }
    private int swordTier() { for (int i = SWORDS.length - 1; i >= 0; i--) if (SWORDS[i] == sword) return i; return 0; }
    public int pearls, blocksWanted;
    private void wipeWallet() { iron = gold = emerald = diamond = blocks = pearls = 0; hasBow = false; arrows = 0; tnt = 0; bugs = 0; golems = 0; genWaitUntil = 0L; }

    private void buyMsg(String what) {
        if (!SHOW_BUYS) return;
        con("bought " + what + " (Fe " + iron + " Au " + gold + " Em " + emerald + " Di " + diamond + ")");
    }

    private static int matTier(Material m) {
        String n = m.name();
        return n.startsWith("DIAMOND") ? 3 : n.startsWith("IRON") ? 2 : (n.startsWith("CHAIN") || n.startsWith("STONE")) ? 1 : 0;
    }

    private double gearPower(LivingEntity le) {
        if (le instanceof Player) {
            Player p = (Player) le;
            double sw = 0;
            for (ItemStack it : p.getInventory().getContents())
                if (it != null && it.getType().name().endsWith("_SWORD")) sw = Math.max(sw, matTier(it.getType()));
            ItemStack b = p.getInventory().getBoots();
            return sw * 3 + (b == null ? 0 : matTier(b.getType()) * 4);
        }
        TeamBot t = BotManager.of(le);
        return t == null ? 0 : t.swordTier() * 3 + t.armorTier * 4;
    }

    /** Sharpness, protection, heal pool, forge and armed traps. */
    private double upgradePower(String team) {
        if (team == null) return 0;
        TeamUpgrades.State u = TeamUpgrades.get(team);
        return (u.sharp ? 6 : 0) + u.prot * 4 + (u.heal ? 3 : 0) + u.forge + (u.blind ? 2 : 0) + (u.fatigue ? 2 : 0);
    }

    /** Best defender gear on that team + its upgrades: how dangerous it is to walk into. */
    private double teamPower(String t) {
        double g = 0;
        for (Player p : Bukkit.getOnlinePlayers()) { BotTeam bt = Game.teamOf(p); if (bt != null && bt.key.equals(t)) g = Math.max(g, gearPower(p)); }
        for (TeamBot tb : BotManager.all()) if (tb.key.equals(t) && tb.bot() != null) g = Math.max(g, gearPower(tb.bot()));
        return g + upgradePower(t);
    }

    private String teamKeyOf(LivingEntity le) {
        if (le instanceof Player) { BotTeam t = Game.teamOf((Player) le); return t == null ? null : t.key; }
        return BotManager.teamKey(le);
    }

    private LivingEntity intruder(World w, double r) {
        Location bed = BlueNavigator.beds.get(key);
        if (bed == null) return null;
        LivingEntity best = null;
        double bd = r * r;
        for (Player p : w.getPlayers()) {
            double d = p.getLocation().distanceSquared(bed);
            if (isEnemy(p) && d <= bd) { bd = d; best = p; }
        }
        for (TeamBot o : BotManager.all()) {
            Zombie z = o.bot();
            if (o == this || z == null || !isEnemy(z)) continue;
            double d = z.getLocation().distanceSquared(bed);
            if (d <= bd) { bd = d; best = z; }
        }
        return best;
    }

    /** Walk-over pickup: runs from tick(). */
    private void collect(Zombie bot) {
        if (bot == null) return;
        for (Entity e : bot.getNearbyEntities(PICK_R, 2.0, PICK_R)) {
            if (!(e instanceof Item) || e.isDead()) continue;
            Item it = (Item) e;
            if (it.getPickupDelay() > 0) continue;
            if (it.hasMetadata("gapple_gift")) continue;       // a gapple we threw to a teammate
            ItemStack st = it.getItemStack();
            Material m = st.getType();
            int a = st.getAmount(), used = a;
            switch (m) {
                case IRON_INGOT: iron += a; break;
                case GOLD_INGOT: gold += a; break;
                case EMERALD:    emerald += a; break;
                case DIAMOND:    diamond += a; break;
                case WOOL: case WOOD: case ENDER_STONE: case GLASS: case STAINED_GLASS:
                case STAINED_CLAY: case HARD_CLAY: case LADDER: blocks += a; break;
                case GOLDEN_APPLE:
                    used = Math.max(0, Math.min(a, 16 - gapples)); gapples += used; break;
                case TNT:
                    used = Math.max(0, Math.min(a, 4 - tnt)); tnt += used; break;
                case ENDER_PEARL:
                    used = Math.max(0, Math.min(a, 4 - pearls)); pearls += used; break;
                case BOW:
                    if (hasBow) continue;
                    hasBow = true; used = 1; break;
                case ARROW:
                    used = Math.max(0, Math.min(a, 40 - arrows)); arrows += used; break;
                case STONE_SWORD: case IRON_SWORD: case DIAMOND_SWORD:
                    if (java.util.Arrays.asList(SWORDS).indexOf(m) <= swordTier()) continue;
                    sword = m; used = 1;
                    ItemStack h = bot.getEquipment().getItemInHand();
                    if (h != null && h.getType().name().endsWith("_SWORD")) bot.getEquipment().setItemInHand(swordItem());
                    break;
                default: continue;
            }
            if (used <= 0) continue;
            if (m == Material.IRON_INGOT || m == Material.GOLD_INGOT || m == Material.EMERALD) GenShare.share(bot, it, m, used);
            if (used >= a) it.remove();
            else { st.setAmount(a - used); it.setItemStack(st); }
            bot.getWorld().playSound(bot.getLocation(), Sound.ITEM_PICKUP, 0.3f, 1.5f);
        }
    }

    private boolean enemyNearBed(World w) {
        Location bed = BlueNavigator.beds.get(key);
        if (bed == null) return false;
        for (Player p : w.getPlayers())
            if (isEnemy(p) && p.getLocation().distanceSquared(bed) <= 144.0) return true;
        for (TeamBot o : BotManager.all()) {
            Zombie z = o.bot();
            if (o != this && z != null && isEnemy(z) && z.getLocation().distanceSquared(bed) <= 144.0) return true;
        }
        return false;
    }

    /** Situation-based shopping list, best first. */
    private java.util.List<String> wants(boolean bed, long mins, boolean threatened) {
        java.util.List<String> w = new java.util.ArrayList<String>();
        if (isOpening()) { if (blocks < 16) w.add("blocks"); if (bed && diamond >= 1) w.add("upgrade"); w.add("sword"); w.add("blocks"); return w; }
        if (goal == Goal.HEAL && gapples < 3) w.add("gapple");            // retreated to heal: stock gapples first
        if (blocks < 16) w.add("blocks");
        if (bed && diamond >= 1) w.add("upgrade");                         // any diamond is worth spending
        if (!bed || threatened) { w.add("armor"); w.add("sword"); w.add("gapple"); }
        else if (mins < 4)      { w.add("sword"); w.add("armor"); }
        else                    { w.add("armor"); w.add("sword"); }
        if (gapples < Math.max(1, Difficulty.current.gappleCap / 2)) w.add("gapple");
        if (bowFan && mins >= 1) { w.add("bow"); w.add("bow"); }
        if (tntFan && mins >= (pers == Personality.AGGRESSIVE ? 1 : 2)) w.add("tnt");
        if (bugFan && mins >= 3) w.add("bedbug");
        if (golemFan && mins >= 5) w.add("golem");
        if (mins >= 1) w.add("pearl");
        if (bed && mins >= 1) w.add("upgrade");
        if (mins >= 3 && !threatened) w.add("tools");
        w.add("blocks");
        return w;
    }

    private String pickUpgrade(long mins, boolean threatened) {
        String[] o;
        if (wantUpgrade != null) {
            int wc = TeamUpgrades.cost(key, wantUpgrade);
            if (wc < 0 || System.currentTimeMillis() > wantUntil) wantUpgrade = null;     // bought / maxed / expired
            else if (diamond >= wc) { String r = wantUpgrade; wantUpgrade = null; return r; }
            else return null;                                                             // save up: don't spend diamonds on anything else
        }
        if (threatened)                          o = new String[]{"prot", "sharp", "heal", "blind", "fatigue", "haste", "forge"};
        else if (pers == Personality.AGGRESSIVE) o = new String[]{"sharp", "prot", "haste", "heal", "blind", "fatigue", "forge"};
        else if (pers == Personality.DEFENSIVE)  o = new String[]{"prot", "heal", "blind", "fatigue", "sharp", "haste", "forge"};
        else                                     o = new String[]{"sharp", "prot", "heal", "haste", "blind", "fatigue", "forge"};
        String top = null;
        for (String s : o) {
            int c = TeamUpgrades.cost(key, s);
            if (c < 0) continue;
            if (s.equals("forge") && (threatened || RNG.nextInt(100) >= 30)) continue;   // only when "bored"
            if (top == null) top = s;
            if (diamond >= c) {
                // first choice is just 1 diamond away: save for it, unless the bed is in danger
                if (!s.equals(top) && !threatened && diamond + 1 >= TeamUpgrades.cost(key, top)) return null;
                return s;                       // otherwise buy the best thing we can afford (even a 1-diamond trap)
            }
        }
        return null;
    }

    /** 0 = bought (or affordable when dry), 1 = not yet, 2 = not applicable / maxed / reserved. */
    private int tryBuy(String want, boolean dry, long mins, boolean threatened) {
        Zombie b = bot();
        if (want.equals("blocks")) {
            if (blocks >= 64) return 2;
            if (blocks >= 16 && saving[0]) return 2;
            if (iron < WOOL_IRON) return 1;
            if (!dry) { iron -= WOOL_IRON; blocks += WOOL_QTY; buyMsg("Wool x" + WOOL_QTY); }
            return 0;
        }
        if (want.equals("sword") || want.equals("armor")) {
            boolean sw = want.equals("sword");
            if (bought.contains(want)) return 2;
            int have = sw ? swordTier() : armorTier;
            int max = (sw && isOpening()) ? 1 : 3;     // opening rush: stone sword at most
            if (have >= max) return 2;
            int[] cur = sw ? SWORD_CUR : ARMOR_CUR, cost = sw ? SWORD_COST : ARMOR_COST;
            int t = bestTier(have, cur, cost, max);
            if (t < 0) {
                int nx = have + 1;
                if (cur[nx] == 2) return 2;
                if (!dry) saving[cur[nx]] = true;
                return 1;
            }
            if (!threatened) {
                for (int u = t + 1; u <= max; u++)
                    if (cur[u] != 2 && cur[u] != cur[t] && bal(cur[u]) * 2 >= cost[u]) {
                        if (!dry) saving[cur[u]] = true;
                        return 1;
                    }
            }
            if (!dry) {
                take(cur[t], cost[t]);
                bought.add(want);
                if (sw) {
                    sword = SWORDS[t];
                    if (b != null) b.getEquipment().setItemInHand(swordItem());
                    buyMsg(sword.name());
                } else {
                    armorTier = t;
                    if (b != null) applyArmor(b.getEquipment());
                    buyMsg("armor tier " + t);
                }
            }
            return 0;
        }
        if (want.equals("gapple")) {
            if (gapples >= Difficulty.current.gappleCap) return 2;
            int p = pay(1, GAPPLE_GOLD);
            if (p != 0) return p;
            if (!dry) { gold -= GAPPLE_GOLD; gapples++; buyMsg("Golden Apple"); }
            return 0;
        }
        if (want.equals("bedbug")) {
            if (!bugFan || bugs >= 2 || pay(0, 24) != 0) return 2;
            if (!dry) { iron -= 24; bugs++; buyMsg("Bed Bug"); }
            return 0;
        }
        if (want.equals("golem")) {
            if (!golemFan || golems >= 1 || pay(0, 120) != 0) return 2;
            if (!dry) { iron -= 120; golems++; buyMsg("Dream Defender"); }
            return 0;
        }
        if (want.equals("tnt")) {
            if (!tntFan || tnt >= (pers == Personality.AGGRESSIVE ? 5 : 3) || pay(1, 4) != 0) return 2;
            if (!dry) { gold -= 4; tnt++; buyMsg("TNT"); }
            return 0;
        }
        if (want.equals("bow")) {
            if (!bowFan) return 2;
            if (!hasBow) {
                if (pay(1, 12) != 0) return 2;          // can't afford it: just skip, never save up for it
                if (!dry) { gold -= 12; hasBow = true; buyMsg("Bow"); }
                return 0;
            }
            if (arrows >= 24 || pay(1, 2) != 0) return 2;
            if (!dry) { gold -= 2; arrows += 8; buyMsg("Arrows x8"); }
            return 0;
        }
        if (want.equals("pearl")) {
            if (pearls >= 2) return 2;
            int p = pay(2, 2);
            if (p != 0) return p;
            if (!dry) { emerald -= 2; pearls++; buyMsg("Ender Pearl"); }
            return 0;
        }
        if (want.equals("tools")) {
            if (!hasShears) {
                int p = pay(0, SHEARS_IRON);
                if (p != 0) return p;
                if (!dry) { iron -= SHEARS_IRON; hasShears = true; buyMsg("Shears"); }
                return 0;
            }
            boolean pick = pickTier <= axeTier;
            int t = (pick ? pickTier : axeTier) + 1;
            if (t > 4) return 2;
            int p = pay(TOOL_CUR[t], TOOL_COST[t]);
            if (p != 0) return p;
            if (!dry) {
                take(TOOL_CUR[t], TOOL_COST[t]);
                if (pick) pickTier = t; else axeTier = t;
                buyMsg((pick ? "pickaxe" : "axe") + " tier " + t);
            }
            return 0;
        }
        if (want.equals("upgrade")) {
            String u = pickUpgrade(mins, threatened);
            if (u == null) return 2;
            int c = TeamUpgrades.cost(key, u);
            int p = pay(3, c);
            if (p != 0) return p;
            if (!dry) { diamond -= c; TeamUpgrades.apply(key, u); TeamUpgrades.announce(key, label(), u); buyMsg("team upgrade " + u); }
            return 0;
        }
        return 2;
    }

    /** Called when the bot reaches a shop stand. Spends by priority; saves up when the top item is unaffordable. */
    public void buyAtShop() {
        Zombie b = bot();
        if (b == null) return;
        World w = b.getWorld();
        boolean bed = BlueNavigator.isBedAlive(w, key);
        long mins = minsPlayed(System.currentTimeMillis());
        boolean threatened = enemyNearBed(w);
        BlueNavigator.Node hn = BlueNavigator.nearestNode(b.getLocation());
        boolean homeShop = hn != null && hn.zone.equals(key);
        if (homeShop) bankWithdraw(w);                              // take the savings out of the team chest
        java.util.Arrays.fill(saving, false);
        bought.clear();
        while (blocks < blocksWanted && iron >= WOOL_IRON) { iron -= WOOL_IRON; blocks += WOOL_QTY; buyMsg("Wool x" + WOOL_QTY); }
        blocksWanted = 0;
        for (int guard = 0; guard < 12; guard++) {
            boolean did = false;
            for (String want : wants(bed, mins, threatened))
                if (tryBuy(want, false, mins, threatened) == 0) { did = true; break; }
            if (!did) break;
        }
        if (homeShop) {
            bankDeposit(w);                                         // what's left goes back in the chest (safe from death)
            if (isOpening()) openShopped = true;
        }
    }

    private boolean readyToShop(World w) {
        int[] bk = bankCounts(w);
        iron += bk[0]; gold += bk[1]; emerald += bk[2]; diamond += bk[3];
        try { return readyToShopRaw(w); }
        finally { iron -= bk[0]; gold -= bk[1]; emerald -= bk[2]; diamond -= bk[3]; }
    }

    /** True when the top non-block item is affordable (or nothing is left to buy). */
    private boolean readyToShopRaw(World w) {
        boolean bed = BlueNavigator.isBedAlive(w, key);
        long mins = Game.state == Game.State.PLAYING ? (System.currentTimeMillis() - Game.playingSince) / 60000L : 0L;
        boolean threatened = enemyNearBed(w);
        java.util.Arrays.fill(saving, false);
        bought.clear();
        for (String want : wants(bed, mins, threatened)) {
            if (want.equals("blocks") || want.equals("pearl") || want.equals("gapple")  || want.equals("bow") || want.equals("tnt") || want.equals("bedbug") || want.equals("golem")) continue;
            int r = tryBuy(want, true, mins, threatened);
            if (r == 0) return true;
            if (r == 1) return false;
        }
        return true;
    }

    private int noBlockAborts = 0;

    /** Bridge ran out of wool: straight to the shop (no route restart, so no back-and-forth loop). */
    public void bridgeOutOfBlocks() {
        isBridgeActive = false;
        BlueNavigator.Node a = null, c = null;
        if (route != null && route.currentIndex > 0) { a = route.path.get(route.currentIndex - 1); c = route.getCurrentNode(); }
        int missing = (a != null && c != null) ? BridgeBot.neededBlocks(a.loc, c.loc) : 16;
        BotTeam z = a != null ? BotTeam.of(a.zone) : null;
        noBlockAborts++;
        con("out of blocks mid-bridge (need ~" + missing + ", iron " + iron + ", abort #" + noBlockAborts + ")");
        if (z != null && iron >= WOOL_IRON && noBlockAborts < 3) {
            blocksWanted = missing + 8;
            route = null;
            island = z.key;
            moveStand(BlueNavigator.shops.get(island), ChatColor.AQUA + island + " Shop Stand");
            stage = Stage.POST_BREAK_SHOP;
            return;
        }
        blocks += missing + 8 + (noBlockAborts >= 3 ? 48 : 0);   // broke, stranded or looping: top up and carry on
        noBlockAborts = 0;
        abortBridge();
    }

    /** Dijkstra priced for what THIS bot is carrying (wool + iron). */
    private BlueNavigator.PathResult pathsFrom(BlueNavigator.Node start) {
        return BlueNavigator.dijkstra(start, blocks, iron);
    }

    /** False = not enough wool: the bot goes to the nearest team shop first (or scrapes together blocks if broke/stranded). */
    public boolean ensureBlocks(BlueNavigator.Node cur, BlueNavigator.Node next) {
        BlueNavigator.Edge ee = BlueNavigator.getEdge(cur, next);
        if (ee != null && ee.ext == 1) return true;       // already built: nothing to place
        int need = BridgeBot.neededBlocks(cur.loc, next.loc);
        if (blocks >= need) return true;
        BotTeam z = BotTeam.of(cur.zone);
        Zombie b = bot();
        if (z != null && iron >= WOOL_IRON && b != null && !enemyWithin(b, 8.0)) {
            blocksWanted = need + 8;
            route = null;
            island = z.key;
            moveStand(BlueNavigator.shops.get(island), ChatColor.AQUA + island + " Shop Stand");
            stage = Stage.POST_BREAK_SHOP;
            return false;
        }
        blocks = Math.max(blocks, need + 8);
        return true;
    }

    /** Stand at the generator collecting until it can afford its next big item (max 15 s, leaves if an enemy is near). */
    private boolean lingerAtGen(Zombie bot) {
        long now = System.currentTimeMillis();
        boolean opening = isOpening();
        if (genWaitUntil == 0L) genWaitUntil = now + (opening ? 5000L : 15000L);
        if (now >= genWaitUntil || enemyWithin(bot, 8.0) || (opening && iron >= 14) || readyToShop(bot.getWorld())) {
            genWaitUntil = 0L;
            return false;
        }
        return true;
    }

    // ================= BRAIN (step 5): goal scoring + commitment + personalities
    public enum Personality {
        AGGRESSIVE(1.35, 0.80, 0.70, 5.0), GREEDY(0.85, 1.40, 0.90, 7.0), DEFENSIVE(0.70, 1.00, 1.40, 9.0);
        public final double aggr, greed, caution, retreatHp;
        Personality(double a, double g, double c, double r) { aggr = a; greed = g; caution = c; retreatHp = r; }
    }
    public Goal goal = Goal.COLLECT;
    public Personality pers = Difficulty.current.rollPersonality();
    private long nextThink = 0L, goalMinUntil = 0L, lastDefenseAt = 0L;
    private double[] lastScores = new double[Goal.values().length];

    public double retreatHp() { return pers.retreatHp; }

    private double nodeCost(BlueNavigator.PathResult res, BlueNavigator.Node n) {
        return n != null && res.isReachable(n) ? res.costTo(n) : Double.MAX_VALUE;
    }

    private int bedDefense(World w, String team) {
        int n = 0;
        for (int layer = 1; layer <= 2; layer++)
            for (int[] p : BedDefense.layer(team, layer)) if (w.getBlockAt(p[0], p[1], p[2]).getType().isSolid()) n++;
        return n;
    }

    private boolean humanTeam(String t) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            BotTeam bt = Game.teamOf(p);
            if (bt != null && bt.key.equals(t)) return true;
        }
        return false;
    }

    /** The goal the stage machine is currently carrying out. */
    private Goal impliedGoal() {
        switch (stage) {
            case GENERATOR: case POST_BREAK_GEN: return goal == Goal.HEAL ? Goal.HEAL : Goal.COLLECT;
            case ITEM_SHOP: case POST_BREAK_SHOP: return (goal == Goal.HEAL || goal == Goal.DEFEND) ? goal : Goal.SHOP;
            case DEFEND: return Goal.DEFEND;
            case GATHER: return Goal.GATHER;
            case ROUTE: case POST_BREAK_BED:
                return (route != null && (key.equals(route.targetBedTeam) || route.targetBedTeam.startsWith("@"))) ? goal : Goal.RUSH_BED;
            case HUNT_TRAVEL: case HUNT_FOLLOW: return Goal.ATTACK;
        }
        return goal;
    }

    private double[] scores(Zombie bot, World w, long now) {
        double[] s = new double[Goal.values().length];
        double hpF = bot.getHealth() / 20.0;
        boolean bed = BlueNavigator.isBedAlive(w, key);
        long mins = minsPlayed(now);
        int[] bk = bankCounts(w);
        int wealth = iron + gold * 4 + emerald * 10 + diamond * 12 + bk[0] + bk[1] * 4 + bk[2] * 10 + bk[3] * 12;
        boolean ready = readyToShop(w);
        boolean threat = enemyNearBed(w);
        boolean opening = isOpening();

        BlueNavigator.Node here = BlueNavigator.nearestWalkable(bot.getLocation());
        BlueNavigator.PathResult res = pathsFrom(here);
        boolean home = here != null && here.zone.equals(key);
        double homeCost = home ? 0.0 : nodeCost(res, BlueNavigator.nodes.get(key + "_shop"));
        double away = home ? 0.0 : (homeCost == Double.MAX_VALUE ? 30.0 : Math.min(30.0, homeCost * 0.35));

        double bedCost = Double.MAX_VALUE;
        for (String t : BlueNavigator.getAliveEnemyBeds(w, key))
            bedCost = Math.min(bedCost, nodeCost(res, BlueNavigator.nodes.get(t + "_shop")));

        double foeCost = Double.MAX_VALUE, foeHp = 20.0;
        java.util.List<LivingEntity> foes = new java.util.ArrayList<LivingEntity>(w.getPlayers());
        for (TeamBot o : BotManager.all()) { Zombie z = o.bot(); if (o != this && z != null) foes.add(z); }
        for (LivingEntity le : foes) {
            if (!isEnemy(le)) continue;
            double c = nodeCost(res, BlueNavigator.nearestNode(le.getLocation()));
            if (c < foeCost) { foeCost = c; foeHp = le.getHealth(); }
        }

        double gear = swordTier() * 4 + armorTier * 5;
        double gc = (mins < 1 || now < gatherBanUntil || (bed && bedUnsafe(w)))
                ? Double.MAX_VALUE : pickGather(w, res, bk[3], mins);
        int stack = stackNeed();
        boolean underGeared = !opening && mins >= 1 && stack >= 3;
        // under-geared bots don't cross the map to die at a far bed: they stack up first
        double stackPen = underGeared ? Math.min(40.0, stack * 6.0) * (bedCost > 60 ? 1.0 : 0.5) : 0.0;
        double carry = diamond * 12 + emerald * 10 + gold * 2 + iron * 0.3;      // what we'd lose if we died right now
        double awayShop = carry >= 12 ? away * 0.3 : away;                       // carrying loot: running home is worth it

        s[Goal.COLLECT.ordinal()] = (28 + Math.max(0, 40 - wealth) * 0.5) * pers.greed - away;
        s[Goal.SHOP.ordinal()] = ((ready ? 50 + Math.min(30, wealth * 0.3) : 0) + (blocks < 8 ? 18 : 0)) * pers.greed
                + Math.min(45.0, carry * 1.3) - awayShop;
        s[Goal.DEFEND.ordinal()] = !bed ? 0 : (threat ? 95.0 * pers.caution
                : (now - lastDefenseAt > 90000L ? 30 + (mins >= 3 ? 12 : 0) : 4) * pers.caution - away);
        s[Goal.RUSH_BED.ordinal()] = bedCost == Double.MAX_VALUE ? 0
                : (52 + Math.min(20, gear) + (mins >= 2 ? 10 : 0) - Math.min(25, bedCost * 0.25) + (blocks >= 12 ? 4 : -6) - stackPen)
                * pers.aggr * (hpF < 0.5 ? 0.4 : 1.0);
        s[Goal.ATTACK.ordinal()] = foeCost == Double.MAX_VALUE ? 0
                : (42 + (20 - foeHp) * 0.6 - Math.min(25, foeCost * 0.3) + (bed ? 0 : 28) - stackPen * 0.5)
                * pers.aggr * (hpF < 0.5 ? 0.3 : 1.0);
        s[Goal.HEAL.ordinal()] = hpF >= 0.6 ? 0
                : (1.0 - hpF) * 120 * pers.caution * (gapples > 0 ? 0.35 : 1.0) - (home ? 0 : away * 0.5);
        s[Goal.GATHER.ordinal()] = gc == Double.MAX_VALUE ? 0
                : (40 + Math.min(30, stack * 5) + (gc < 45 ? 22 : 0) - Math.min(25, gc * 0.2)) * (hpF < 0.5 ? 0.3 : 1.0);

        // no bed + nobody on the diamond / middle islands: loot all the generators
        if (!bed && !opening && gc != Double.MAX_VALUE && gensEmpty(w)) {
            s[Goal.GATHER.ordinal()] += 30;
            s[Goal.RUSH_BED.ordinal()] *= 0.6;
            s[Goal.ATTACK.ordinal()] *= 0.7;
        }
        // no bed + an empty island with a live bed: go break it
        if (!bed && !opening && emptyBedIsland(w) && s[Goal.RUSH_BED.ordinal()] > 0) s[Goal.RUSH_BED.ordinal()] += 28;
        // opening rush: take out the closest team first, then feel free to stack up
        updateOpening(w, now);
        if (openingTarget != null) {
            if (!openingDone) {
                if (BlueNavigator.isBedAlive(w, openingTarget)) {
                    if (s[Goal.RUSH_BED.ordinal()] > 0) s[Goal.RUSH_BED.ordinal()] += (pers == Personality.AGGRESSIVE ? 70 : 45);
                } else if (s[Goal.ATTACK.ordinal()] > 0) {
                    s[Goal.ATTACK.ordinal()] += 50;
                }
                s[Goal.GATHER.ordinal()] *= 0.7;
                s[Goal.COLLECT.ordinal()] *= 0.7;
            } else if (gc != Double.MAX_VALUE) {
                s[Goal.GATHER.ordinal()] += 25;                 // neighbour is gone: go stack up
            }
        }
        // revenge: hunt the one who hurt us / their team's bed
        String rvTeam = revengeTeamKey();
        if (rvTeam != null && !opening) {
            if (s[Goal.ATTACK.ordinal()] > 0) s[Goal.ATTACK.ordinal()] += 30 * pers.aggr;
            if (BlueNavigator.isBedAlive(w, rvTeam) && s[Goal.RUSH_BED.ordinal()] > 0) s[Goal.RUSH_BED.ordinal()] += 22 * pers.aggr;
        }

        if (opening && openShopped && mins < 4) {
            s[Goal.RUSH_BED.ordinal()] += 80;
            s[Goal.COLLECT.ordinal()] *= 0.4;
            s[Goal.SHOP.ordinal()] *= 0.5;
        }
        return s;
    }

    private long gatherBanUntil = 0L, tripCommitUntil = 0L, lastBrDoneAt = 0L;
    private String pendFrom = "", pendTo = "", lastBrFrom = "", lastBrTo = "";

    /** An enemy is close enough to our bed that leaving it alone is risky. */
    private boolean bedUnsafe(World w) {
        Location bed = BlueNavigator.beds.get(key);
        if (bed == null || !BlueNavigator.isBedAlive(w, key)) return false;
        double r2 = 45.0 * 45.0;
        for (Player p : w.getPlayers())
            if (isEnemy(p) && p.getLocation().distanceSquared(bed) <= r2) return true;
        for (TeamBot o : BotManager.all()) {
            Zombie z = o.bot();
            if (o != this && z != null && isEnemy(z) && z.getLocation().distanceSquared(bed) <= r2) return true;
        }
        return false;
    }

    /** True if this bridge just undoes the one we finished in the last 20s (the ping-pong loop). */
    private boolean isPingPong(BlueNavigator.Node cur, BlueNavigator.Node next, Zombie bot) {
        if (System.currentTimeMillis() - lastBrDoneAt > 5000L) return false;
        if (!cur.zone.equals(lastBrTo) || !next.zone.equals(lastBrFrom)) return false;
        return !(goal == Goal.DEFEND || goal == Goal.HEAL);       // defending or fleeing may cross back
    }

    /** Start from where the bot really stands if it is within 2 blocks of the node (no teleport snap). */
    private Location bridgeStart(Zombie bot, Location node) {
        Location b = bot.getLocation();
        double dx = b.getX() - node.getX(), dz = b.getZ() - node.getZ();
        if (dx * dx + dz * dz <= 4.0 && Math.abs(b.getY() - node.getY()) <= 1.5
                && node.getWorld().getBlockAt(b.getBlockX(), node.getBlockY() - 1, b.getBlockZ()).getType().isSolid())
            return new Location(node.getWorld(), b.getX(), node.getY(), b.getZ());
        return node;
    }

    private void launchBridge(Zombie bot, BlueNavigator.Node cur, BlueNavigator.Node next) {
        BlueNavigator.lockBridge(cur, next);     // the first bridge between two islands is THE bridge for the whole game
        Location from = cur.loc, to = next.loc;
        for (BlueNavigator.Edge e : cur.edges)
            if (e.target == next && e.isBridge && e.liveShift != 0) {
                Location[] sl = BridgeBot.shiftLane(from, to, e.liveShift);
                from = sl[0]; to = sl[1];
                break;
            }
        brTo = to;
        pendFrom = cur.zone; pendTo = next.zone;
        BridgeBot.startBridging(plugin, this, bridgeStart(bot, from), to, bot);
    }

    private Location idleAnchor = null;
    private long idleSince = 0L, lastStuckAt = 0L;
    private int stuckStrikes = 0;

    private static double flat(Location a, Location b) {
        return Math.hypot(a.getX() - b.getX(), a.getZ() - b.getZ());
    }

    /** Standing still for 5s while it should be travelling: rethink; if that doesn't help, fireball over or go home. */
    private boolean unstick(Zombie bot, World w, long now) {
        Location l = bot.getLocation();
        if (idleAnchor == null || idleAnchor.getWorld() != l.getWorld()
                || Math.abs(l.getX() - idleAnchor.getX()) > 0.7 || Math.abs(l.getZ() - idleAnchor.getZ()) > 0.7
                || Math.abs(l.getY() - idleAnchor.getY()) > 1.0) {
            idleAnchor = l.clone(); idleSince = now; return false;
        }
        if (now - idleSince < 5000L) return false;

        // reasons to stand still on purpose
        // only a bot that is mid-route (still has somewhere to go) can count as stuck
        boolean travelling = (stage == Stage.ROUTE && route != null && !route.isFinished()) || stage == Stage.HUNT_TRAVEL;
        boolean atBed = false;                                          // standing at an enemy bed = breaking it, not stuck
        for (String t : BlueNavigator.getAliveEnemyBeds(w, key)) {
            Location bl = BlueNavigator.beds.get(t);
            if (bl != null && bl.getWorld() == l.getWorld() && flat(l, bl) < 7.0) { atBed = true; break; }
        }
        if (!travelling || isBridgeActive || atBed || mineBlock != null || mineBedTeam != null
                || stage == Stage.GENERATOR || stage == Stage.POST_BREAK_GEN
                || placing || enemyWithin(bot, 6.0)
                || now - lastBrDoneAt < 21000L) { idleSince = now; return false; }   // 21s = anti-ping-pong pause

        idleSince = now;
        stuckStrikes = (now - lastStuckAt < 60000L) ? stuckStrikes + 1 : 1;
        lastStuckAt = now;
        stopMining(bot);

        BlueNavigator.Node wn = BlueNavigator.nearestWalkable(l);
        boolean connected = wn != null && flat(l, wn.loc) < 8.0 && BridgeBot.voidGap(l, wn.loc) <= 1;   // standing on an island
        con("STUCK 5s (stage " + stage + ", strike " + stuckStrikes + (connected ? "" : ", marooned in the void") + ")");

        if (stuckStrikes == 1 && connected) {                          // 1st time: rethink the current goal from here
            enter(goal, bot, w, now);
            return true;
        }
        if (stuckStrikes >= 3 && connected) {                          // still stuck: back to the team island
            stuckStrikes = 0;
            goal = Goal.COLLECT; goalMinUntil = now + 8000L;
            redirectHome(bot, w, false);
            return true;
        }

        // 2nd time, or marooned (clutch block in the void): fireball jump to the next node of the route, else the nearest node
        BlueNavigator.Node nx = route != null ? route.peekNext() : null;
        Location tgt = nx != null ? nx.loc : null;
        if (tgt == null || flat(l, tgt) > 20.0) { nx = null; tgt = wn != null ? wn.loc : null; }
        if (tgt == null || flat(l, tgt) > 20.0 || (connected && flat(l, tgt) < 3.0)) {
            redirectHome(bot, w, false);
            return true;
        }
        con("fireball-jumping to " + (nx != null ? nx.zone : "nearest island"));
        isBridgeActive = true;
        if (nx != null) { route.advance(); moveStand(nx.loc, stage == Stage.HUNT_TRAVEL ? huntName : routeName()); }
        else route = null;
        BridgeBot.fireballJump(plugin, this, l, tgt, bot);
        return true;
    }

    // ===================== strategy helpers (scavenge / refuge / revenge) =====================
    private static final double SAFE_R = 28.0;          // an island is "occupied" if an enemy is this close to its bed
    private int[] refugeGen = null;
    private Material refugeMat = null;
    private LivingEntity revengeTarget = null;
    private long revengeUntil = 0L, revengeRollAt = 0L;
    private boolean bedWasAlive = false;

    private int scavDia = 0, scavEm = 0;
    private long scavPlanUntil = 0L;

    private int gatherChain = 0;
    private BlueRoute pausedRoute = null;
    private long pausedUntil = 0L;
    private final java.util.Set<String> lootedZones = new java.util.HashSet<String>();

    private boolean wantsLoot(World w) {
        return BlueNavigator.isBedAlive(w, key) && cheapestUpgrade() > 0 && minsPlayed(System.currentTimeMillis()) >= 1
                && goal != Goal.HEAL && !bedUnsafe(w);
    }

    /** Passing through a diamond / middle island: stop at its generator for a moment, then carry on with the route. */
    private boolean startPassGather(Zombie bot, World w, BlueNavigator.Node at) {
        boolean dia = at.zone.startsWith("diamond");
        if (dia ? diamond >= 8 : emerald >= 10) return false;
        int[][] gens = dia ? ResourceGens.diamonds() : ResourceGens.emeralds();
        int[] best = null;
        if (dia) {
            try { int idx = Integer.parseInt(at.zone.substring(7)) - 1; if (idx >= 0 && idx < gens.length) best = gens[idx]; }
            catch (NumberFormatException ex) { return false; }
        } else {
            double bd = Double.MAX_VALUE;
            for (int[] g : gens) {
                double d = at.loc.distanceSquared(new Location(w, g[0] + 0.5, g[1] + 1, g[2] + 0.5));
                if (d < bd) { bd = d; best = g; }
            }
        }
        if (best == null) return false;
        Material m = dia ? Material.DIAMOND : Material.EMERALD;
        if (ResourceGens.itemsAt(w, best, m) == 0 && ResourceGens.secsToDrop(dia) > 6) return false;   // nothing to grab soon
        gatherGen = best; gatherMat = m;
        pausedRoute = route; pausedUntil = System.currentTimeMillis() + 25000L;
        con("grabbing " + m + " on the way");
        arriveGather(bot);
        return true;
    }

    /** If a diamond island is a small detour, route through it so we pick diamonds up on the way. */
    private BlueRoute viaLoot(World w, BlueNavigator.PathResult res, BlueNavigator.Node target, String team,
                              List<BlueNavigator.Node> direct) {
        if (!wantsLoot(w)) return null;
        for (BlueNavigator.Node n : direct) if (n.zone.startsWith("diamond") || n.zone.equals("middle")) return null;   // already passes one
        double directCost = res.costTo(target);
        BlueNavigator.Node bestG = null;
        double bc = Double.MAX_VALUE;
        for (int i = 1; i <= ResourceGens.diamonds().length; i++) {
            List<BlueNavigator.Node> zl = BlueNavigator.zones.get("diamond" + i);
            if (zl == null) continue;
            for (BlueNavigator.Node n : zl) {
                if (!res.isReachable(n)) continue;
                double c = res.costTo(n);
                if (c < bc) { bc = c; bestG = n; }
            }
        }
        if (bestG == null) return null;
        BlueNavigator.PathResult r2 = pathsFrom(bestG);
        if (!r2.isReachable(target)) return null;
        if (bc + r2.costTo(target) > directCost * 1.35 + 25.0) return null;          // too far out of the way
        List<BlueNavigator.Node> joined = new java.util.ArrayList<BlueNavigator.Node>(res.pathTo(bestG));
        List<BlueNavigator.Node> leg2 = r2.pathTo(target);
        for (int i = 1; i < leg2.size(); i++) joined.add(leg2.get(i));
        return joined.size() < 2 ? null : new BlueRoute(team, joined);
    }

    /** Bedless bots pick a loose loot plan, and re-decide every 1-2 minutes. */
    private void rollScavPlan() {
        long now = System.currentTimeMillis();
        if (now < scavPlanUntil) return;
        scavPlanUntil = now + 60000L + RNG.nextInt(60000);
        int kind = RNG.nextInt(100);
        if (kind < 35)      { scavEm = 3 + RNG.nextInt(10); scavDia = 0; }                    // just emeralds
        else if (kind < 55) { scavDia = 1 + RNG.nextInt(5);  scavEm = 0; }                    // just diamonds
        else if (kind < 90) { scavEm = 2 + RNG.nextInt(6);   scavDia = 1 + RNG.nextInt(3); }  // a bit of both
        else                { scavEm = 8 + RNG.nextInt(9);   scavDia = 3 + RNG.nextInt(6); }  // go big
        con("scavenge plan: up to " + scavEm + " emeralds, " + scavDia + " diamonds");
    }

    private String openingTarget = null;
    private boolean openingDone = false;

    /** The enemy team whose bed is closest to ours. */
    private String nearestEnemyBed(World w) {
        Location mine = BlueNavigator.beds.get(key);
        if (mine == null) return null;
        String best = null;
        double bd = Double.MAX_VALUE;
        for (String t : BlueNavigator.getAliveEnemyBeds(w, key)) {
            Location b = BlueNavigator.beds.get(t);
            if (b == null) continue;
            double d = flatDist(mine, b);
            if (d < bd) { bd = d; best = t; }
        }
        return best;
    }

    private String entityTeamKey(LivingEntity e) {
        if (e instanceof Player) { BotTeam bt = Game.teamOf((Player) e); return bt == null ? null : bt.key; }
        return BotManager.teamKey(e);
    }

    /** Bed gone and nobody from that team left alive. */
    private boolean teamEliminated(String t, World w) {
        if (BlueNavigator.isBedAlive(w, t)) return false;
        for (TeamBot tb : BotManager.all()) if (tb.key.equals(t) && tb.isAlive()) return false;
        for (Player p : w.getPlayers()) {
            BotTeam bt = Game.teamOf(p);
            if (bt != null && bt.key.equals(t) && Game.targetable(p)) return false;
        }
        return true;
    }

    private void updateOpening(World w, long now) {
        if (openingTarget == null || openingDone) return;
        if (teamEliminated(openingTarget, w) || minsPlayed(now) >= 7 || !BlueNavigator.isBedAlive(w, key)) {
            openingDone = true;
            con("opening rush finished (" + openingTarget + ")");
        }
    }

    private static double flatDist(Location a, Location b) {
        return Math.sqrt((a.getX() - b.getX()) * (a.getX() - b.getX()) + (a.getZ() - b.getZ()) * (a.getZ() - b.getZ()));
    }

    /** Enemies (players + other teams' bots) within r blocks (flat) of c. */
    private int foesNear(World w, Location c, double r) {
        if (c == null) return 99;
        int n = 0;
        for (Player p : w.getPlayers()) if (isEnemy(p) && flatDist(p.getLocation(), c) <= r) n++;
        for (TeamBot o : BotManager.all()) {
            Zombie z = o.bot();
            if (o != this && z != null && isEnemy(z) && flatDist(z.getLocation(), c) <= r) n++;
        }
        return n;
    }

    /** Nobody is on the diamond / middle islands. */
    private boolean gensEmpty(World w) {
        for (int kind = 0; kind < 2; kind++) {
            int[][] gens = kind == 0 ? ResourceGens.diamonds() : ResourceGens.emeralds();
            for (int[] g : gens)
                if (foesNear(w, new Location(w, g[0] + 0.5, g[1] + 1, g[2] + 0.5), 20.0) > 0) return false;
        }
        return true;
    }

    /** Some enemy island still has its bed but nobody home. */
    private boolean emptyBedIsland(World w) {
        for (String t : BlueNavigator.getAliveEnemyBeds(w, key))
            if (foesNear(w, BlueNavigator.beds.get(t), SAFE_R) == 0) return true;
        return false;
    }

    /** Bedless bot with loot: go to the nearest team island with nobody near it and trade at its shop. */
    private boolean startSafeTrade(Zombie bot, World w) {
        BlueNavigator.Node start = BlueNavigator.nearestWalkable(bot.getLocation());
        if (start == null) return false;
        BlueNavigator.PathResult res = pathsFrom(start);
        String best = null;
        double bc = Double.MAX_VALUE;
        for (BotTeam t : BotTeam.values()) {
            if (t.key.equals(key)) continue;
            BlueNavigator.Node sn = BlueNavigator.nodes.get(t.key + "_shop");
            if (sn == null || !res.isReachable(sn)) continue;
            if (foesNear(w, BlueNavigator.beds.get(t.key), SAFE_R) > 0) continue;     // someone is there: unsafe
            double c = res.costTo(sn) + RNG.nextInt(25);                               // nearest, a little random
            if (c < bc) { bc = c; best = t.key; }
        }
        if (best == null) return false;
        List<BlueNavigator.Node> p = res.pathTo(BlueNavigator.nodes.get(best + "_shop"));
        if (p.size() < 2) return false;
        con("no bed - trading safely at " + best);
        stopMining(bot); clearHunt();
        route = new BlueRoute(best, p);
        route.currentIndex = 0;
        resumeFromHunt = false;
        goalMinUntil = System.currentTimeMillis() + 30000L;
        moveStand(route.getCurrentNode().loc, routeName());
        stage = Stage.ROUTE;
        return true;
    }

    /** Healing retreat: run to a safe refuge (empty island or free gens), never toward the chaser. */
    private boolean startRefuge(Zombie bot, World w) {
        long now = System.currentTimeMillis();
        BlueNavigator.Node start = BlueNavigator.nearestWalkable(bot.getLocation());
        if (start == null) return false;
        BlueNavigator.PathResult res = pathsFrom(start);
        Location me = bot.getLocation();
        LivingEntity atk = (lastAttacker != null && lastAttacker.isValid() && now - lastAttackedAt < 20000L) ? lastAttacker : null;
        boolean aggr = pers == Personality.AGGRESSIVE;

        String bestId = null;
        BlueNavigator.Node bestNode = null;
        double bc = Double.MAX_VALUE;
        int[] bGen = null;
        Material bMat = null;

        for (BotTeam t : BotTeam.values()) {                                   // 1) team islands (ours and everyone else's)
            BlueNavigator.Node n = BlueNavigator.nodes.get(t.key + "_shop");
            Location anchor = BlueNavigator.beds.get(t.key);
            if (n == null || anchor == null || !res.isReachable(n)) continue;
            if (foesNear(w, anchor, 26.0) > 0) continue;                       // occupied
            if (atk != null && flatDist(atk.getLocation(), anchor) < flatDist(me, anchor)) continue;   // chaser is closer to it
            double c = res.costTo(n) + RNG.nextInt(15);
            if (n.zone.equals(start.zone)) c += 40;                            // same island = same chaser
            if (t.key.equals(key)) c += aggr ? 12 : -15;                       // cautious bots like home, aggressive ones like a plan
            else if (aggr) c -= 8;
            if (c < bc) { bc = c; bestId = t.key; bestNode = n; bGen = null; bMat = null; }
        }
        for (int kind = 0; kind < 2; kind++) {                                 // 2) free diamond / middle gens: loot while healing
            boolean dia = kind == 0;
            int[][] gens = dia ? ResourceGens.diamonds() : ResourceGens.emeralds();
            for (int i = 0; i < gens.length; i++) {
                int[] g = gens[i];
                Location gl = new Location(w, g[0] + 0.5, g[1] + 1, g[2] + 0.5);
                List<BlueNavigator.Node> zl = BlueNavigator.zones.get(dia ? "diamond" + (i + 1) : "middle");
                if (zl == null) continue;
                BlueNavigator.Node bn = null;
                double bd = Double.MAX_VALUE;
                for (BlueNavigator.Node n : zl) { double d = n.loc.distanceSquared(gl); if (d < bd) { bd = d; bn = n; } }
                if (bn == null || !res.isReachable(bn)) continue;
                if (foesNear(w, gl, 16.0) > 0) continue;
                if (atk != null && flatDist(atk.getLocation(), gl) < flatDist(me, gl)) continue;
                double c = res.costTo(bn) + Math.sqrt(bd) + RNG.nextInt(15);
                if (bn.zone.equals(start.zone)) c += 40;
                c += aggr ? -25 : 10;
                if (c < bc) { bc = c; bestId = "gen"; bestNode = bn; bGen = g; bMat = dia ? Material.DIAMOND : Material.EMERALD; }
            }
        }
        if (bestId == null || bestNode == null) return false;                  // nowhere safe: caller falls back to going home

        refugeGen = bGen; refugeMat = bMat;
        stopMining(bot); clearHunt();
        con("fleeing to " + (bGen != null ? "the " + bMat + " gens" : bestId + " island") + " [" + pers + "]");
        List<BlueNavigator.Node> p = res.pathTo(bestNode);
        if (p.size() < 2) { route = null; arriveRefuge(bestId); return true; }
        route = new BlueRoute("@refuge:" + bestId, p);
        route.currentIndex = 0;
        resumeFromHunt = false;
        moveStand(route.getCurrentNode().loc, routeName());
        stage = Stage.ROUTE;
        return true;
    }

    private void arriveRefuge(String id) {
        Zombie zb = bot();
        if (zb == null) return;
        route = null; isBridgeActive = false;
        if (id.equals(key)) { arriveAtIsland(key); return; }                                   // home: normal arrival
        if (id.equals("gen") && refugeGen != null) { gatherGen = refugeGen; gatherMat = refugeMat; arriveGather(zb); return; }
        island = id;                                                                           // another island: heal at its generator
        stopMining(zb);
        sendToGenerator(id);
    }

    // ---- revenge
    private String revengeTeamKey() {
        if (revengeTarget == null || System.currentTimeMillis() > revengeUntil || !isEnemy(revengeTarget)) return null;
        if (revengeTarget instanceof Player) { BotTeam bt = Game.teamOf((Player) revengeTarget); return bt == null ? null : bt.key; }
        return BotManager.teamKey(revengeTarget);
    }

    /** Someone hit us: maybe hold a grudge (rolled at most once every 30s). */
    private void maybeRevenge(LivingEntity who) {
        long now = System.currentTimeMillis();
        if (now < revengeUntil || now - revengeRollAt < 30000L) return;
        revengeRollAt = now;
        int chance = pers == Personality.AGGRESSIVE ? 40 : pers == Personality.DEFENSIVE ? 12 : 22;
        if (RNG.nextInt(100) >= chance) return;
        revengeTarget = who;
        revengeUntil = now + 120000L;
        con("REVENGE: wants to get " + (who instanceof Player ? ((Player) who).getName() : "an enemy bot"));
    }

    /** Our bed just broke: whoever is closest to it did it. */
    private void onBedLost(World w, long now) {
        Location bed = BlueNavigator.beds.get(key);
        if (bed == null) return;
        LivingEntity culprit = null;
        double bd = 20.0;
        for (Player p : w.getPlayers()) {
            double d = flatDist(p.getLocation(), bed);
            if (isEnemy(p) && d < bd) { bd = d; culprit = p; }
        }
        for (TeamBot o : BotManager.all()) {
            Zombie z = o.bot();
            if (o == this || z == null || !isEnemy(z)) continue;
            double d = flatDist(z.getLocation(), bed);
            if (d < bd) { bd = d; culprit = z; }
        }
        if (culprit == null) return;
        int chance = pers == Personality.AGGRESSIVE ? 85 : pers == Personality.DEFENSIVE ? 40 : 60;
        if (RNG.nextInt(100) >= chance) return;
        revengeTarget = culprit;
        revengeUntil = now + 150000L;
        con("REVENGE: bed broken by " + (culprit instanceof Player ? ((Player) culprit).getName() : "an enemy bot"));
    }

    private long lastSuffCheck = 0L;
    private long alarmCd = 0L;

    private void think(Zombie bot, World w) {
        long now = System.currentTimeMillis();
        if (!isBridgeActive && now - lastSuffCheck > 200L) {          // buried under a placed block? dig out
            lastSuffCheck = now;
            if (BridgeBot.breakSuffocating(bot)) con("suffocating - broke the block on me");
        }
        if (now < nextThink) return;
        nextThink = now + 250L + Difficulty.current.reactionMs / 2 + RNG.nextInt(250);
        if (Game.state != Game.State.PLAYING) return;
        if (seenStart != Game.playingSince) {
            seenStart = Game.playingSince;
            chatPers = BotChat.roll();
            pers = Difficulty.current.rollPersonality();
            opened = false; openShopped = false;
            revengeTarget = null; revengeUntil = 0L; bedWasAlive = true; scavPlanUntil = 0L;
            openingDone = false;
            openingTarget = nearestEnemyBed(w);                 // everyone knows who their first rush is
            if (openingTarget != null) con("opening rush target: " + openingTarget);
            goal = Goal.COLLECT; goalMinUntil = 0L;
        }
        if (!kitted && (stage == Stage.GENERATOR || stage == Stage.ITEM_SHOP)) return;
        if (postVoidDefend) {                       // we respawned after a "void": go straight to defending the bed
            postVoidDefend = false;
            if (BlueNavigator.isBedAlive(w, key)) { order = BotChat.Cmd.DEF; orderStart = now; orderUntil = now + 30000L; orderStarted = false; orderBot = null; orderPlayer = null; }
        }
        if (splitAfterRespawn) {                      // someone typed "split" while we were respawning: go stand by the generator
            splitAfterRespawn = false;
            order = BotChat.Cmd.SPLIT; orderStart = now; orderUntil = now + 30000L; orderStarted = false;
            orderBot = splitBot; orderPlayer = splitPlayer; orderSpot = null;
        }
        goal = impliedGoal();
        boolean bedNow = BlueNavigator.isBedAlive(w, key);
        if (bedWasAlive && !bedNow) onBedLost(w, now);
        bedWasAlive = bedNow;
        chatTalk(bot, w, now);
        bankHabit(bot, w, now);
        // ALARM: an enemy is near our bed while we're home -> stop what we're doing and go for THAT enemy
        if (now >= alarmCd && !isBridgeActive && stage != Stage.DEFEND && stage != Stage.HUNT_TRAVEL && stage != Stage.HUNT_FOLLOW
                && BlueNavigator.isBedAlive(w, key) && bot.getHealth() >= 4.0 && TeamUpgrades.onIsland(bot, key)) {
            LivingEntity in = intruder(w, 34.0);
            if (in != null && !enemyWithin(bot, 5.0)) {
                alarmCd = now + 1500L;
                con("ALARM: " + (in instanceof Player ? ((Player) in).getName() : "an enemy bot") + " is near our bed - intercepting");
                goal = Goal.DEFEND;
                goalMinUntil = now + 8000L;
                stopMining(bot);
                interceptHunt(bot, in);
                return;
            }
        }

        if (unstick(bot, w, now)) return;
        if (voiding && voidTick(bot, now)) return;
        if (orderThink(bot, w, now)) return;
        if (stage == Stage.DEFEND || placing || mineBlock != null || isBridgeActive || enemyWithin(bot, 5.0)) return;
        double[] s = scores(bot, w, now);
        lastScores = s;
        // enemy at our bed: defending beats every rush / gather plan, for every personality and difficulty
        Location myBed = BlueNavigator.beds.get(key);
        if (myBed != null && BlueNavigator.isBedAlive(w, key) && foesNear(w, myBed, 30.0) > 0) {
            s[Goal.DEFEND.ordinal()] = Math.max(s[Goal.DEFEND.ordinal()], 130.0);
            s[Goal.RUSH_BED.ordinal()] *= 0.15;
            s[Goal.GATHER.ordinal()] = 0;
        }
        Goal cur = goal, best = cur;
        double bs = s[cur.ordinal()] + (now < goalMinUntil ? 22.0 : 8.0)
                + ((stage == Stage.ROUTE || stage == Stage.HUNT_TRAVEL) ? 15.0 : 0.0);   // mid-trip: don't turn around for small reasons
        for (Goal g : Goal.values()) if (g != cur && s[g.ordinal()] > bs) { bs = s[g.ordinal()]; best = g; }
        boolean critical = best == Goal.DEFEND || (best == Goal.HEAL && bot.getHealth() < 8.0);
        if (best != cur && now < tripCommitUntil && !critical) best = cur;   // just crossed a bridge: finish the trip
        if (best != cur) enter(best, bot, w, now);
    }

    private void enter(Goal g, Zombie bot, World w, long now) {
        StringBuilder sb = new StringBuilder();
        for (Goal x : Goal.values()) sb.append(x.name().charAt(0)).append(x.name().length() > 1 ? x.name().charAt(1) : ' ')
                .append(' ').append((int) lastScores[x.ordinal()]).append("  ");
        con("goal " + goal + " -> " + g + " [" + pers + "]  " + sb.toString().trim());
        goal = g;
        goalMinUntil = now + GOAL_MIN_MS[g.ordinal()];
        switch (g) {
            case GATHER: startGather(bot, w); break;
            case COLLECT: redirectHome(bot, w, false); break;
            case SHOP:    redirectHome(bot, w, true); break;
            case HEAL:    if (!startRefuge(bot, w)) redirectHome(bot, w, false); break;
            case DEFEND:  defenseChecked = false; redirectHome(bot, w, true); break;
            case RUSH_BED:
                stopMining(bot); clearHunt(); route = null; resumeFromHunt = true;
                if (!beginRoute(w)) resumeFromHunt = false;
                break;
            case ATTACK:
                stopMining(bot); route = null;
                beginHunt(bot, w);
                break;
        }
    }

    /** Back to the home island (through bridges if needed), then generator or shop. */
    private void redirectHome(Zombie bot, World w, boolean toShop) {
        stopMining(bot);
        clearHunt();
        route = null;
        BlueNavigator.Node start = BlueNavigator.nearestWalkable(bot.getLocation());
        if (start == null || start.zone.equals(key)) {
            island = key;
            if (toShop) { moveStand(BlueNavigator.shops.get(key), ChatColor.AQUA + team.display + " Item Shop Stand"); stage = Stage.ITEM_SHOP; }
            else sendToGenerator(key);
            return;
        }
        List<BlueNavigator.Node> p = BlueNavigator.findPath(start, BlueNavigator.nodes.get(key + "_shop"));
        if (p.size() < 2) return;                                   // unreachable: carry on
        route = new BlueRoute(key, p);
        route.currentIndex = 0;
        resumeFromHunt = false;
        moveStand(route.getCurrentNode().loc, routeName());
        stage = Stage.ROUTE;
    }

    private boolean brainDefend() {
        boolean yes = goal == Goal.DEFEND || RNG.nextInt(100) < (int) (DEFEND_CHANCE * pers.caution);
        if (yes) lastDefenseAt = System.currentTimeMillis();
        return yes;
    }

    /** Asked before leaving a shop: true if the brain sent the bot somewhere else (collect / heal / defend / fight). */
    private boolean brainStay(Zombie bot, World w) {
        Stage before = stage;
        nextThink = 0L;
        think(bot, w);
        return stage != before;
    }

    public String debugLine() {
        Zombie b = bot();
        String st = b == null ? (respawnPending ? "respawning" : "dead/eliminated")
                : "hp " + (int) b.getHealth() + " " + stage;
        return team.chat + team.display + " §7" + pers + " §f" + goal + " §8| §7" + st
                + " §8| §7Fe" + iron + " Au" + gold + " Em" + emerald + " Di" + diamond + " blk" + blocks;
    }

    // ------------------------------------------------------------------ stands
    private ArmorStand spawnStand(Location loc, String name) {
        shopStandUsed = false;
        ArmorStand s = (ArmorStand) loc.getWorld().spawnEntity(loc, EntityType.ARMOR_STAND);
        s.setCustomName(name);
        s.setVisible(false);
        s.setMarker(true);                       // no hitbox: blocks can be placed through it
        s.setCustomNameVisible(SHOW_STANDS);
        s.setGravity(false);
        s.setMetadata("team_stand", new FixedMetadataValue(plugin, key));
        return s;
    }

    private void moveStand(Location loc, String name) {
        shopStandUsed = false;
        if (loc == null) return;
        long now = System.currentTimeMillis();
        if (lastGuideTarget != null && stand != null && stand.isValid() && lastGuideTarget.getWorld() == loc.getWorld()
                && flat(lastGuideTarget, loc) < 1.0 && now - lastGuideAt < 1500L) {
            stand.setCustomName(name);                    // same goal asked again: keep the current guide path
            return;
        }
        guide.clear();
        Location first = loc;
        Zombie z = bot();
        if (z != null && z.isValid() && !isBridgeActive && z.isOnGround() && z.getWorld() == loc.getWorld()) {
            try {
                List<Location> path = FlatPath.find(z.getWorld(), z.getLocation(), loc);
                if (path != null && path.size() > 1) { guide.addAll(path); first = guide.removeFirst(); }
            } catch (Throwable ignored) { guide.clear(); first = loc; }
        }
        lastGuideTarget = loc.clone();
        lastGuideAt = now;
        if (stand == null || !stand.isValid()) { stand = spawnStand(first, name); return; }
        stand.teleport(first);
        stand.setCustomName(name);
    }

    // ------------------------------------------------------------------ equipment
    private ItemStack unbreakable(Material m) {
        ItemStack i = new ItemStack(m);
        org.bukkit.inventory.meta.ItemMeta meta = i.getItemMeta();
        if (meta != null) { meta.spigot().setUnbreakable(true); i.setItemMeta(meta); }
        return i;
    }

    private ItemStack leather(Material m) {
        ItemStack i = new ItemStack(m);
        LeatherArmorMeta meta = (LeatherArmorMeta) i.getItemMeta();
        if (meta != null) { meta.setColor(team.color); meta.spigot().setUnbreakable(true); i.setItemMeta(meta); }
        return i;
    }

    private ItemStack armorPiece(boolean legs) {
        switch (armorTier) {
            case 1:  return unbreakable(legs ? Material.CHAINMAIL_LEGGINGS : Material.CHAINMAIL_BOOTS);
            case 2:  return unbreakable(legs ? Material.IRON_LEGGINGS      : Material.IRON_BOOTS);
            case 3:  return unbreakable(legs ? Material.DIAMOND_LEGGINGS   : Material.DIAMOND_BOOTS);
            default: return leather(legs ? Material.LEATHER_LEGGINGS : Material.LEATHER_BOOTS);
        }
    }

    private void applyArmor(EntityEquipment eq) {
        eq.setLeggings(armorPiece(true));  eq.setLeggingsDropChance(0f);
        eq.setBoots(armorPiece(false));    eq.setBootsDropChance(0f);
        enchantArmor(eq);
    }

    private void enchantArmor(EntityEquipment eq) {
        org.bukkit.enchantments.Enchantment pr = org.bukkit.enchantments.Enchantment.PROTECTION_ENVIRONMENTAL;
        int lvl = TeamUpgrades.get(key).prot;
        ItemStack[] a = {eq.getHelmet(), eq.getChestplate(), eq.getLeggings(), eq.getBoots()};
        for (int i = 0; i < 4; i++) {
            if (a[i] == null) continue;
            ItemStack s = a[i].clone();
            s.removeEnchantment(pr);
            if (lvl > 0) s.addUnsafeEnchantment(pr, lvl);
            if (i == 0) eq.setHelmet(s); else if (i == 1) eq.setChestplate(s);
            else if (i == 2) eq.setLeggings(s); else eq.setBoots(s);
        }
    }

    /** Re-applies team upgrades to the live bot (called on purchase / reset). */
    public void refreshGear() {
        Zombie z = bot();
        if (z == null || z.getEquipment() == null) return;
        enchantArmor(z.getEquipment());
        ItemStack h = z.getEquipment().getItemInHand();
        if (h != null && h.getType().name().endsWith("_SWORD")) z.getEquipment().setItemInHand(swordItem());
    }

    public void equip(Zombie z) {
        EntityEquipment eq = z.getEquipment();
        if (eq == null) return;
        eq.setHelmet(leather(Material.LEATHER_HELMET));         eq.setHelmetDropChance(0f);
        eq.setChestplate(leather(Material.LEATHER_CHESTPLATE)); eq.setChestplateDropChance(0f);
        applyArmor(eq);
        eq.setItemInHand(swordItem());                 eq.setItemInHandDropChance(0f);
    }

    public void applyShopUpgrade(Zombie bot, int visit) {
        EntityEquipment eq = bot.getEquipment();
        if (eq == null) return;
        switch (visit) {
            case 2: sword = Material.STONE_SWORD;   eq.setItemInHand(swordItem()); break;
            case 3: armorTier = Math.min(3, armorTier + 1); applyArmor(eq); break;
            case 4: gapples = 1 + RNG.nextInt(6); break;
            case 5: armorTier = Math.min(3, armorTier + 1); applyArmor(eq); break;
            case 6: sword = Material.IRON_SWORD;    eq.setItemInHand(swordItem()); break;
            case 7: armorTier = Math.min(3, armorTier + 1); applyArmor(eq); break;
            case 8: sword = Material.DIAMOND_SWORD; eq.setItemInHand(swordItem()); break;
            default: return;
        }
        eq.setItemInHandDropChance(0f);
    }

    public ItemStack swordItem() {
        ItemStack s = new ItemStack(sword);
        if (TeamUpgrades.get(key).sharp) s.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.DAMAGE_ALL, 1);
        return s;
    }

    private void shopVisit() {
        Zombie b = bot();
        int upgrades = Math.random() < 0.35 ? 2 : 1;
        for (int i = 0; i < upgrades; i++) {
            shopVisits++;
            if (b != null) applyShopUpgrade(b, shopVisits);
        }
        //buyTool();
        buyExtras();
    }

    private void buyExtras() {
        if (Game.state != Game.State.PLAYING || System.currentTimeMillis() - Game.playingSince < 120000L) return;
        if (RNG.nextInt(100) >= 50) return;                      // may buy nothing
        String[] items = {"forge", "haste", "sharp", "prot", "blind", "fatigue", "heal"};
        java.util.List<String> o = new java.util.ArrayList<String>();
        for (String i : items) if (TeamUpgrades.cost(key, i) >= 0) o.add(i);   // protection goes 1 -> 4 in order
        if (!o.isEmpty()) TeamUpgrades.apply(key, o.get(RNG.nextInt(o.size())));
    }

    private void buyTool() {
        if (RNG.nextInt(100) >= 50) return;
        if (!hasShears) { hasShears = true; return; }
        if (RNG.nextBoolean() && pickTier < 4) { pickTier++; return; }
        if (axeTier < 4) axeTier++; else if (pickTier < 4) pickTier++;
    }

    private Material toolFor(Material m) {
        if (m == Material.WOOL) return hasShears ? Material.SHEARS : sword;
        if (m == Material.WOOD) return axeTier > 0 ? AXES[axeTier] : sword;
        if (m == Material.ENDER_STONE) return pickTier > 0 ? PICKS[pickTier] : sword;
        return sword;
    }

    // ------------------------------------------------------------------ tick (called by BotManager every 2 ticks)
    public void tick() {
        collect(bot());
        if (isBridgeActive || stand == null || !stand.isValid()) return;
        Zombie bot = bot();
        if (bot == null || bot.hasMetadata("landing_momentum") || bot.hasMetadata("is_bridging")) return;
        if (!kitted && stage != Stage.GENERATOR && stage != Stage.ITEM_SHOP) {
            route = null; clearHunt(); resumeTo = null;
            stage = Stage.GENERATOR;
            moveStand(BlueNavigator.gens.get(key), genName());
        }
        if (resumeTo != null && tickResume(bot)) return;
        World w = bot.getWorld();
        think(bot, w);

        if (stage == Stage.DEFEND) { tickDefense(bot, w); return; }
        if (stage == Stage.ROUTE || stage == Stage.POST_BREAK_BED) { if (tickMining(bot)) return; }
        else if (mineBlock != null || toolEquipped || crouching) stopMining(bot);
        // Never interrupt the bed -> generator -> shop loop, or the bot skips its upgrades.
        // Also wait until the first home-shop visit is done.
        if ((stage == Stage.ROUTE || (stage == Stage.ITEM_SHOP && homeShopVisited)))
            maybeSwitchToFinalKill(bot, w);
        if (stage == Stage.HUNT_TRAVEL || stage == Stage.HUNT_FOLLOW) tickHunt(bot, w);
        if (stage == Stage.HUNT_FOLLOW) return;
        if (stand == null || !stand.isValid()) return;

        if (!guide.isEmpty()) {
            Location sl = stand.getLocation(), bl = bot.getLocation();
            if (flat(bl, sl) <= 1.8 && Math.abs(bl.getY() - sl.getY()) <= 2.5) stand.teleport(guide.removeFirst());
            return;
        }

        double near = (stage == Stage.ROUTE || stage == Stage.HUNT_TRAVEL) ? 20.25 : 9.0;   // 4.5 blocks while travelling
        if (bot.getLocation().distanceSquared(stand.getLocation()) <= near) handleProximity(bot, w);
    }

    // ------------------------------------------------------------------ death / respawn
    public void onDeath(Zombie dead) {
        if (live != null && !live.equals(dead)) return; // stale bot, ignore
        live = null;
        World w = world();
        if (w == null) return;
        if (!respawnPending) {   // downgrade once per death; shears are kept
            if (pickTier > 0) pickTier = Math.max(1, pickTier - 1);
            if (axeTier > 0) axeTier = Math.max(1, axeTier - 1);
        }

        resetState();
        wipeWallet();
        opened = true;
        moveStand(BlueNavigator.gens.get(key), genName());

        if (respawnPending) return;
        if (!BlueNavigator.isBedAlive(w, key)) {
            announceEliminated();
            return;
        }
        respawnPending = true;
        Bukkit.getScheduler().runTaskLater(plugin, new Runnable() {
            @Override public void run() { respawn(); }
        }, RESPAWN_DELAY_TICKS);
    }

    private long seenStart = -1L;

    /** Opening rush ends after 3 minutes, on death, or when we reach an enemy island. */
    private boolean isOpening() {
        return pers == Personality.AGGRESSIVE && !opened && minsPlayed(System.currentTimeMillis()) < 3;
    }

    /** How under-geared the team is: 0 = stacked, 8 = naked. */
    private int stackNeed() {
        TeamUpgrades.State u = TeamUpgrades.get(key);
        int n = 0;
        if (!u.sharp) n++;
        if (u.prot < 2) n += 2 - u.prot;
        if (!u.heal) n++;
        n += Math.max(0, 2 - armorTier);
        n += Math.max(0, 2 - swordTier());
        return n;
    }

    public int[] takeWallet() {
        int[] w = {iron, gold, emerald, diamond};
        iron = gold = emerald = diamond = 0;
        return w;
    }

    public void giveLoot(int[] l) {
        iron += l[0]; gold += l[1]; emerald += l[2]; diamond += l[3];
        con("looted Fe" + l[0] + " Au" + l[1] + " Em" + l[2] + " Di" + l[3]);
    }

    // ================= TEAM CHAT =================
    public BotChat.Pers chatPers = BotChat.roll();
    private BotChat.Cmd order = null;
    private long orderStart = 0L, orderUntil = 0L, orderRepath = 0L, chatCd = 0L, incCd = 0L;
    private boolean orderStarted = false;
    private TeamBot orderBot = null;
    private Player orderPlayer = null;
    private String orderZone = null;
    private Location orderSpot = null;
    private boolean postVoidDefend = false;
    private long orderBankUntil = 0L, lastBankAt = 0L;
    public boolean voiding = false;
    private long voidStart = 0L, takeAt = 0L, wantUntil = 0L;
    private double voidY0 = 0.0;
    private Location voidSpot = null;
    private Block voidChest = null;
    private String wantUpgrade = null;
    private static final double TAKE_MIN = 15.0;                 // "take" only works when the bot is at least this far away
    private boolean splitAfterRespawn = false;
    private TeamBot splitBot = null; private Player splitPlayer = null;
    // fake-stored items (come back on respawn)
    private boolean stashed = false;
    private int sIron, sGold, sEm, sDia, sPearls, sGapples, sBlocks;
    private Material sSword = Material.WOOD_SWORD;
    private final java.util.Map<BotChat.Cmd, Long> said = new java.util.EnumMap<BotChat.Cmd, Long>(BotChat.Cmd.class);

    /** A teammate (player or bot) typed something. Called by BotChat. */
    public void hear(BotChat.Cmd c, Entity from, TeamBot fromBot, String text) {
        if (c == BotChat.Cmd.DEF_ACK || Game.state != Game.State.PLAYING) return;
        Zombie z = bot();
        if (z == null) {                                   // dead, waiting for the respawn timer: "split" is remembered
            if (respawnPending && c == BotChat.Cmd.SPLIT && BotChat.obeys(chatPers, c)) {
                splitAfterRespawn = true; splitBot = fromBot; splitPlayer = from instanceof Player ? (Player) from : null;
                reply(from, c, true);
            }
            return;
        }
        if (!BotChat.obeys(chatPers, c)) { reply(from, c, false); return; }
        World w = z.getWorld();
        long now = System.currentTimeMillis();
        boolean def = c == BotChat.Cmd.INC || c == BotChat.Cmd.DEF || c == BotChat.Cmd.VOID;
        boolean bed = BlueNavigator.isBedAlive(w, key);
        if (def && !bed) { reply(from, c, false); return; }                        // no bed: can't void / defend
        if (!def && intruder(w, 34.0) != null) { reply(from, c, false); return; }   // enemy at our base: fight, ignore the chat
        if (c == BotChat.Cmd.GAPPLE && gapples <= 0) { reply(from, c, false); return; }
        if (c == BotChat.Cmd.TAKE && (from == null || flat(z.getLocation(), from.getLocation()) > TAKE_MIN)) { reply(from, c, false); return; }
        if (c == BotChat.Cmd.BUY) {
            String u = BotChat.upgradeOf(text);
            if (u == null || TeamUpgrades.cost(key, u) < 0) { reply(from, c, false); return; }     // unknown or already maxed
            wantUpgrade = u; wantUntil = now + 300000L;                            // save up for it for up to 5 minutes
            reply(from, c, true);
            return;
        }
        order = c; orderStart = now; orderUntil = now + 30000L;
        orderStarted = false; orderRepath = 0L; orderZone = null; orderSpot = null; takeAt = 0L;
        orderBot = fromBot; orderPlayer = from instanceof Player ? (Player) from : null;
        nextThink = 0L;
        reply(from, c, true);
    }

    /** Short feedback in team chat so the player knows the bot got the command. Only for players. */
    private void reply(Entity from, BotChat.Cmd c, boolean yes) {
        if (!(from instanceof Player)) return;
        int pct = chatPers == BotChat.Pers.TALKATIVE ? 100 : chatPers == BotChat.Pers.INFORMATIVE ? 50 : 0;
        if (RNG.nextInt(100) >= pct) return;
        final String t = BotChat.replyText(c, yes);
        Bukkit.getScheduler().runTaskLater(plugin, new Runnable() {
            @Override public void run() { BotChat.say(TeamBot.this, t); }
        }, 10L + RNG.nextInt(25));
    }

    private Entity orderSrc() {
        if (orderBot != null) return orderBot.bot();
        if (orderPlayer != null && orderPlayer.isOnline() && !orderPlayer.isDead()) return orderPlayer;
        return null;
    }

    private void finishOrder(Zombie bot) {
        order = null; orderBot = null; orderPlayer = null;
        goalMinUntil = 0L; nextThink = 0L;
        if (stage == Stage.CHAT) backToNormal(bot);
    }

    private void backToNormal(Zombie bot) {
        clearHunt(); route = null; resumeFromHunt = true;
        stage = Stage.ITEM_SHOP; nextSearchTime = 0L; nextThink = 0L;
        moveStand(bot.getLocation(), ChatColor.AQUA + team.display + " Idle Stand");
    }

    /** Go to a location next to a teammate (route over bridges if needed), then keep the guide stand on them. */
    private boolean meetTick(Zombie bot, World w, Location tl, long now) {
        BlueNavigator.Node a = BlueNavigator.nearestWalkable(bot.getLocation());
        BlueNavigator.Node b = BlueNavigator.nearestWalkable(tl);
        if (a == null || b == null) return false;
        if (!a.zone.equals(b.zone)) {
            boolean onMeet = route != null && route.targetBedTeam.equals("@meet") && b.zone.equals(orderZone);
            if (!onMeet && now >= orderRepath) {
                orderRepath = now + 4000L; orderZone = b.zone;
                List<BlueNavigator.Node> p = BlueNavigator.findPath(a, b);
                if (p.size() >= 2) {
                    stopMining(bot); clearHunt();
                    route = new BlueRoute("@meet", p); route.currentIndex = 0; resumeFromHunt = false;
                    moveStand(route.getCurrentNode().loc, routeName());
                    stage = Stage.ROUTE;
                }
            }
            return true;
        }
        holdAt(bot, tl);
        return true;
    }

    private void holdAt(Zombie bot, Location spot) {
        if (stage != Stage.CHAT) { stage = Stage.CHAT; route = null; clearHunt(); stopMining(bot); }
        if (stand == null || !stand.isValid()) stand = spawnStand(spot, huntName);
        else if (stand.getLocation().distanceSquared(spot) > 0.5) { guide.clear(); stand.teleport(spot); }
    }

    /** Carries out the current chat order. Returns true when it handled this think (skip the normal brain). */
    private boolean orderThink(Zombie bot, World w, long now) {
        if (order == null) { if (stage == Stage.CHAT) backToNormal(bot); return false; }
        BotChat.Cmd o = order;
        boolean def = o == BotChat.Cmd.INC || o == BotChat.Cmd.DEF || o == BotChat.Cmd.VOID;
        if (now > orderUntil || (def && !BlueNavigator.isBedAlive(w, key))) { finishOrder(bot); return false; }
        LivingEntity in = intruder(w, 34.0);
        if (in != null && !def) { finishOrder(bot); return false; }     // emergency: enemy at our base beats the chat
        if (isBridgeActive || placing || mineBlock != null) return false;
        boolean home = TeamUpgrades.onIsland(bot, key);
        Entity src = orderSrc();
        switch (o) {
            case INC: case DEF: {
                if (!orderStarted) {
                    orderStarted = true;
                    int pct = chatPers == BotChat.Pers.TALKATIVE ? 60 : chatPers == BotChat.Pers.INFORMATIVE ? 25 : 0;
                    if (RNG.nextInt(100) < pct) BotChat.say(this, BotChat.text(this, BotChat.Cmd.DEF_ACK, null));
                    if (stage != Stage.DEFEND) enter(Goal.DEFEND, bot, w, now);
                }
                if (!home) return true;                                   // still on the way back
                if (o == BotChat.Cmd.INC && in == null && now - orderStart > 3000L) finishOrder(bot);   // nobody left at the bed
                return false;
            }
            case COME: case HELP: case FOLLOW: {
                if (src == null) { finishOrder(bot); return false; }
                Location tl = src.getLocation();
                boolean there = flat(bot.getLocation(), tl) <= 3.5 && Math.abs(bot.getLocation().getY() - tl.getY()) <= 3.0;
                if (there && o == BotChat.Cmd.COME) { finishOrder(bot); return false; }
                if (there && o == BotChat.Cmd.HELP && now - orderStart > 4000L && closestEnemy(bot, 12.0) == null) { finishOrder(bot); return false; }
                return meetTick(bot, w, tl, now);                         // FOLLOW keeps following for the full 30 s
            }
            case GAPPLE: {
                if (gapples <= 0 || src == null) { finishOrder(bot); return false; }
                Location tl = src.getLocation();
                if (flat(bot.getLocation(), tl) > 4.5 || Math.abs(bot.getLocation().getY() - tl.getY()) > 3.0)
                    return meetTick(bot, w, tl, now);
                int give = gapples >= 2 ? gapples / 2 : 1;                // half of them, or the single one
                gapples -= give;
                if (orderBot != null) orderBot.gapples = Math.min(16, orderBot.gapples + give);
                else {
                    Item it = w.dropItem(bot.getEyeLocation(), new ItemStack(Material.GOLDEN_APPLE, give));
                    org.bukkit.util.Vector v = tl.toVector().subtract(bot.getLocation().toVector()).setY(0);
                    if (v.lengthSquared() > 0.01) v.normalize().multiply(0.3);
                    it.setVelocity(v.setY(0.2));
                    it.setPickupDelay(10);
                    it.setMetadata("gapple_gift", new org.bukkit.metadata.FixedMetadataValue(plugin, true));
                }
                finishOrder(bot);
                return false;
            }
            case SPLIT: {
                Location g = BlueNavigator.gens.get(key);
                if (g == null) { finishOrder(bot); return false; }
                if (!home) {
                    if (!orderStarted) { orderStarted = true; stopMining(bot); redirectHome(bot, w, false); }
                    return true;
                }
                if (src != null && src.getWorld() == w && flat(src.getLocation(), g) <= 3.0 && now - orderStart > 1500L) {
                    finishOrder(bot); return false;                      // the teammate is at the generator: carry on
                }
                if (orderSpot == null) {                                  // a spot 2 blocks from the generator, on our side
                    Location me = bot.getLocation();
                    double dx = me.getX() - g.getX(), dz = me.getZ() - g.getZ(), len = Math.hypot(dx, dz);
                    if (len < 0.1) { dx = 1; dz = 0; len = 1; }
                    orderSpot = new Location(w, g.getX() + dx / len * 2.0, g.getY(), g.getZ() + dz / len * 2.0);
                }
                holdAt(bot, orderSpot);
                return true;
            }
            case TAKE: {
                if (src == null) { finishOrder(bot); return false; }
                Location tl = src.getLocation();
                boolean there = flat(bot.getLocation(), tl) <= 3.5 && Math.abs(bot.getLocation().getY() - tl.getY()) <= 3.0;
                if (there) {
                    if (takeAt == 0L) takeAt = now;
                    if (now - takeAt > 8000L) { takeAt = 0L; finishOrder(bot); return false; }   // stayed 8 s to pick things up
                }
                return meetTick(bot, w, tl, now);
            }
            case VOID: {
                Location bed = BlueNavigator.beds.get(key);
                boolean close = home || (bed != null && flat(bot.getLocation(), bed) <= 30.0);
                if (close) { order = BotChat.Cmd.DEF; orderStarted = false; return false; }   // at/near base: defend instead of dying
                boolean carrying = diamond + emerald > 0;
                if (!orderStarted) {
                    orderStarted = true; stopMining(bot);
                    orderBankUntil = now + 25000L;
                    voidChest = carrying ? nearestOtherChest(w, bot.getLocation()) : null;
                    if (voidChest == null) { startVoid(bot, now); return true; }             // nothing to protect: jump right away
                }
                Location cl = voidChest.getLocation().add(0.5, 1.0, 0.5);
                if (now > orderBankUntil) { startVoid(bot, now); return true; }               // took too long: just jump
                if (flat(bot.getLocation(), cl) <= 3.0 && Math.abs(bot.getLocation().getY() - cl.getY()) <= 3.0) {
                    stashItems();                                                              // fake store in another team's chest
                    w.playSound(cl, Sound.CHEST_OPEN, 1f, 1f);
                    swing(bot);
                    startVoid(bot, now);
                    return true;
                }
                return meetTick(bot, w, cl, now);
            }
            default: finishOrder(bot); return false;
        }
    }

    // ---- talking ----
    private List<Entity> mates() {
        List<Entity> out = new java.util.ArrayList<Entity>();
        for (Player p : Bukkit.getOnlinePlayers())
            if (Game.teamOf(p) == team && !p.isDead() && p.getGameMode() == org.bukkit.GameMode.SURVIVAL) out.add(p);
        for (TeamBot o : BotManager.all()) if (o != this && o.team == team && o.bot() != null) out.add(o.bot());
        return out;
    }

    private boolean mateWithGapple(Zombie bot) {
        for (Entity m : mates()) {
            if (m.getWorld() != bot.getWorld() || m.getLocation().distanceSquared(bot.getLocation()) > 144.0) continue;
            if (m instanceof Player ? ((Player) m).getInventory().contains(Material.GOLDEN_APPLE)
                    : (BotManager.of(m) != null && BotManager.of(m).gapples > 0)) return true;
        }
        return false;
    }

    private boolean mateRespawning() {
        for (TeamBot o : BotManager.all()) if (o != this && o.team == team && o.respawnPending) return true;
        for (Player p : Bukkit.getOnlinePlayers()) if (Game.teamOf(p) == team && p.isDead()) return true;
        return false;
    }

    private void say(BotChat.Cmd c, String enemyTeam, long now) {
        said.put(c, now); chatCd = now + 4000L;
        BotChat.say(this, BotChat.text(this, c, enemyTeam));
    }

    /** talkative: says things at random moments; informative: only "inc"; silent / ignorant: never talk. */
    private void chatTalk(Zombie bot, World w, long now) {
        if (chatPers == BotChat.Pers.SILENT || chatPers == BotChat.Pers.IGNORANT || now < chatCd) return;
        if (BlueNavigator.isBedAlive(w, key)) {
            LivingEntity in = intruder(w, 34.0);
            if (in != null) {
                if (now >= incCd) { incCd = now + 25000L; say(BotChat.Cmd.INC, entityTeamKey(in), now); }
                else if (chatPers == BotChat.Pers.TALKATIVE && goal == Goal.HEAL && bot.getHealth() < 10.0 && !mates().isEmpty()   // running away while the bed is attacked
                        && RNG.nextInt(100) < 10 && now - (said.containsKey(BotChat.Cmd.VOID) ? said.get(BotChat.Cmd.VOID) : 0L) > 45000L) {
                    say(BotChat.Cmd.VOID, null, now);                    // "void" = come back and help, asap
                }
                return;
            }
        }
        if (chatPers != BotChat.Pers.TALKATIVE || mates().isEmpty()) return;
        double hp = bot.getHealth();
        BotChat.Cmd c = null; int chance = 2;                             // % per think (~0.4 s)
        if (goal == Goal.HEAL && hp < 10.0) { c = BotChat.Cmd.HELP; chance = 8; }
        else if (hp < 9.0 && gapples == 0 && mateWithGapple(bot)) { c = BotChat.Cmd.GAPPLE; chance = 8; }
        else if ((stage == Stage.GENERATOR || stage == Stage.POST_BREAK_GEN) && mateRespawning()) { c = BotChat.Cmd.SPLIT; chance = 6; }
        else if (goal == Goal.RUSH_BED || goal == Goal.ATTACK) {
            int r = RNG.nextInt(3);
            c = r == 0 ? BotChat.Cmd.FOLLOW : r == 1 ? BotChat.Cmd.DEF : BotChat.Cmd.COME;
        }
        else if (goal == Goal.DEFEND) c = BotChat.Cmd.DEF_ACK;
        if (c == null || RNG.nextInt(100) >= chance) return;
        Long last = said.get(c);
        if (last != null && now - last < 45000L) return;
        say(c, null, now);
    }

    /** Nearest chest of any OTHER team (never the one on our own island). */
    private Block nearestOtherChest(World w, Location from) {
        Block best = null; double bd = Double.MAX_VALUE;
        for (BotTeam t : BotTeam.values()) {
            if (t == team) continue;
            Block c = ChestManager.chestOf(w, t.key);
            if (c == null || c.getType() != Material.CHEST) continue;
            double d = flat(from, c.getLocation());
            if (d < bd) { bd = d; best = c; }
        }
        return best;
    }

    /** "Fake store": remember what we carry; it is handed back on respawn (nothing really goes into the chest). */
    private void stashItems() {
        sIron = iron; sGold = gold; sEm = emerald; sDia = diamond; sPearls = pearls; sGapples = gapples; sBlocks = blocks; sSword = sword;
        stashed = true;
        con("fake-stored loot: " + sDia + " diamonds, " + sEm + " emeralds");
    }

    private void startVoid(Zombie bot, long now) {
        order = null; orderBot = null; orderPlayer = null; voidChest = null;
        voidSpot = findVoidSpot(bot);
        voidY0 = bot.getLocation().getY();
        voiding = true; voidStart = now; postVoidDefend = true;
        con("void: jumping off on purpose");
        nextThink = 0L;
    }

    /** Nearest spot with nothing solid for 30 blocks below. */
    private Location findVoidSpot(Zombie bot) {
        Location me = bot.getLocation(); World w = me.getWorld();
        int by = me.getBlockY();
        for (int r = 2; r <= 40; r++)
            for (int a = 0; a < 16; a++) {
                double ang = a * Math.PI / 8.0;
                int x = me.getBlockX() + (int) Math.round(Math.cos(ang) * r), zz = me.getBlockZ() + (int) Math.round(Math.sin(ang) * r);
                boolean open = true;
                for (int yy = by - 1; yy >= by - 30 && open; yy--) if (w.getBlockAt(x, yy, zz).getType().isSolid()) open = false;
                if (open) return new Location(w, x + 0.5, by, zz + 0.5);
            }
        return null;
    }

    /** Walk to the edge and jump off. Runs instead of the normal brain while voiding. */
    private boolean voidTick(Zombie bot, long now) {
        Location me = bot.getLocation();
        if (me.getY() < voidY0 - 12.0 || now - voidStart > 15000L || voidSpot == null) {   // fell into the void (or gave up): die
            voiding = false;
            bot.setHealth(0.0);
            return true;
        }
        holdAt(bot, voidSpot);
        double dx = voidSpot.getX() - me.getX(), dz = voidSpot.getZ() - me.getZ(), d = Math.max(0.1, Math.hypot(dx, dz));
        if (d <= 3.0 && bot.isOnGround()) bot.setVelocity(new org.bukkit.util.Vector(dx / d * 0.6, 0.35, dz / d * 0.6));   // leap off
        return true;
    }

    /** Small habit: a bot carrying diamonds/emeralds sometimes heads home to bank them in the team chest. */
    private void bankHabit(Zombie bot, World w, long now) {
        if (now - lastBankAt < 60000L || diamond + emerald < 3 || order != null) return;
        if (goal == Goal.HEAL || goal == Goal.DEFEND || isBridgeActive || stage == Stage.DEFEND || enemyWithin(bot, 12.0)) return;
        if (TeamUpgrades.onIsland(bot, key) || !BlueNavigator.isBedAlive(w, key)) return;
        if (RNG.nextInt(1000) >= 6) return;                         // roughly once a minute while carrying loot
        lastBankAt = now;
        con("banking " + diamond + " diamonds / " + emerald + " emeralds");
        enter(Goal.SHOP, bot, w, now);                              // the home shop visit deposits what is left into the chest
    }

    /** Called by main when the bot starts retreating: run home, stock gapples, eat. */
    public void forceHeal(Zombie bot) {
        long now = System.currentTimeMillis();
        if (isBridgeActive || stage == Stage.DEFEND) return;
        if (goal == Goal.HEAL && now < goalMinUntil) return;
        con("retreating to heal (hp " + (int) bot.getHealth() + ")");
        goal = Goal.HEAL;
        goalMinUntil = now + 25000L;
        if (!startRefuge(bot, bot.getWorld())) redirectHome(bot, bot.getWorld(), true);   // nowhere safe: home as before
    }

    public boolean healing() { return goal == Goal.HEAL && System.currentTimeMillis() < goalMinUntil + 20000L; }

    /** Where the retreat should run to (the current stand on the way home), or null. */
    public Location healTarget() {
        if (goal != Goal.HEAL || stand == null || !stand.isValid()) return null;
        if (stage == Stage.ROUTE || stage == Stage.ITEM_SHOP || stage == Stage.GENERATOR
                || stage == Stage.POST_BREAK_GEN || stage == Stage.POST_BREAK_SHOP) return stand.getLocation();
        return null;
    }

    private void respawn() {
        if (!respawnPending) return;
        respawnPending = false;
        World w = world();
        if (w == null || bot() != null) return;
        resetState();
        plugin.spawnBot(this, team.spawn(w), null);
        if (stashed) {                                // the fake-stored loot comes back
            stashed = false;
            iron += sIron; gold += sGold; emerald += sEm; diamond += sDia; blocks += sBlocks;
            pearls = Math.min(4, pearls + sPearls); gapples = Math.min(16, gapples + sGapples);
            if (java.util.Arrays.asList(SWORDS).indexOf(sSword) > swordTier()) sword = sSword;
        }
        moveStand(BlueNavigator.gens.get(key), genName());
    }

    public boolean isAlive() { return bot() != null || respawnPending; }

    // ------------------------------------------------------------------ routing
    private BlueRoute findBestRoute(World w) {
        BlueNavigator.Node startNode = resumeFromHunt
                ? BlueNavigator.nearestWalkable(bots_loc())
                : BlueNavigator.nodes.get(island + "_shop");
        if (startNode == null) return null;
        List<String> alive = BlueNavigator.getAliveEnemyBeds(w, key);
        if (alive.isEmpty()) return null;

        BlueNavigator.PathResult res = pathsFrom(startNode);
        String bestTeam = null;
        BlueNavigator.Node bestTarget = null;
        double bestCost = Double.MAX_VALUE;
        for (String t : alive) {
            BlueNavigator.Node target = BlueNavigator.nodes.get(t + "_shop");
            if (target == null || target == startNode || !res.isReachable(target)) continue;
            double aggro = pers == Personality.AGGRESSIVE ? 0.4 : 1.0;
            TeamUpgrades.State eu = TeamUpgrades.get(t);
            double risk = (teamPower(t) * 0.8 + (eu.blind ? 4 : 0) + (eu.fatigue ? 3 : 0)) * (pers == Personality.AGGRESSIVE ? 1.2 : 0.8);
            double c = res.costTo(target) + bedDefense(w, t) * 1.4 * aggro + risk
                    - (pers == Personality.AGGRESSIVE && humanTeam(t) ? 18.0 : 0.0);
            if (t.equals(openingTarget) && !openingDone) c -= 120.0;           // opening rush: the closest team first
            if (t.equals(revengeTeamKey())) c -= 45.0;                          // revenge: their bed first
            if (!BlueNavigator.isBedAlive(w, key)) {                            // no bed: empty islands are free beds
                int occ = foesNear(w, BlueNavigator.beds.get(t), SAFE_R);
                c += occ == 0 ? -35.0 : occ * 30.0;
            }
            if (c < bestCost) { bestCost = c; bestTeam = t; bestTarget = target; }
        }
        if (bestTarget == null) return null;
        List<BlueNavigator.Node> path = res.pathTo(bestTarget);
        if (path.size() < 2) return null;
        BlueRoute via = viaLoot(w, res, bestTarget, bestTeam, path);
        return via != null ? via : new BlueRoute(bestTeam, path);
    }

    private Location bots_loc() {
        Zombie b = bot();
        return b == null ? null : b.getLocation();
    }

    private boolean beginRoute(World w) {
        BlueRoute r = findBestRoute(w);
        if (r == null) return false;
        route = r;
        if (resumeFromHunt) route.currentIndex = 0;     // we start AT the nearest node, not one step past it
        resumeFromHunt = false;
        announcedNoBeds = false;
        lootedZones.clear();
        log("route -> " + r.targetBedTeam);
        moveStand(r.getCurrentNode().loc, routeName());
        stage = Stage.ROUTE;
        return true;
    }

    private boolean planNext(World w, Zombie bot) {
        if (beginRoute(w)) return true;
        return BlueNavigator.getAliveEnemyBeds(w, key).isEmpty() && beginHunt(bot, w);
    }

    /** Called by BridgeBot when a bridge has been finished. */
    public void resumeRoute() {
        noBlockAborts = 0;
        isBridgeActive = false;
        lastBrFrom = pendFrom; lastBrTo = pendTo;
        lastBrDoneAt = System.currentTimeMillis();
        tripCommitUntil = lastBrDoneAt + 15000L;                 // finish the trip, don't flip goals mid-way
        if (stage == Stage.HUNT_TRAVEL) { resumeHuntRoute(); return; }
        if (route == null) { stage = Stage.ITEM_SHOP; return; }

        route.advance();
        if (route.isFinished()) { arriveAtIsland(route.targetBedTeam); return; }

        if (stand != null && stand.isValid()) stand.remove();
        stand = spawnStand(route.getCurrentNode().loc, routeName());
    }

    private void arriveAtIsland(String isl) {
        if (isl.equals("@meet")) { route = null; isBridgeActive = false; stage = Stage.CHAT; return; }
        if (isl.startsWith("@refuge:")) { arriveRefuge(isl.substring(8)); return; }
        if (isl.startsWith("@")) { Zombie zb = bot(); if (zb != null) arriveGather(zb); return; }
        if (isl.equals(key)) {                       // arrived home (brain sent us): never "visit" our own bed
            route = null; island = key; isBridgeActive = false;
            if (goal == Goal.DEFEND || goal == Goal.SHOP) {
                moveStand(BlueNavigator.shops.get(key), ChatColor.AQUA + team.display + " Item Shop Stand");
                stage = Stage.ITEM_SHOP;
            } else sendToGenerator(key);
            return;
        }
        opened = true;      // reached an enemy island: the opening rush is over
        lastDetour = isl;
        route = null;
        island = isl;
        isBridgeActive = false;
        log("arrived at " + isl);
        World w = world();
        if (VISIT_BED_FIRST && BlueNavigator.isBedAlive(w, isl)) {
            moveStand(BlueNavigator.beds.get(isl).clone().add(0.5, 0, 0.5), ChatColor.RED + isl + " Bed Stand");
            stage = Stage.POST_BREAK_BED;
        } else {
            sendToGenerator(isl);
        }
    }

    private void sendToGenerator(String isl) {
        moveStand(BlueNavigator.gens.get(isl), ChatColor.AQUA + isl + " Generator Stand");
        stage = Stage.POST_BREAK_GEN;
    }

    private void announceNone() {
        if (announcedNoBeds) return;
        announcedNoBeds = true;
        log("no reachable enemy beds left from " + island);
    }

    private boolean atShopStand() {
        Location s = stand.getLocation();
        for (Location sl : BlueNavigator.shops.values()) {
            if (sl.getWorld() != s.getWorld()) continue;
            double dx = sl.getX() - s.getX(), dz = sl.getZ() - s.getZ();
            if (dx * dx + dz * dz <= 2.25) return true;
        }
        return false;
    }

    private void handleProximity(Zombie bot, World w) {
        if (stand == null || !stand.isValid() || isBridgeActive) return;
        // ONE rule: every time we reach a shop armor stand, upgrade. Only the very first
        // shop visit after spawning gets nothing.
        if (!shopStandUsed && atShopStand()) {
            shopStandUsed = true;
            homeShopVisited = true;
            buyAtShop();
        }

        if (goal == Goal.HEAL && bot.getHealth() < 16.0 && !enemyWithin(bot, 7.0)
                && (stage == Stage.GENERATOR || stage == Stage.ITEM_SHOP || stage == Stage.POST_BREAK_GEN || stage == Stage.POST_BREAK_SHOP)) return;

        switch (stage) {
            case HUNT_TRAVEL: handleHuntTravel(bot); return;
            case HUNT_FOLLOW: return;

            case GATHER: {
                long nowG = System.currentTimeMillis();
                boolean enough = gatherMat == Material.DIAMOND ? diamond >= Math.max(1, cheapestUpgrade()) : emerald >= 4;
                if (nowG >= gatherUntil || enough || enemyWithin(bot, 8.0)
                        || (nowG - gatherSince > 4000L && ResourceGens.itemsAt(w, gatherGen, gatherMat) == 0)) afterGather(bot, w);
                return;
            }

            case GENERATOR:
                if (!kitted) {
                    if (genWaitUntil == 0L) genWaitUntil = System.currentTimeMillis() + 9000L;
                    if (iron < 14 && System.currentTimeMillis() < genWaitUntil && !enemyWithin(bot, 8.0)) return;
                    genWaitUntil = 0L;
                } else if (lingerAtGen(bot)) return;
                moveStand(BlueNavigator.shops.get(key), ChatColor.AQUA + team.display + " Item Shop Stand");
                stage = Stage.ITEM_SHOP;
                return;

            case ITEM_SHOP:
                if (!kitted) {
                    kitted = true;
                    goal = Goal.RUSH_BED;
                    goalMinUntil = System.currentTimeMillis() + 10000L;
                    nextSearchTime = 0L;
                }
                if (!defenseChecked && island.equals(key) && BlueNavigator.isBedAlive(w, key)) {
                    defenseChecked = true;
                    if (brainDefend() && planDefense(w)) { beginDefense(w); return; }
                }
                if (System.currentTimeMillis() < nextSearchTime) return;
                if (brainStay(bot, w)) return;
                if (!planNext(w, bot)) {
                    nextSearchTime = System.currentTimeMillis() + 3000L;
                    announceNone();
                }
                return;

            case ROUTE: {
                if (route == null || route.isFinished()) { route = null; stage = Stage.ITEM_SHOP; return; }
                BlueNavigator.Node cur = route.getCurrentNode();
                BlueNavigator.Node next = route.peekNext();
                // reached the diamond island: go straight to its generator
                if (route.targetBedTeam.equals("@gather") && cur.zone.startsWith("diamond")
                        && gatherNode != null && cur.zone.equals(gatherNode.zone)) {
                    if (gatherPath != null && route.currentIndex < gatherPath.size()
                            && gatherPath.get(0).zone.equals(key)) {
                        gatherHome = new java.util.ArrayList<BlueNavigator.Node>(gatherPath.subList(0, route.currentIndex + 1));
                        java.util.Collections.reverse(gatherHome);
                    }
                    arriveGather(bot);
                    return;
                }
                if (next == null) { arriveAtIsland(route.targetBedTeam); return; }
                // 50%: detour to this island's generator -> shop (any team's), then re-plan from there
                if (!cur.virt && BotTeam.of(cur.zone) != null && !cur.zone.equals(key) && !cur.zone.equals(lastDetour)
                        && !key.equals(route.targetBedTeam) && !route.targetBedTeam.startsWith("@")) {
                    lastDetour = cur.zone;
                    if (RNG.nextInt(100) < 50 && !enemyWithin(bot, 6.0)) {
                        route = null;
                        island = cur.zone;
                        stopMining(bot);
                        sendToGenerator(island);
                        return;
                    }
                }
                if (pausedRoute == null && !route.targetBedTeam.startsWith("@") && !lootedZones.contains(cur.zone)
                        && !cur.virt && cur.zone.startsWith("diamond") && wantsLoot(w)) {
                    lootedZones.add(cur.zone);
                    if (startPassGather(bot, w, cur)) return;
                }
                BlueNavigator.Edge edge = BlueNavigator.getEdge(cur, next);
                if (!defenseChecked && cur.zone.equals(key) && BlueNavigator.isBedAlive(w, key)) {
                    defenseChecked = true;
                    if (brainDefend() && planDefense(w)) { route = null; beginDefense(w); return; }
                }
                if (edge != null && edge.isBridge) {
                    if (enemyWithin(bot, 3.0)) return;
                    long nowR = System.currentTimeMillis();
                    if (cur.zone.equals(key) && BlueNavigator.isBedAlive(w, key) && !route.targetBedTeam.equals(key)
                            && foesNear(w, BlueNavigator.beds.get(key), 30.0) > 0) {
                        con("enemy at our base - not leaving, defending");
                        goal = Goal.DEFEND; goalMinUntil = nowR + 8000L;
                        LivingEntity in = intruder(w, 34.0);
                        route = null; stopMining(bot);
                        if (in != null) interceptHunt(bot, in); else enter(Goal.DEFEND, bot, w, nowR);
                        return;
                    }
                    // going to the diamond / middle islands: never leave the bed open to a nearby enemy
                    if (route.targetBedTeam.equals("@gather") && bedUnsafe(w)) {
                        con("enemy near our bed - not leaving it");
                        gatherBanUntil = nowR + 30000L;
                        enter(Goal.DEFEND, bot, w, nowR);
                        return;
                    }
                    BlueNavigator.Node[] lk = BlueNavigator.lockedLane(cur, next);
                    if (lk != null && (lk[0] != cur || lk[1] != next)) {
                        route.path.set(route.currentIndex, lk[0]);
                        route.path.set(route.currentIndex + 1, lk[1]);
                        moveStand(lk[0].loc, routeName());
                        return;
                    }
                    if (isPingPong(cur, next, bot)) return;       // wait instead of bridging straight back
                    TeamBot mate = mateBridging(next.loc);
                    if (mate != null) {
                        isBridgeActive = true;
                        route.advance();
                        moveStand(next.loc, routeName());
                        followMate(bot, mate, cur, next);
                        return;
                    }
                    if (!ensureBlocks(cur, next)) return;
                    defenseChecked = false;
                    isBridgeActive = true;
                    route.advance();
                    moveStand(next.loc, routeName());
                    launchBridge(bot, cur, next);
                    return;
                }
                route.advance();
                moveStand(route.getCurrentNode().loc, routeName());
                return;
            }

            case POST_BREAK_BED:
                sendToGenerator(island);
                return;

            case POST_BREAK_GEN:
                if (lingerAtGen(bot)) return;
                moveStand(BlueNavigator.shops.get(island), ChatColor.AQUA + island + " Shop Stand");
                stage = Stage.POST_BREAK_SHOP;
                return;

            case POST_BREAK_SHOP:
                nextSearchTime = 0L;
                if (brainStay(bot, w)) return;
                if (!planNext(w, bot)) {
                    stage = Stage.ITEM_SHOP;
                    nextSearchTime = System.currentTimeMillis() + 3000L;
                    announceNone();
                }
                return;
        }
    }

    public LivingEntity getHuntTarget() { return (stage == Stage.HUNT_TRAVEL || stage == Stage.HUNT_FOLLOW) ? huntTarget : null; }

    // ------------------------------------------------------------------ enemies / combat
    /** Valid enemy: any survival player, or a bot from a DIFFERENT team. */
    private boolean isEnemy(LivingEntity e) {
        if (e == null || e.equals(live) || !e.isValid() || e.isDead()) return false;
        if (e.getLocation().getY() < Arena.floorY() - 14) return false;
        String summoner = UtilityItems.summonTeam(e);
        if (summoner != null) return !summoner.equals(key);
        if (e instanceof Player) {
            BotTeam pt = Game.teamOf((Player) e);
            return (pt == null || !pt.key.equals(key)) && Game.targetable((Player) e);
        }
        if (!(e instanceof Zombie)) return false;
        String k = BotManager.teamKey(e);
        return k != null && !k.equals(key);
    }

    public void onDamaged(EntityDamageByEntityEvent e) {
        Entity victim = e.getEntity();
        if (victim.hasMetadata("is_bridging")) {
            victim.removeMetadata("is_bridging", plugin);
            isBridgeActive = false;
        }
        Entity d = e.getDamager();
        if (d instanceof Projectile) {
            Object s = ((Projectile) d).getShooter();
            if (!(s instanceof Entity)) return;
            d = (Entity) s;
        }
        if (d instanceof LivingEntity && isEnemy((LivingEntity) d)) {
            lastAttacker = (LivingEntity) d;
            lastAttackedAt = System.currentTimeMillis();
            maybeRevenge((LivingEntity) d);
        }
    }

    private static boolean near(Location a, Location b, double r) {
        return a.getWorld() == b.getWorld() && Math.abs(a.getY() - b.getY()) <= MAX_DY && a.distanceSquared(b) <= r * r;
    }

    /** Priority: 1) whoever hit us  2) current target  3) enemy closer than stand AND bed  4) hunt target. */
    public LivingEntity pickCombatTarget(Zombie bot, LivingEntity current) {
        Location me = bot.getLocation();
        long now = System.currentTimeMillis();
        boolean weak = bot.getHealth() <= 8.0;
        Location ownBed = BlueNavigator.beds.get(key);

        double standD = Double.MAX_VALUE;
        if (stand != null && stand.isValid() && stand.getWorld() == me.getWorld()) standD = me.distance(stand.getLocation());
        Location bed = getNearbyEnemyBed(me, 16.0);
        double bedD = bed == null ? Double.MAX_VALUE : me.distance(bed);

        LivingEntity atk = lastAttacker;
        boolean atkOk = atk != null && now - lastAttackedAt <= ATTACKER_MEMORY_MS
                && isEnemy(atk) && near(me, atk.getLocation(), DISENGAGE_RANGE);

        java.util.List<LivingEntity> cand = new java.util.ArrayList<LivingEntity>();
        for (Entity en : bot.getNearbyEntities(ENGAGE_RANGE, MAX_DY, ENGAGE_RANGE)) {
            if (!(en instanceof LivingEntity) || !isEnemy((LivingEntity) en)) continue;
            double d = me.distance(en.getLocation());
            boolean guarding = ownBed != null && en.getWorld() == me.getWorld() && en.getLocation().distanceSquared(ownBed) <= 400.0;   // within 20 of OUR bed
            if ((guarding || (d < standD && d < bedD)) && (!weak || d <= 6.0)) cand.add((LivingEntity) en);
        }
        if (atkOk && !cand.contains(atk)) cand.add(atk);
        if (isEnemy(current) && near(me, current.getLocation(), DISENGAGE_RANGE) && !cand.contains(current)) cand.add(current);

        LivingEntity best = null;
        double bestScore = -1e9;
        for (LivingEntity le : cand) {
            double s = scoreTarget(bot, le, me.distance(le.getLocation()), current, atkOk ? atk : null);
            if (s > bestScore) { bestScore = s; best = le; }
        }
        return best != null ? best : getFollowTarget();
    }

    private double scoreTarget(Zombie bot, LivingEntity le, double d, LivingEntity current, LivingEntity attacker) {
        double s = 60.0 - d * 5.0 + (20.0 - le.getHealth()) * 1.2;      // close + wounded = attractive
        if (bot.getHealth() <= 8.0) s -= d * 4.0;                        // hurt: strongly prefer whoever is closest
        if (le instanceof Player) s += 4.0;
        ItemStack ch = le instanceof Player ? ((Player) le).getInventory().getChestplate()
                : le.getEquipment() != null ? le.getEquipment().getChestplate() : null;
        if (ch != null) {
            if (ch.getType() == Material.DIAMOND_CHESTPLATE) s -= 10.0;
            else if (ch.getType() == Material.IRON_CHESTPLATE) s -= 5.0;
        }
        if (nearVoidEdge(le)) s += 12.0;                                  // standing on an edge: easy kill
        if (le == attacker) s += 35.0;                                    // revenge
        if (le == current) s += 22.0;                                     // commitment, no flip-flopping
        return s;
    }

    private static boolean nearVoidEdge(LivingEntity e) {
        Location l = e.getLocation();
        World w = l.getWorld();
        int x = l.getBlockX(), z = l.getBlockZ(), y = (int) Math.floor(l.getY() + 0.05);
        int[][] n = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] o : n) {
            boolean floor = false;
            for (int i = 1; i <= 3 && !floor; i++) if (w.getBlockAt(x + o[0], y - i, z + o[1]).getType().isSolid()) floor = true;
            if (!floor) return true;
        }
        return false;
    }

    public Location getNearbyEnemyBed(Location from, double radius) {
        Location best = null;
        double bestD = radius * radius;
        for (Map.Entry<String, Location> e : BlueNavigator.beds.entrySet()) {
            if (e.getKey().equals(key)) continue;
            Location bed = e.getValue();
            if (bed.getWorld() != from.getWorld() || Math.abs(bed.getY() - from.getY()) > 3.0) continue;
            if (!BlueNavigator.isBedAlive(from.getWorld(), e.getKey())) continue;
            double dx = bed.getX() - from.getX(), dz = bed.getZ() - from.getZ();
            double d = dx * dx + dz * dz;
            if (d < bestD) { bestD = d; best = bed; }
        }
        return best == null ? null : best.clone().add(0.5, 0, 0.5);
    }

    // ------------------------------------------------------------------ final-kill priority
    /** A final kill = enemy player/bot whose team's bed is already destroyed. */
    private boolean isFinalKill(LivingEntity e) {
        String k = null;
        if (e instanceof Player) {
            BotTeam bt = Game.teamOf((Player) e);
            if (bt != null) k = bt.key;
        } else {
            k = BotManager.teamKey(e);
        }
        if (k == null || k.equals(key)) return false;
        return !BlueNavigator.isBedAlive(e.getWorld(), k);
    }

    /** Path cost (+ last stretch on foot) to the cheapest alive enemy bed. MAX_VALUE if none reachable. */
    private double nearestBedCost(BlueNavigator.PathResult res, World w) {
        double best = Double.MAX_VALUE;
        for (String t : BlueNavigator.getAliveEnemyBeds(w, key)) {
            BlueNavigator.Node shop = BlueNavigator.nodes.get(t + "_shop");
            Location bl = BlueNavigator.beds.get(t);
            if (shop == null || bl == null || !res.isReachable(shop)) continue;
            double c = res.costTo(shop) + shop.loc.distance(bl);
            if (c < best) best = c;
        }
        return best;
    }

    /** Every second: if a final-kill enemy is cheaper to reach than the nearest bed, go hunt them instead. */
    private void maybeSwitchToFinalKill(Zombie bot, World w) {
        long now = System.currentTimeMillis();
        if (now < nextFinalKillCheck) return;
        nextFinalKillCheck = now + 1000L;

        if (BlueNavigator.getAliveEnemyBeds(w, key).isEmpty()) return; // normal hunt logic covers this
        BlueNavigator.Node start = BlueNavigator.nearestWalkable(bot.getLocation());
        if (start == null) return;
        double bedCost = nearestBedCost(pathsFrom(start), w);
        if (bedCost == Double.MAX_VALUE) return;
        beginHunt(bot, w, true, bedCost);
    }

    /** Final-kill target is gone: chase another final kill if one is closer than a bed, else go back to beds. */
    private void endFinalKillHunt(Zombie bot, World w) {
        BlueNavigator.Node start = BlueNavigator.nearestWalkable(bot.getLocation());
        if (start != null && !BlueNavigator.getAliveEnemyBeds(w, key).isEmpty()) {
            double bedCost = nearestBedCost(pathsFrom(start), w);
            if (bedCost != Double.MAX_VALUE && beginHunt(bot, w, true, bedCost)) return;
        }
        if (!BlueNavigator.getAliveEnemyBeds(w, key).isEmpty()) {
            route = null;
            // Standing on a team island whose shop we haven't used since the hunt? Shop first.
            if (start != null && BlueNavigator.shops.containsKey(start.zone) && !start.zone.equals(key)
                    && !BlueNavigator.isBedAlive(w, start.zone)) {
                island = start.zone;
                moveStand(BlueNavigator.shops.get(island), ChatColor.AQUA + island + " Shop Stand");
                stage = Stage.POST_BREAK_SHOP;   // shopVisit() + replan happen there
                return;
            }
            // Standing on an enemy island whose bed is alive? Break it right away.
            if (start != null && !start.zone.equals(key) && BlueNavigator.beds.containsKey(start.zone)
                    && BlueNavigator.isBedAlive(w, start.zone)) {
                island = start.zone;
                moveStand(BlueNavigator.beds.get(island).clone().add(0.5, 0, 0.5), ChatColor.RED + island + " Bed Stand");
                stage = Stage.POST_BREAK_BED;
                return;
            }
            resumeFromHunt = true;   // route planning starts from the nearest node, not the home shop
            stage = Stage.ITEM_SHOP;
            nextSearchTime = 0L;
            moveStand(bot.getLocation(), ChatColor.AQUA + team.display + " Idle Stand");
            return;
        }
        if (!beginHunt(bot, w)) goIdle(bot);   // no beds left: ordinary hunting
    }

    // ------------------------------------------------------------------ hunting
    public LivingEntity getFollowTarget() {
        return (stage == Stage.HUNT_FOLLOW && isEnemy(huntTarget)) ? huntTarget : null;
    }

    private void clearHunt() { huntTarget = null; huntZone = null; zoneMismatch = 0; huntingFinalKill = false; }

    private boolean beginHunt(Zombie bot, World w) { return beginHunt(bot, w, false, Double.MAX_VALUE); }

    /** fkOnly = only consider final-kill enemies, and only if cheaper to reach than costLimit (the nearest bed). */
    private boolean beginHunt(Zombie bot, World w, boolean fkOnly, double costLimit) {
        BlueNavigator.Node start = BlueNavigator.nearestWalkable(bot.getLocation());
        if (start == null) return false;
        BlueNavigator.PathResult res = pathsFrom(start);

        LivingEntity best = null;
        BlueNavigator.Node bestEnd = null;
        double bestCost = Double.MAX_VALUE;
        for (LivingEntity le : w.getLivingEntities()) {
            if (!isEnemy(le)) continue;
            if (fkOnly && !isFinalKill(le)) continue;
            BlueNavigator.Node end = BlueNavigator.nearestNode(le.getLocation());
            if (end == null || !res.isReachable(end)) continue;
            double c = fkOnly
                    ? res.costTo(end) + end.loc.distance(le.getLocation())
                    : res.costTo(end) + bot.getLocation().distance(le.getLocation()) * 0.01;
            if (le == revengeTarget && System.currentTimeMillis() < revengeUntil) c -= 60.0;   // revenge target first
            if (openingTarget != null && !openingDone && openingTarget.equals(entityTeamKey(le))) c -= 50.0;   // finish off the rush target
            if (!fkOnly) c -= (20.0 - le.getHealth()) * 0.4;      // prefer wounded targets
            if (fkOnly && c >= costLimit) continue;
            if (c < bestCost) { bestCost = c; best = le; bestEnd = end; }
        }
        if (best == null) return false;
        launchHunt(bot, best, start, res.pathTo(bestEnd));
        huntingFinalKill = fkOnly;
        return true;
    }

    private boolean replanHunt(Zombie bot) {
        if (!isEnemy(huntTarget)) return false;
        BlueNavigator.Node start = BlueNavigator.nearestWalkable(bot.getLocation());
        BlueNavigator.Node end = BlueNavigator.nearestNode(huntTarget.getLocation());
        if (start == null || end == null) return false;
        BlueNavigator.PathResult res = pathsFrom(start);
        if (!res.isReachable(end)) return false;
        launchHunt(bot, huntTarget, start, res.pathTo(end));
        return true;
    }

    private void launchHunt(Zombie bot, LivingEntity target, BlueNavigator.Node start, List<BlueNavigator.Node> path) {
        huntTarget = target;
        zoneMismatch = 0;
        BlueNavigator.Node end = path.isEmpty() ? start : path.get(path.size() - 1);
        huntZone = end.zone;
        route = null;
        announcedNoBeds = false;
        log("hunting on " + huntZone);

        if (start.zone.equals(huntZone) || path.size() < 2) { startFollow(); return; }
        route = new BlueRoute("hunt", path);
        route.currentIndex = 0;
        stage = Stage.HUNT_TRAVEL;
        moveStand(route.getCurrentNode().loc, huntName);
    }

    private void handleHuntTravel(Zombie bot) {
        if (route == null || route.isFinished()) { startFollow(); return; }
        BlueNavigator.Node cur = route.getCurrentNode();
        BlueNavigator.Node next = route.peekNext();
        if (next == null) { startFollow(); return; }

        BlueNavigator.Edge edge = BlueNavigator.getEdge(cur, next);
        if (edge != null && edge.isBridge) {
            if (enemyWithin(bot, 3.0)) return;
            TeamBot mate = mateBridging(next.loc);
            if (mate != null) {
                isBridgeActive = true;
                route.advance();
                moveStand(next.loc, huntName);
                followMate(bot, mate, cur, next);
                return;
            }
            if (!ensureBlocks(cur, next)) return;
            isBridgeActive = true;
            route.advance();
            moveStand(next.loc, huntName);
            launchBridge(bot, cur, next);
            return;
        }
        route.advance();
        moveStand(route.getCurrentNode().loc, huntName);
    }

    private void resumeHuntRoute() {
        isBridgeActive = false;
        if (route == null) return;
        route.advance();
        if (route.isFinished()) { startFollow(); return; }
        if (stand != null && stand.isValid()) stand.remove();
        stand = spawnStand(route.getCurrentNode().loc, huntName);
    }

    private void startFollow() {
        route = null;
        stage = Stage.HUNT_FOLLOW;
        if (huntTarget != null) moveStand(huntTarget.getLocation().clone().add(0, HUNT_STAND_HEIGHT, 0), huntName);
    }

    private void goIdle(Zombie bot) {
        clearHunt();
        route = null;
        stage = Stage.ITEM_SHOP;
        nextSearchTime = System.currentTimeMillis() + 3000L;
        announcedNoBeds = true;
        moveStand(bot.getLocation(), ChatColor.AQUA + team.display + " Idle Stand");
    }

    private void tickHunt(Zombie bot, World w) {
        if (!isEnemy(huntTarget) || huntTarget.getWorld() != w) {
            boolean wasFK = huntingFinalKill;
            clearHunt();
            if (wasFK) { endFinalKillHunt(bot, w); return; }
            if (!beginHunt(bot, w)) goIdle(bot);
            return;
        }
        BlueNavigator.Node near = BlueNavigator.nearestNode(huntTarget.getLocation());
        if (near != null && !near.zone.equals(huntZone)) {
            if (++zoneMismatch >= ZONE_CONFIRM_CHECKS) {
                zoneMismatch = 0;
                boolean wasFK = huntingFinalKill;
                if (!replanHunt(bot)) {
                    clearHunt();
                    if (wasFK) { endFinalKillHunt(bot, w); return; }
                    if (!beginHunt(bot, w)) goIdle(bot);
                }
                return;
            }
        } else {
            zoneMismatch = 0;
        }

        if (stage == Stage.HUNT_FOLLOW) {
            Location above = huntTarget.getLocation().clone().add(0, HUNT_STAND_HEIGHT, 0);
            if (stand == null || !stand.isValid()) stand = spawnStand(above, huntName);
            else if (stand.getLocation().distanceSquared(above) > 0.25) stand.teleport(above);
        }
    }

    private int mineStage = -1;
    private boolean crouching = false;

    private void sendAll(net.minecraft.server.v1_8_R3.Packet pk) {
        for (Player p : Bukkit.getOnlinePlayers())
            ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer) p).getHandle().playerConnection.sendPacket(pk);
    }

    /** Entity flags on the player disguise: 0x02 = crouching, 0 = normal. */
    private void sendFlags(Zombie z, int flags) {
        net.minecraft.server.v1_8_R3.DataWatcher dw = new net.minecraft.server.v1_8_R3.DataWatcher(null);
        dw.a(0, (byte) flags);
        sendAll(new net.minecraft.server.v1_8_R3.PacketPlayOutEntityMetadata(z.getEntityId(), dw, true));
    }

    /** Crack animation on a block: stage 0-9, or -1 to clear it. */
    private void sendCrack(Zombie z, Block b, int stage) {
        sendAll(new net.minecraft.server.v1_8_R3.PacketPlayOutBlockBreakAnimation(z.getEntityId(),
                new net.minecraft.server.v1_8_R3.BlockPosition(b.getX(), b.getY(), b.getZ()), stage));
    }

    public LivingEntity closestEnemy(Zombie bot, double r) {
        LivingEntity best = null;
        double bd = r * r;
        for (Entity en : bot.getNearbyEntities(r, r, r)) {
            if (!(en instanceof LivingEntity) || !isEnemy((LivingEntity) en)) continue;
            double d = en.getLocation().distanceSquared(bot.getLocation());
            if (d < bd) { bd = d; best = (LivingEntity) en; }
        }
        return best;
    }

    private boolean pearlRolled = false, clutchRolled = false;
    private long lowSince = 0L;

    /** Called every tick from main (existing hook). Clutch block, rescue pearl, or give up if stuck below the islands. */
    public void tryPearlClutch(Zombie z) {
        Location l = z.getLocation();
        int floor = Arena.floorY();
        if (l.getY() >= floor - 6) { pearlRolled = clutchRolled = false; lowSince = 0L; return; }
        if (voiding) return;                                     // no rescue pearl either
        if (z.isDead() || z.hasMetadata("is_bridging") || Game.state != Game.State.PLAYING) return;
        long now = System.currentTimeMillis();
        if (z.getVelocity().getY() > -0.1) {                      // not falling: stuck down here?
            if (lowSince == 0L) lowSince = now;
            else if (now - lowSince > 6000L) {
                lowSince = now;
                if (pearls > 0) throwRescuePearl(z); else z.setHealth(0.0);
            }
            return;
        }
        lowSince = 0L;
        if (!pearlRolled && pearls > 0 && l.getY() < floor - 14) {        // a pearl in the bag is ALWAYS used when falling
            int before = pearls;
            throwRescuePearl(z);
            if (pearls < before) { pearlRolled = true; return; }
        }
        if (!clutchRolled && blocks > 0 && l.getY() > floor - 26) {        // no pearl: try to clutch
            clutchRolled = true;
            if (RNG.nextInt(100) < Difficulty.current.clutchPct && startClutch(z)) return;
        }
    }

    @SuppressWarnings("deprecation")
    private void putWool(Block b) {
        if (b.getType().isSolid()) return;
        b.setTypeIdAndData(Material.WOOL.getId(), team.wool, false); BlockTrack.add(b);
        b.getWorld().playSound(b.getLocation(), Sound.DIG_WOOL, 1f, 1f);
        blocks--;
    }

    /** Wool under the feet to stop the fall, then a short platform toward the nearest structure. */
    private static boolean solidAt(World w, int x, int y, int z) { return w.getBlockAt(x, y, z).getType().isSolid(); }

    /** Real clutch: a chain of at most 3 wool blocks that starts touching solid ground and ends right under our feet. */
    private boolean startClutch(final Zombie z) {
        World w = z.getWorld();
        Location l = z.getLocation();
        if (!main.mayClutch(l)) return false;
        int bx = l.getBlockX(), bz = l.getBlockZ();
        int ty = (int) Math.floor(l.getY() - 0.2) - 1;                         // the cell just under our feet
        for (int d = 0; d <= 3; d++) if (solidAt(w, bx, ty - d, bz)) return false;   // we'd land anyway
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] d : dirs) {
            for (int i = 1; i <= 3; i++) {
                Block cb = w.getBlockAt(bx + d[0] * i, ty, bz + d[1] * i);
                if (!cb.getType().isSolid() || BlockTrack.has(cb)) continue;     // the chain must start on island ground, not on a player-built bridge
                if (blocks < i) return false;
                for (int k = i - 1; k >= 0; k--)                               // from the solid block outwards: each touches the last
                    putWool(w.getBlockAt(bx + d[0] * k, ty, bz + d[1] * k));
                return true;
            }
        }
        return false;                                                          // nothing solid within 3 blocks: no clutch (pearl instead)
    }

    public void throwRescuePearl(Zombie z) {
        Location me = z.getEyeLocation();
        java.util.List<Location> spots = new java.util.ArrayList<Location>();
        for (BlueNavigator.Node n : BlueNavigator.nodes.values()) {
            if (n.loc == null || n.loc.getWorld() != me.getWorld()) continue;
            boolean bridge = false;
            for (BlueNavigator.Edge ed : n.edges) if (ed.isBridge) { bridge = true; break; }
            if (!bridge) continue;
            double dd = Math.hypot(n.loc.getX() - me.getX(), n.loc.getZ() - me.getZ());
            if (dd >= 6.0 && dd <= 45.0) spots.add(n.loc);
        }
        if (spots.isEmpty()) return;
        Location t = spots.get(RNG.nextInt(spots.size()));
        double dx = t.getX() - me.getX(), dz = t.getZ() - me.getZ();
        double d = Math.sqrt(dx * dx + dz * dz);
        double dy = t.getY() + 1.0 - me.getY() + 0.0046 * d * d;
        org.bukkit.util.Vector v = new org.bukkit.util.Vector(dx, dy, dz).normalize().multiply(1.8);
        z.launchProjectile(EnderPearl.class, v);
        z.getWorld().playSound(me, Sound.SHOOT_ARROW, 1f, 1f);
        pearls--;
    }
}