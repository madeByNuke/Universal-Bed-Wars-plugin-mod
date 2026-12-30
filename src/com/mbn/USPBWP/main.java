package com.mbn.USPBWP;

import org.bukkit.event.entity.EntityDeathEvent;
import com.mojang.authlib.GameProfile;
import net.minecraft.server.v1_8_R3.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.event.weather.ThunderChangeEvent;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.v1_8_R3.CraftWorld;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftEntity;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftZombie;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;
import org.bukkit.GameMode;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.Sound;
import org.bukkit.scoreboard.Team;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public class main extends JavaPlugin implements CommandExecutor, Listener {

    private final java.util.Set<UUID> voidStruck = new java.util.HashSet<UUID>();

    private ShopManager shopManager;
    private static final java.util.Map<Long, Long> botChunks = new java.util.concurrent.ConcurrentHashMap<>();
    private static long ck(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }

    private final java.util.Map<UUID, Long> noPlaceUntil = new java.util.HashMap<UUID, Long>();

    private boolean noPlace(Entity bot) {
        Long u = noPlaceUntil.get(bot.getUniqueId());
        return u != null && System.currentTimeMillis() < u;
    }

    /** Never unload chunks the bot is standing in / next to. */
    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        Long t = botChunks.get(ck(e.getChunk().getX(), e.getChunk().getZ()));
        if (t != null && System.currentTimeMillis() - t < 3000L) e.setCancelled(true);
    }

    public String versionText() { return "U-version " + getDescription().getVersion(); }

    /** Loads + pins the 3x3 chunks around the bot. */
    private static void keepBotChunks(Zombie bot) {
        Location l = bot.getLocation();
        int cx = l.getBlockX() >> 4, cz = l.getBlockZ() >> 4;
        long now = System.currentTimeMillis();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                bot.getWorld().getChunkAt(cx + x, cz + z); // loads it if needed
                botChunks.put(ck(cx + x, cz + z), now);
            }
        }
    }

    private static void sendEquipment(EntityPlayer ep, EntityZombie nms) {
        for (int slot = 0; slot < 5; slot++) { // 0 = hand, 1-4 = boots..helmet
            ep.playerConnection.sendPacket(new PacketPlayOutEntityEquipment(nms.getId(), slot, nms.getEquipment(slot)));
        }
    }

    /** When a player (re)starts tracking the bot, vanilla sends a plain zombie -> re-apply the player disguise. */
    private static final java.util.Map<UUID, Integer> respawnGen = new java.util.HashMap<UUID, Integer>();

    private void refreshDisguises(Zombie bot, EntityZombie nms, java.util.Map<UUID, Integer> trackedBy) {
        EntityTrackerEntry entry = ((org.bukkit.craftbukkit.v1_8_R3.CraftWorld) bot.getWorld())
                .getHandle().getTracker().trackedEntities.get(nms.getId());
        if (entry == null) return;
        for (Player p : bot.getWorld().getPlayers()) {
            EntityPlayer ep = ((CraftPlayer) p).getHandle();
            UUID id = p.getUniqueId();
            if (entry.trackedPlayers.contains(ep)) {
                Integer g = respawnGen.get(id);
                int gen = g == null ? 0 : g;
                Integer seen = trackedBy.get(id);
                if (seen == null || seen != gen) {      // new in range, or player respawned
                    trackedBy.put(id, gen);
                    sendPlayerDisguisePackets(p, bot);
                    sendEquipment(ep, nms);
                    ep.playerConnection.sendPacket(new PacketPlayOutEntityHeadRotation(nms,
                            (byte) ((int) (nms.yaw * 256.0F / 360.0F))));
                }
            } else {
                trackedBy.remove(id);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawnResync(org.bukkit.event.player.PlayerRespawnEvent e) {
        final UUID id = e.getPlayer().getUniqueId();
        for (long d : new long[]{1L, 4L, 12L, 30L}) {
            Bukkit.getScheduler().runTaskLater(this, new Runnable() {
                @Override public void run() {
                    Integer g = respawnGen.get(id);
                    respawnGen.put(id, g == null ? 1 : g + 1);
                }
            }, d);
        }
    }

    public static class SilentPlayerZombie extends EntityZombie {
        public SilentPlayerZombie(net.minecraft.server.v1_8_R3.World world) {
            super(world);
        }
        @Override
        protected void dropEquipment(boolean flag, int i) { } // never drop armor/weapons

        @Override
        protected String z() { return null; }                 // no zombie groaning

        @Override
        protected String bo() { return "game.player.hurt"; }  // damage sound

        @Override
        protected String bp() { return "game.player.die"; }   // death sound

        @Override
        protected void a(BlockPosition blockposition, Block block) { // footsteps, like a player
            if (block.getMaterial().isLiquid()) return;
            Block.StepSound ss = block.stepSound;
            if (this.world.getType(blockposition.up()).getBlock() == Blocks.SNOW_LAYER) {
                ss = Blocks.SNOW_LAYER.stepSound;
            }
            this.makeSound(ss.getStepSound(), ss.getVolume1() * 0.15F, ss.getVolume2());
        }
    }

    // --- BLOCKS THAT THE /repair COMMAND WILL DELETE ---
    private static final Set<Material> REPAIR_BLACKLIST = new HashSet<>(Arrays.asList(
            Material.WOOL,             // All wool colors
            Material.STAINED_GLASS,    // Stained glass
            Material.GLASS,            // Normal glass
            Material.ENDER_STONE,      // End Stone
            Material.OBSIDIAN,
            Material.LADDER,
            Material.BED_BLOCK,        // We will re-place these manually!
            Material.WATER,
            Material.WOOD,
            Material.STATIONARY_WATER

    ));

    @Override
    public void onLoad() {
        PlayerBoards.loadMapName();
    }

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new UpgradeShop(this), this);
        // Initialize the Shop
        this.shopManager = new ShopManager(this);

// Register the ShopManager as an event listener (for InventoryClickEvent and PlayerInteractEntityEvent)
        getServer().getPluginManager().registerEvents(this.shopManager, this);
        getServer().getPluginManager().registerEvents(new ChestManager(), this);

        if (getCommand("scan") != null) getCommand("scan").setExecutor(new ScanCommand(this));
        if (getCommand("detect") != null) getCommand("detect").setExecutor(new DetectCommand());
        if (getCommand("reset") != null) getCommand("reset").setExecutor(this);
        if (getCommand("spawnbot") != null) {
            getCommand("spawnbot").setExecutor(this);
        }
        if (getCommand("setupgame") != null) {
            getCommand("setupgame").setExecutor(this);
        }
        if (getCommand("repair") != null) {
            getCommand("repair").setExecutor(this);
        }
        if (getCommand("spawnshop") != null) {
            getCommand("spawnshop").setExecutor(new SpawnShopCommand(this)); // You may need to update SpawnShopCommand to accept 'main' in its constructor
        }
        if (getCommand("botai") != null) getCommand("botai").setExecutor(this);

        Difficulty d0 = Difficulty.of(getConfig().getString("difficulty", "NORMAL"));
        if (d0 != null) Difficulty.current = d0;
        if (getCommand("botdiff") != null) getCommand("botdiff").setExecutor(this);
        if (getCommand("botperf") != null) getCommand("botperf").setExecutor(this);

        // Initialize Blue Game Manager
        BotManager.init(this);
        BotManager.initDisplay();
        Game.init(this);
        Announcer.start(this);
        getServer().getPluginManager().registerEvents(new Announcer(), this);
        getServer().getPluginManager().registerEvents(new BotChat(this), this);
        for (World w : Bukkit.getWorlds()) {
            w.setStorm(false);
            w.setThundering(false);
            w.setWeatherDuration(Integer.MAX_VALUE);
        }
        new BukkitRunnable() {
            @Override public void run() {
                for (World w : Bukkit.getWorlds()) {
                    for (LivingEntity le : w.getLivingEntities()) {
                        if (le instanceof ArmorStand) continue;
                        if (le instanceof Player && ((Player) le).getGameMode() != GameMode.SURVIVAL
                                && ((Player) le).getGameMode() != GameMode.ADVENTURE) continue;
                        double ly = le.getLocation().getY();
                        if (ly > 0) voidStruck.remove(le.getUniqueId());
                        else if (ly <= -48 && !le.isDead() && Game.isFinal(le) && voidStruck.add(le.getUniqueId())) {
                            Location s = le.getLocation();
                            s.setY(110);
                            le.getWorld().strikeLightningEffect(s);
                        }
                        if (le instanceof Zombie) {
                            TeamBot pb = BotManager.of(le);
                            if (pb != null) pb.tryPearlClutch((Zombie) le);
                        }
                        if (le.getLocation().getY() < -64 && !le.isDead()) { wipeGear(le); le.setHealth(0.0); }
                    }
                }
            }
        }.runTaskTimer(this, 1L, 1L);
        // wait 2 seconds so the world is ready
        new BukkitRunnable() {
            @Override public void run() {
                World w = Bukkit.getWorlds().get(0);
                if (Arena.prepare(w)) {          // loads the save, or scans a new/changed map
                    AutoBridge.clearCache();
                    BlueNavigator.initGraph(w);
                    getLogger().info("[Arena] ready: " + Arena.teams.keySet());
                } else getLogger().warning("[Arena] not ready. Fix the map, then run /scan arena");
                logCommands();
            }
        }.runTaskLater(this, 40L);
        getLogger().info("UniversalBedWars Blue Base enabled!");
    }

    private void logCommands() {
        String[] list = {
                "===== UniversalBedWars commands (type in game) =====",
                "/spawnbot <team|all> - spawn one team's bot, or the first bot of every team (op)",
                "/setupgame - remove bots and old stands, rebuild the bot paths (op)",
                "/repair - clear placed blocks and restore beds (op)",
                "/reset - end the current match (op)",
                "/spawnshop - spawn an item shop villager where you stand",
                "/botai - show every bot's current goal (op)",
                "/botai <team> <aggressive|greedy|defensive> - set a bot's personality (op)",
                "/botdiff - show bot difficulty (op)",
                "/botdiff <easy|normal|hard|expert> - set and save difficulty (op)",
                "/botperf - show how much server time the bots use",
                "/botperf reset - restart that measurement",
                "/scan or /scan info - list detected islands and bridge counts (op)",
                "/scan arena - scan the map and save all arena locations (op, lobby)",
                "/scan rescan - rebuild island and bridge data (op, lobby)",
                "/scan show - colour each island (op)",
                "/scan weight - show which island edges are closest to others (op)",
                "/scan bridge test (or bridge all) - show the bridges bots can use (op)",
                "/scan reset - remove the scan colours (op)",
                "/detect flat areas (or just /detect flat) - colour each island by flat area size: red = biggest, blue = not flat (op)",
                "/detect reset - remove the colours (op)"
        };
        for (String s : list) getLogger().info(s);
    }

    private static final java.util.Map<UUID, Entity> lastHitBy = new java.util.HashMap<>();
    private static final java.util.Map<UUID, Long> lastHitAt = new java.util.HashMap<>();
    static final java.util.Map<String, Entity> lastHitter = new java.util.HashMap<>();

    private static String vid(Entity v) {
        TeamBot tb = BotManager.of(v);
        return tb != null ? tb.botName() : v.getUniqueId().toString();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void trackHits(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof LivingEntity)) return;
        Entity d = e.getDamager();
        if (d instanceof Projectile && ((Projectile) d).getShooter() instanceof Entity) d = (Entity) ((Projectile) d).getShooter();
        if (d == e.getEntity() || !(d instanceof LivingEntity)) return;
        lastHitBy.put(e.getEntity().getUniqueId(), d);
        lastHitAt.put(e.getEntity().getUniqueId(), System.currentTimeMillis());

        if (d instanceof Player || BotManager.of(d) != null)
            lastHitter.put(vid(e.getEntity()), d);
    }

    /** Whoever hit the victim in the last 10s (and clears the record). */
    private static Entity takePusher(Entity victim) {
        Entity d = lastHitBy.remove(victim.getUniqueId());
        Long t = lastHitAt.remove(victim.getUniqueId());
        return (d != null && t != null && System.currentTimeMillis() - t <= 10000L && d.isValid()) ? d : null;
    }

    /** Removes the vanilla zombie melee goals (PathfinderGoalZombieAttack extends PathfinderGoalMeleeAttack). */
    private static void stripMeleeGoals(EntityZombie nms) {
        try {
            for (String fieldName : new String[]{"b", "c"}) { // goal list + executing list
                Field f = PathfinderGoalSelector.class.getDeclaredField(fieldName);
                f.setAccessible(true);
                java.util.Collection<?> items = (java.util.Collection<?>) f.get(nms.goalSelector);
                java.util.Iterator<?> it = items.iterator();
                while (it.hasNext()) {
                    Object item = it.next();
                    Field goalField = item.getClass().getDeclaredField("a");
                    goalField.setAccessible(true);
                    if (goalField.get(item) instanceof PathfinderGoalMeleeAttack) it.remove();
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static final double REACH = 2.5;
    private static final float DAMAGE = 4.0F;   // wooden sword in 1.8
    private static final int ATTACK_INTERVAL = 3; // ticks -> ~6.6 CPS

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** Returns true if the bot looked at the target, had line of sight and hit it. */
    private boolean tryAttack(Zombie bot, EntityZombie nms, LivingEntity target, double reach) {
        if (target == null || !target.isValid() || target.isDead()) return false;
        if (target.getWorld() != bot.getWorld()) return false;

        net.minecraft.server.v1_8_R3.Entity t = ((CraftEntity) target).getHandle();

        // Eye position (disguised as a player -> 1.62)
        double ex = nms.locX, ey = nms.locY + 1.62, ez = nms.locZ;

        // Closest point on the target's hitbox to our eyes
        AxisAlignedBB bb = t.getBoundingBox();
        double ax = clamp(ex, bb.a, bb.d);
        double ay = clamp(ey, bb.b, bb.e);
        double az = clamp(ez, bb.c, bb.f);

        double dx = ax - ex, dy = ay - ey, dz = az - ez;
        double distSq = dx * dx + dy * dy + dz * dz;

        // 3 block range (eye -> hitbox)
        if (distSq > reach * reach) return false;

        // Inside the hitbox: aim at its center instead
        if (distSq < 1.0E-6) {
            ax = (bb.a + bb.d) / 2; ay = (bb.b + bb.e) / 2; az = (bb.c + bb.f) / 2;
            dx = ax - ex; dy = ay - ey; dz = az - ez;
        } else {
            // Raycast: any block between eye and hitbox -> no hit
            MovingObjectPosition hit = nms.world.rayTrace(
                    new Vec3D(ex, ey, ez), new Vec3D(ax, ay, az), false, true, false);
            if (hit != null) return false;
        }

        // Yaw / pitch (MC convention: yaw 0 = +Z, pitch negative = looking up)
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        Difficulty df = Difficulty.current;
        float eyaw = (float) df.aimError();
        yaw += eyaw;
        pitch += (float) (df.aimError() * 0.6);
        boolean onTarget = Math.abs(eyaw) <= Math.toDegrees(Math.atan2(0.45, Math.max(0.6, Math.sqrt(distSq))));

        // Snap server-side rotation
        applyYaw(nms, yaw, pitch);

        // Snap client-side rotation (head + body/pitch)
        byte yawB = (byte) (int) (yaw * 256.0F / 360.0F);
        byte pitchB = (byte) (int) (pitch * 256.0F / 360.0F);
        PacketPlayOutEntityHeadRotation headPkt = new PacketPlayOutEntityHeadRotation(nms, yawB);
        PacketPlayOutEntity.PacketPlayOutEntityLook lookPkt =
                new PacketPlayOutEntity.PacketPlayOutEntityLook(nms.getId(), yawB, pitchB, nms.onGround);
        for (Player p : bot.getWorld().getPlayers()) {
            PlayerConnection pc = ((CraftPlayer) p).getHandle().playerConnection;
            pc.sendPacket(headPkt);
            pc.sendPacket(lookPkt);
        }

        // Swing + damage (fires EntityDamageByEntityEvent, applies knockback away from the bot)
        swingArm(bot, nms);
        float dmg = DAMAGE;
        ItemStack held = bot.getEquipment().getItemInHand();
        if (held != null) {
            switch (held.getType()) {
                case STICK:         dmg = 1.0F; break;
                case STONE_SWORD:   dmg = 5.0F; break;
                case IRON_SWORD:    dmg = 6.0F; break;
                case DIAMOND_SWORD: dmg = 7.0F; break;
                default: break;
            }
            if (held != null) {
                int sh = held.getEnchantmentLevel(org.bukkit.enchantments.Enchantment.DAMAGE_ALL);
                if (sh > 0) dmg += 1.25F * sh;
            }
        }
        if (onTarget) t.damageEntity(DamageSource.mobAttack(nms), dmg);   // a bad aim swings and misses
        if (onTarget && held != null && held.getType() == Material.STICK) {
            org.bukkit.entity.Entity te = t.getBukkitEntity();
            org.bukkit.util.Vector kv = te.getLocation().toVector().subtract(bot.getLocation().toVector());
            kv.setY(0);
            if (kv.lengthSquared() > 0.0001) {
                kv.normalize().multiply(1.2).setY(0.35);
                te.setVelocity(kv);
            }
        }
        return true;
    }

    @Override
    public void onDisable() {
        getLogger().info("UniversalBedWars disabled!");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("This command can only be executed by a player.");
            return true;
        }

        Player player = (Player) sender;
        World world = player.getWorld();
        if (!player.isOp() && java.util.Arrays.asList("spawnbot", "setupgame", "repair", "reset", "botai", "botdiff")
                .contains(command.getName().toLowerCase())) {
            player.sendMessage(ChatColor.RED + "Operators only.");
            return true;
        }

        if (command.getName().equalsIgnoreCase("spawnbot")) {
            if (BlueNavigator.nodes.isEmpty()) {
                player.sendMessage(ChatColor.RED + "Run /setupgame first.");
                return true;
            }
            if (args.length > 0 && args[0].equalsIgnoreCase("all")) {
                for (TeamBot t : BotManager.all()) if (t.slot == 1) t.spawnFresh(world);
                player.sendMessage(ChatColor.GREEN + "Spawned all bots.");
                return true;
            }
            TeamBot tb = args.length > 0 ? BotManager.get(args[0]) : null;
            if (tb == null) {
                player.sendMessage(ChatColor.RED + "Usage: /spawnbot <blue|red|green|yellow|aqua|white|pink|gray|all>");
                return true;
            }
            tb.spawnFresh(world);
            player.sendMessage(tb.team.chat + "Spawned " + tb.team.display + " Bot!");
            return true;
        }

        if (command.getName().equalsIgnoreCase("setupgame")) {
            BotManager.setup(world);
            player.sendMessage(ChatColor.GREEN + "Game set up. Use /spawnbot <team|all>.");
            return true;
        }

        if (command.getName().equalsIgnoreCase("repair")) {
            player.sendMessage(ChatColor.YELLOW + "Starting arena repair process. This may take a moment...");
            startArenaRepair(world, player);
            return true;
        }
        if (command.getName().equalsIgnoreCase("reset")) {
            if (!player.isOp()) {
                player.sendMessage(ChatColor.RED + "Only the world operator can reset the match.");
                return true;
            }
            if (!Game.forceReset()) player.sendMessage(ChatColor.RED + "There is no match to reset.");
            return true;
        }
        if (command.getName().equalsIgnoreCase("botai")) {
            if (args.length >= 2) {                                   // /botai <team> <aggressive|greedy|defensive>
                TeamBot t = BotManager.get(args[0]);
                try {
                    t.pers = TeamBot.Personality.valueOf(args[1].toUpperCase());
                    player.sendMessage(ChatColor.GREEN + t.team.display + " is now " + t.pers);
                } catch (Exception ex) {
                    player.sendMessage(ChatColor.RED + "Usage: /botai [team personality]  (aggressive|greedy|defensive)");
                }
                return true;
            }
            for (TeamBot t : BotManager.all()) player.sendMessage(t.debugLine());
            return true;
        }
        if (command.getName().equalsIgnoreCase("botdiff")) {
            if (args.length == 0) {
                player.sendMessage(ChatColor.YELLOW + "Bot difficulty: " + Difficulty.current + "  (/botdiff easy|normal|hard|expert)");
                return true;
            }
            Difficulty d = Difficulty.of(args[0]);
            if (d == null) { player.sendMessage(ChatColor.RED + "Usage: /botdiff easy|normal|hard|expert"); return true; }
            Difficulty.current = d;
            getConfig().set("difficulty", d.name());
            saveConfig();
            player.sendMessage(ChatColor.GREEN + "Bot difficulty set to " + d + " (saved).");
            return true;
        }
        if (command.getName().equalsIgnoreCase("botperf")) {
            if (args.length > 0 && args[0].equalsIgnoreCase("reset")) { BotManager.perfReset(); player.sendMessage(ChatColor.GREEN + "Bot perf counters reset."); }
            else player.sendMessage(BotManager.perfReport());
            return true;
        }
        return false;
    }


    // ------------------------------------------------------------------
    // ARENA REPAIR LOGIC
    // ------------------------------------------------------------------
    public void startArenaRepair(World world) {
        startArenaRepair(world, null);
    }

    private void startArenaRepair(final World world, final Player player) {
        if (!Arena.prepare(world)) { Game.repairFailed(); return; }

        new BukkitRunnable() {
            int cx = -13, cz = -13, done = 0, removed = 0;

            @SuppressWarnings("deprecation")
            @Override public void run() {
                for (int n = 0; n < 2; n++) {
                    if (cx > 12) {
                        Arena.restoreBeds(world);
                        AutoBridge.clearCache();
                        BlueNavigator.initGraph(world);
                        if (player != null) player.sendMessage(ChatColor.GREEN + "Repair complete! Removed " + removed + " blocks.");
                        Game.progress(100);
                        Game.onRepaired();
                        cancel();
                        return;
                    }
                    for (int x = cx << 4; x < (cx << 4) + 16; x++)
                        for (int z = cz << 4; z < (cz << 4) + 16; z++) {
                            if (Math.abs(x) > 200 || Math.abs(z) > 200) continue;
                            for (int y = 0; y <= 200; y++) {
                                org.bukkit.block.Block b = world.getBlockAt(x, y, z);
                                Material m = b.getType();
                                if (REPAIR_BLACKLIST.contains(m) && !Arena.isOriginal(x, y, z)) {
                                    b.setTypeIdAndData(0, (byte) 0, false);
                                    removed++;
                                }
                            }
                        }
                    done++;
                    if (++cz > 12) { cz = -13; cx++; }
                }
                Game.progress(Math.min(99, done * 100 / 676));
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    // ------------------------------------------------------------------
    // BOT SPAWNING LOGIC
    // ------------------------------------------------------------------
    public Zombie spawnBot(TeamBot tb, Location location, LandingMomentum momentum) {
        World world = location.getWorld();
        location.getChunk().load();
        net.minecraft.server.v1_8_R3.World nmsWorld = ((CraftWorld) world).getHandle();

        SilentPlayerZombie silentZombie = new SilentPlayerZombie(nmsWorld);
        silentZombie.setLocation(location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch());
        applyYaw(silentZombie, location.getYaw(), location.getPitch());
        if (!nmsWorld.addEntity(silentZombie, CreatureSpawnEvent.SpawnReason.CUSTOM)) {
            getLogger().warning("spawnBot: addEntity returned false at " + location);
        }

        Zombie zombieBot = (Zombie) silentZombie.getBukkitEntity();
        zombieBot.setMetadata(BotManager.META, new FixedMetadataValue(this, tb.id));
        zombieBot.setMetadata("bedwars_bot", new FixedMetadataValue(this, true));
        zombieBot.setRemoveWhenFarAway(false);
        zombieBot.setCustomName(tb.team.chat + tb.team.display + " Team Bot");
        zombieBot.setCustomNameVisible(true);
        zombieBot.setBaby(false);
        zombieBot.setVillager(false);
        tb.setBot(zombieBot);

        try {
            silentZombie.getAttributeInstance(GenericAttributes.MOVEMENT_SPEED).setValue(0.3D);
            silentZombie.getAttributeInstance(GenericAttributes.FOLLOW_RANGE).setValue(2000.0);
        } catch (Exception ignored) {}

        tb.equip(zombieBot);

        if (momentum != null) {
            zombieBot.setMetadata("landing_momentum", new FixedMetadataValue(this, momentum));
        }

        startBotBehavior(zombieBot, tb, momentum);
        return zombieBot;
    }

    private static void wipeGear(Entity e) {
        if (e instanceof Zombie && BotManager.of(e) != null) {
            EntityEquipment eq = ((Zombie) e).getEquipment();
            eq.setItemInHand(null); eq.setHelmet(null); eq.setChestplate(null);
            eq.setLeggings(null);   eq.setBoots(null);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLethal(org.bukkit.event.entity.EntityDamageEvent e) {
        if (e.getEntity() instanceof LivingEntity
                && ((LivingEntity) e.getEntity()).getHealth() - e.getFinalDamage() <= 0) wipeGear(e.getEntity());
    }

    public static void sendPlayerDisguisePackets(Player player, Zombie bot) {
        try {
            TeamBot tb = BotManager.of(bot);
            String name = tb == null ? "Bot" : tb.botName();
            GameProfile profile = new GameProfile(tb == null ? UUID.randomUUID() : tb.slot == 1 ? PlayerBoards.tabId(tb.team) : UUID.nameUUIDFromBytes(name.getBytes()), name);

            PacketPlayOutPlayerInfo addTab = new PacketPlayOutPlayerInfo(
                    PacketPlayOutPlayerInfo.EnumPlayerInfoAction.ADD_PLAYER
            );

            PacketPlayOutPlayerInfo.PlayerInfoData infoData = addTab.new PlayerInfoData(
                    profile, 0, WorldSettings.EnumGamemode.SURVIVAL, null
            );

            Field bField = PacketPlayOutPlayerInfo.class.getDeclaredField("b");
            bField.setAccessible(true);
            List<PacketPlayOutPlayerInfo.PlayerInfoData> list =
                    (List<PacketPlayOutPlayerInfo.PlayerInfoData>) bField.get(addTab);
            list.add(infoData);

            PacketPlayOutEntityDestroy destroyPacket = new PacketPlayOutEntityDestroy(bot.getEntityId());

            PacketPlayOutNamedEntitySpawn spawnPlayerPacket = new PacketPlayOutNamedEntitySpawn();
            setFieldValue(spawnPlayerPacket, "a", bot.getEntityId());
            setFieldValue(spawnPlayerPacket, "b", profile.getId());
            setFieldValue(spawnPlayerPacket, "c", MathHelper.floor(bot.getLocation().getX() * 32.0D));
            setFieldValue(spawnPlayerPacket, "d", MathHelper.floor(bot.getLocation().getY() * 32.0D));
            setFieldValue(spawnPlayerPacket, "e", MathHelper.floor(bot.getLocation().getZ() * 32.0D));
            setFieldValue(spawnPlayerPacket, "f", (byte) ((int) (bot.getLocation().getYaw() * 256.0F / 360.0F)));
            setFieldValue(spawnPlayerPacket, "g", (byte) ((int) (bot.getLocation().getPitch() * 256.0F / 360.0F)));
            setFieldValue(spawnPlayerPacket, "h", 0);

            DataWatcher dw = new DataWatcher(null);
            dw.a(10, (byte) 127);
            setFieldValue(spawnPlayerPacket, "i", dw);

            PacketPlayOutPlayerInfo removeTab = new PacketPlayOutPlayerInfo(
                    PacketPlayOutPlayerInfo.EnumPlayerInfoAction.REMOVE_PLAYER
            );
            List<PacketPlayOutPlayerInfo.PlayerInfoData> removeList =
                    (List<PacketPlayOutPlayerInfo.PlayerInfoData>) bField.get(removeTab);
            removeList.add(infoData);

            PlayerConnection conn = ((CraftPlayer) player).getHandle().playerConnection;
            conn.sendPacket(addTab);
            conn.sendPacket(destroyPacket);
            conn.sendPacket(spawnPlayerPacket);

            if (Game.state != Game.State.PLAYING) {
                Bukkit.getScheduler().runTaskLater(
                        JavaPlugin.getProvidingPlugin(main.class),
                        () -> conn.sendPacket(removeTab),
                        2L
                );
            }

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) { }

    private String nameOf(Entity e) {
        String sl = UtilityItems.summonLabel(e);
        if (sl != null) return sl;
        TeamBot tb = BotManager.of(e);
        if (tb != null) return tb.team.chat + tb.label();
        if (e instanceof Player) return playerColor((Player) e) + ((Player) e).getName();
        return null;
    }

    private static String playerColor(Player p) {
        Team t = Bukkit.getScoreboardManager().getMainScoreboard().getPlayerTeam(p);
        if (t != null) {
            String c = ChatColor.getLastColors(t.getPrefix());
            if (!c.isEmpty()) return c;
        }
        return ChatColor.GRAY.toString();
    }

    private final java.util.Set<UUID> feedDone = new java.util.HashSet<UUID>();

    /** A summon's kills count for whoever summoned it. */
    private static Entity credit(Entity e) {
        Entity o = UtilityItems.summonOwner(e);
        return o != null ? o : e;
    }

    public void killFeed(Entity victim, EntityDeathEvent event) {
        try {
            TeamBot tb = BotManager.of(victim);
            if (tb == null && !(victim instanceof Player)) return;
            if (tb != null && !feedDone.add(victim.getUniqueId())) return;   // bot death already announced

            String vn = nameOf(victim);
            BotTeam vTeam = tb != null ? tb.team : (victim instanceof Player ? Game.teamOf((Player) victim) : null);
            boolean fin = vTeam != null && !BlueNavigator.isBedAlive(victim.getWorld(), vTeam.key);   // no bed = no respawn = final kill
            String tail = fin ? ". " + ChatColor.AQUA + "" + ChatColor.BOLD + "FINAL KILL!" : ".";
            boolean finStat = fin;

            org.bukkit.event.entity.EntityDamageEvent lastDc = victim.getLastDamageCause();
            boolean voidDeath = victim.getLocation().getY() < -64
                    || (lastDc != null && lastDc.getCause() == org.bukkit.event.entity.EntityDamageEvent.DamageCause.VOID);

            Entity by = null;
            if (lastDc instanceof EntityDamageByEntityEvent) {
                by = ((EntityDamageByEntityEvent) lastDc).getDamager();
                if (by instanceof Projectile && ((Projectile) by).getShooter() instanceof Entity)
                    by = (Entity) ((Projectile) by).getShooter();
            }
            Entity saved = lastHitter.remove(vid(victim));
            if (by == null || nameOf(by) == null) by = saved;
            if (vn != null && by != null && by != victim && nameOf(by) != null) {
                Entity c = credit(by);
                Bukkit.broadcastMessage(vn + ChatColor.WHITE + (voidDeath ? " was knocked into the void by " : " was killed by ")
                        + nameOf(by) + ChatColor.WHITE + tail);
                Game.addKill(nameOf(c));
                Game.recordKill(c, finStat);
                lootTransfer(victim, c, event);
                if (event instanceof PlayerDeathEvent) ((PlayerDeathEvent) event).setDeathMessage(null);
                return;
            }

            if (vn != null && voidDeath) {
                Entity pusher = takePusher(victim);
                String pn = pusher == null ? null : nameOf(pusher);
                if (pn != null) {
                    Entity pc = credit(pusher);
                    Bukkit.broadcastMessage(vn + ChatColor.WHITE + " was knocked into the void by " + pn + ChatColor.WHITE + tail);
                    Game.addKill(nameOf(pc));
                    Game.recordKill(pc, finStat);
                    lootTransfer(victim, pc, event);
                } else {
                    Bukkit.broadcastMessage(vn + ChatColor.WHITE + " fell into the void" + tail);
                }
                if (event instanceof PlayerDeathEvent) ((PlayerDeathEvent) event).setDeathMessage(null);
            } else {
                if (vn != null && lastDc != null
                        && lastDc.getCause() == org.bukkit.event.entity.EntityDamageEvent.DamageCause.FALL) {
                    Entity pusher = takePusher(victim);
                    String pn = pusher == null ? null : nameOf(pusher);
                    if (pn != null && pusher != victim) {
                        Entity pc = credit(pusher);
                        Bukkit.broadcastMessage(vn + ChatColor.WHITE + " was killed by " + pn + ChatColor.WHITE + tail);
                        Game.addKill(nameOf(pc));
                        Game.recordKill(pc, finStat);
                        lootTransfer(victim, pc, event);
                    } else {
                        Bukkit.broadcastMessage(vn + ChatColor.WHITE + " hit the ground really hard" + tail);
                    }
                    if (event instanceof PlayerDeathEvent) ((PlayerDeathEvent) event).setDeathMessage(null);
                    return;
                }
                Entity killer = null;
                if (lastDc instanceof EntityDamageByEntityEvent) {
                    killer = ((EntityDamageByEntityEvent) lastDc).getDamager();
                    if (killer instanceof Projectile && ((Projectile) killer).getShooter() instanceof Entity)
                        killer = (Entity) ((Projectile) killer).getShooter();
                }
                if (killer == null) {                                   // died to fire / explosion / etc: credit whoever hit them last
                    Object[] la = lastAttacker.get(victim.getUniqueId());
                    if (la != null && System.currentTimeMillis() - (Long) la[1] < 10000L) killer = (Entity) la[0];
                }
                lastAttacker.remove(victim.getUniqueId());
                String kn = killer == null ? null : nameOf(killer);
                if (vn != null && kn != null && killer != victim) {
                    Entity kc = credit(killer);
                    Bukkit.broadcastMessage(vn + ChatColor.WHITE + " was killed by " + kn + ChatColor.WHITE + tail);
                    Game.addKill(nameOf(kc));
                    Game.recordKill(kc, finStat);
                    lootTransfer(victim, kc, event);
                    if (event instanceof PlayerDeathEvent) ((PlayerDeathEvent) event).setDeathMessage(null);
                }
            }
        } catch (Throwable t) {
            getLogger().warning("Kill feed error: " + t);
        }
    }

    private final java.util.Map<java.util.UUID, Object[]> lastAttacker = new java.util.HashMap<java.util.UUID, Object[]>();

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void trackAttacker(EntityDamageByEntityEvent e) {
        Entity d = e.getDamager();
        if (d instanceof Projectile && ((Projectile) d).getShooter() instanceof Entity) d = (Entity) ((Projectile) d).getShooter();
        if (d == e.getEntity()) return;
        if (!(d instanceof Player) && BotManager.of(d) == null) return;
        if (lastAttacker.size() > 300) lastAttacker.clear();
        lastAttacker.put(e.getEntity().getUniqueId(), new Object[]{d, System.currentTimeMillis()});
    }

    private static int lootSlot(ItemStack s) {
        if (s == null) return -1;
        Material m = s.getType();
        return m == Material.IRON_INGOT ? 0 : m == Material.GOLD_INGOT ? 1 : m == Material.EMERALD ? 2 : m == Material.DIAMOND ? 3 : -1;
    }

    /** The killer takes the iron / gold / emeralds / diamonds the victim was carrying (chest savings stay safe). */
    private void lootTransfer(Entity victim, Entity killer, EntityDeathEvent event) {
        if (killer == null || killer == victim) return;
        int[] loot = new int[4];
        TeamBot vb = BotManager.of(victim);
        if (vb != null) loot = vb.takeWallet();
        else if (victim instanceof Player) {
            Player vp = (Player) victim;
            for (int i = 0; i < vp.getInventory().getSize(); i++) {
                ItemStack s = vp.getInventory().getItem(i);
                int k = lootSlot(s);
                if (k < 0) continue;
                loot[k] += s.getAmount();
                vp.getInventory().setItem(i, null);
            }
            if (event != null) {
                java.util.Iterator<ItemStack> it = event.getDrops().iterator();
                while (it.hasNext()) if (lootSlot(it.next()) >= 0) it.remove();
            }
        }
        if (loot[0] + loot[1] + loot[2] + loot[3] <= 0) return;
        TeamBot kb = BotManager.of(killer);
        if (kb != null) { kb.giveLoot(loot); return; }
        if (killer instanceof Player) {
            Player kp = (Player) killer;
            Material[] ms = {Material.IRON_INGOT, Material.GOLD_INGOT, Material.EMERALD, Material.DIAMOND};
            String[] nm = {"Iron", "Gold", "Emerald", "Diamond"};
            ChatColor[] cc = {ChatColor.WHITE, ChatColor.GOLD, ChatColor.GREEN, ChatColor.AQUA};
            for (int i = 0; i < 4; i++) {
                if (loot[i] <= 0) continue;
                java.util.Map<Integer, ItemStack> left = kp.getInventory().addItem(new ItemStack(ms[i], loot[i]));
                for (ItemStack rest : left.values()) kp.getWorld().dropItemNaturally(kp.getLocation(), rest);
                kp.sendMessage(cc[i] + "+" + loot[i] + " " + nm[i]);
            }
            kp.playSound(kp.getLocation(), org.bukkit.Sound.ITEM_PICKUP, 1f, 1f);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBotDeath(EntityDeathEvent event) {
        event.getDrops().clear();
        event.setDroppedExp(0);

        final Entity victim = event.getEntity();
        TeamBot tb = BotManager.of(victim);

        // ---- kill feed (bots and players as victims) ----
        killFeed(victim, event);
        boolean noBed = false;
        if (tb != null) noBed = !BlueNavigator.isBedAlive(victim.getWorld(), tb.key);
        else if (victim instanceof Player) {
            BotTeam vt = Game.teamOf((Player) victim);
            noBed = vt != null && !BlueNavigator.isBedAlive(victim.getWorld(), vt.key);
        }
        Location ls = victim.getLocation();
        if (noBed && ls.getY() >= -48) {   // normal final kills only; void ones were struck on the way down
            ls.setY(Math.max(ls.getY(), 110));
            victim.getWorld().strikeLightningEffect(ls);
        }


        // ---- bot cleanup ----
        if (!(victim instanceof Zombie) || tb == null) return;
        final Zombie z = (Zombie) victim;
        final Location at = z.getLocation();
        tb.onDeath(z);
        Bukkit.getScheduler().runTaskLater(this, new Runnable() {
            @Override public void run() {
                hideBot(z);
                for (org.bukkit.entity.Item it : at.getWorld().getEntitiesByClass(org.bukkit.entity.Item.class)) {
                    if (it.getTicksLived() < 40 && it.getLocation().distanceSquared(at) < 36) it.remove();
                }
            }
        }, 20L);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLightningDamage(org.bukkit.event.entity.EntityDamageEvent e) {
        if (e.getCause() == org.bukkit.event.entity.EntityDamageEvent.DamageCause.LIGHTNING
                && (e.getEntity() instanceof Player || BotManager.of(e.getEntity()) != null)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onVoidDamage(org.bukkit.event.entity.EntityDamageEvent e) {
        if (e.getCause() == org.bukkit.event.entity.EntityDamageEvent.DamageCause.VOID
                && e.getEntity() instanceof LivingEntity && !(e.getEntity() instanceof ArmorStand)) {
            wipeGear(e.getEntity());
            e.setCancelled(false);
            e.setDamage(10000.0);
        }
    }

    private static void setFieldValue(Object obj, String fieldName, Object value) throws Exception {
        Field f = obj.getClass().getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(obj, value);
    }

    private void startBotBehavior(Zombie zombieBot, TeamBot tb, LandingMomentum momentum) {
        final EntityZombie nms = ((CraftZombie) zombieBot).getHandle();
        stripMeleeGoals(nms);
        final boolean willSlide = momentum != null
                && (Math.abs(momentum.vx) > 0.01 || Math.abs(momentum.vz) > 0.01);

        // No slide -> release the proximity-logic lock right away
        if (!willSlide) zombieBot.removeMetadata("landing_momentum", this);

        new BukkitRunnable() {
            int slideTick = 0;
            int placeHold = 0;
            int navTick = 0;
            int attackCooldown = 0;
            LivingEntity reactTgt = null; long reactAt = 0L;
            int fixTick = 0;
            final java.util.Map<UUID, Integer> trackedBy = new java.util.HashMap<UUID, Integer>();
            int assistTimer = 0, assistPlaceCd = 0, stuckCheck = 0, stuckCount = 0;
            double lastX = 0, lastZ = 0;
            LivingEntity combatTarget = null;
            int pickTick = 0;
            LivingEntity bowTgt = null;
            boolean bowWill = false, bowLos = false;
            int bowTick = 0, bowDraw = 0, bowNeed = 20, bowCd = 0;
            long stickRoll = 0L;
            boolean stickRand = false;
            int eatTicks = 0;               // >0 while eating (20 ticks = 1 second)
            int strafeDir = 1, strafeT = 0, retreatTicks = 0, retreatCd = 0, pearlCd = 0;
            boolean retreatHome = false;
            boolean retreatBuild = false;
            final java.util.Set<String> retreatWall = new java.util.HashSet<String>();
            int fbCd = Difficulty.current.fbCd * 2 / 3;
            int stillTicks = 0; double stillX = 0, stillZ = 0;
            java.util.UUID huntRolledId = null;
            boolean huntWill = false;
            int idleTicks = 0, pillarPhase = 0, pillarT = 0, pillarBX = 0, pillarBZ = 0;
            double idleX = 0, idleY = 0, idleZ = 0, pillarY = 0;
            final java.util.Random rng = new java.util.Random();
            double reach = 3.0;
            int trapHold = 0, trapCd = 60;
            ItemStack heldBefore = null;    // item to restore after eating
            boolean sliding = willSlide;
            float yaw = momentum != null ? momentum.yaw : 0f;

            private void endSlide() {
                sliding = false;
                zombieBot.removeMetadata("landing_momentum", main.this);
            }

            @Override
            public void run() {
                long t0 = System.nanoTime();
                try { step(); } finally { BotManager.perfMain(System.nanoTime() - t0); }
            }

            private void step() {
                if (zombieBot == null || !zombieBot.isValid() || zombieBot.isDead()) {
                    this.cancel();
                    return;
                }
                // --- ALWAYS ACTIVE + ALWAYS LOADED + RE-DISGUISE ON RE-TRACK ---
                nms.activatedTick = MinecraftServer.currentTick + 20;
                if (fixTick++ % 5 == 0) keepBotChunks(zombieBot);
                refreshDisguises(zombieBot, nms, trackedBy);

                if (zombieBot.hasMetadata("is_bridging")) return;

                // --- GOLDEN APPLE EATING ---
                if (eatTicks > 0) {
                    // Frozen: no movement, no attacks
                    nms.getNavigation().n();
                    Long lh = lastHitAt.get(zombieBot.getUniqueId());
                    if (lh == null || System.currentTimeMillis() - lh > 400L) { nms.motX = 0; nms.motZ = 0; }   // let a fresh hit push us
                    if (eatTicks % 4 == 0) {
                        zombieBot.getWorld().playSound(zombieBot.getLocation(), Sound.EAT, 1.0f, 1.0f);
                        swingArm(zombieBot, nms);
                    }
                    if (--eatTicks == 0) {
                        // Finished: consume the apple and apply golden apple effects
                        tb.gapples--; tb.gapplesEaten++;
                        final Zombie ate = zombieBot;
                        // 2 extra hearts straight away...
                        ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftLivingEntity) ate).getHandle().setAbsorptionHearts(4.0f);
                        // ...then regeneration II, simulated by hand (1 HP every 0.6s for about 5s)
                        new org.bukkit.scheduler.BukkitRunnable() {
                            int n = 0;
                            @Override public void run() {
                                if (!ate.isValid() || ate.isDead() || ++n > 8) { cancel(); return; }
                                ate.setHealth(Math.min(ate.getMaxHealth(), ate.getHealth() + 1.0));
                            }
                        }.runTaskTimer(main.this, 12L, 12L);
                        zombieBot.getEquipment().setItemInHand(heldBefore != null ? heldBefore : tb.swordItem());
                        heldBefore = null;
                    }
                    return; // skips combat and navigation this tick
                }
                if (!sliding && zombieBot.getHealth() < Math.min(18.0, Difficulty.current.eatBelow + 6.0) && tb.gapples > 0
                        && (zombieBot.getHealth() < Math.min(14.0, Difficulty.current.eatBelow * 0.6 + 6.0) || combatTarget == null
                        || zombieBot.getLocation().distanceSquared(combatTarget.getLocation()) > 12.25)) {
                    heldBefore = zombieBot.getEquipment().getItemInHand();
                    zombieBot.getEquipment().setItemInHand(new ItemStack(Material.GOLDEN_APPLE));
                    placeHold = 0;
                    eatTicks = 32;   // 1.6 seconds
                    trapHold = 0;
                    return;
                }

                if (placeSafetyBlock(zombieBot, nms, tb.team.wool)) {
                    if (placeHold == 0) {
                        zombieBot.getEquipment().setItemInHand(tb.wool());
                    }
                    placeHold = 10; // keep the pose for 10 ticks after the last placement
                    swingArm(zombieBot, nms);
                }
                if (placeHold > 0) {
                    lookDown(nms);
                    if (--placeHold == 0) {
                        zombieBot.getEquipment().setItemInHand(tb.swordItem());
                    }
                }   // <-- add this

                if (sliding) {
                    slideTick++;
                    double t = Math.min(1.0, slideTick / (double) momentum.slideTicks);
                    double decay = (1.0 - t) * (1.0 - t);
                    double vx = momentum.vx * decay;
                    double vz = momentum.vz * decay;

                    // Stop early at a cliff edge or wall
                    Location l = zombieBot.getLocation();
                    World w = l.getWorld();
                    int bx = (int) Math.floor(l.getX() + vx);
                    int bz = (int) Math.floor(l.getZ() + vz);
                    int by = (int) Math.floor(l.getY() + 0.1);
                    boolean noGround = !w.getBlockAt(bx, by - 1, bz).getType().isSolid();
                    boolean wall = w.getBlockAt(bx, by, bz).getType().isSolid()
                            || w.getBlockAt(bx, by + 1, bz).getType().isSolid();
                    boolean stop = noGround || wall;
                    if (stop) { vx = 0; vz = 0; }

                    // Hold the jump facing, then turn toward the guide stand in the second half
                    if (t >= 0.5) {
                        ArmorStand stand = tb.getGuideStand();
                        if (stand != null && stand.isValid()) {
                            double dx = stand.getLocation().getX() - l.getX();
                            double dz = stand.getLocation().getZ() - l.getZ();
                            float targetYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                            float delta = wrapDeg(targetYaw - yaw);
                            yaw += Math.max(-18f, Math.min(18f, delta));
                        }
                    }
                    applyYaw(nms, yaw, momentum.pitch);

                    // Drive horizontal velocity directly (Y stays with gravity) and block vanilla pathing
                    nms.motX = vx;
                    nms.motZ = vz;
                    nms.getNavigation().n();

                    if (stop || slideTick >= momentum.slideTicks) endSlide();
                    return; // no normal nav during the slide
                }

                // --- TARGET SELECTION (every 5 ticks) ---
                if (combatTarget != null && (!combatTarget.isValid() || combatTarget.isDead())) combatTarget = null;
                if (pickTick++ % 5 == 0) combatTarget = tb.pickCombatTarget(zombieBot, combatTarget);

                // --- IDLE PILLAR: stood still for 5s -> jump and place wool underneath ---
                if (pillarPhase == 1) {
                    lookDown(nms);
                    pillarT++;
                    if (nms.locY >= pillarY + 1.0) {            // near the top of the jump -> place under feet
                        org.bukkit.block.Block pb = zombieBot.getWorld().getBlockAt(pillarBX, (int) Math.floor(pillarY + 0.05), pillarBZ);
                        if (pb.getType() == Material.AIR && !noPlace(zombieBot)) {
                            pb.setType(Material.WOOL);
                            pb.setData(tb.team.wool); BlockTrack.add(pb);
                            zombieBot.getWorld().playSound(pb.getLocation(), org.bukkit.Sound.DIG_WOOL, 1.0f, 1.0f);
                        }
                        swingArm(zombieBot, nms);
                        trapHold = 6;                           // keeps wool out briefly, then swaps back to the sword
                        pillarPhase = 0;
                    } else if (pillarT > 20) {                  // jump failed (low ceiling etc.)
                        zombieBot.getEquipment().setItemInHand(tb.swordItem());
                        pillarPhase = 0;
                    }
                } else {
                    Location pl = zombieBot.getLocation();
                    if (Math.abs(pl.getX() - idleX) < 0.3 && Math.abs(pl.getZ() - idleZ) < 0.3 && Math.abs(pl.getY() - idleY) < 0.5) {
                        idleTicks++;
                    } else {
                        idleTicks = 0; idleX = pl.getX(); idleY = pl.getY(); idleZ = pl.getZ();
                    }
                    if (idleTicks >= 100 && tb.pillarUses < 5 && nms.onGround && nms.fallDistance <= 1.0f && placeHold == 0 && trapHold == 0) {
                        idleTicks = 0;
                        World pw = pl.getWorld();
                        int bx = pl.getBlockX(), bz = pl.getBlockZ();
                        int by = (int) Math.floor(pl.getY() + 0.05);
                        boolean fighting = combatTarget != null && combatTarget.getWorld() == pw
                                && combatTarget.getLocation().distanceSquared(pl) < 9.0;
                        boolean headroom = !pw.getBlockAt(bx, by + 2, bz).getType().isSolid()
                                && !pw.getBlockAt(bx, by + 3, bz).getType().isSolid();
                        if (!fighting && headroom) {
                            tb.pillarUses++;
                            pillarPhase = 1; pillarT = 0;
                            pillarY = nms.locY; pillarBX = bx; pillarBZ = bz;
                            zombieBot.getEquipment().setItemInHand(tb.wool());
                            swingArm(zombieBot, nms);
                            nms.motY = 0.42;                    // jump
                        }
                    }
                }

                // --- RANDOM TRAP BLOCK (wool in front of the opponent's feet) ---
                if (trapHold > 0 && --trapHold == 0 && placeHold == 0)
                    zombieBot.getEquipment().setItemInHand(tb.swordItem());
                if (trapCd > 0) trapCd--;
                if (combatTarget != null && trapHold == 0 && placeHold == 0 && trapCd == 0 && rng.nextInt(Difficulty.current.trapOdds) == 0) {
                    if (trapBlock(zombieBot, nms, combatTarget, tb.team.wool)) {
                        zombieBot.getEquipment().setItemInHand(tb.wool());
                        swingArm(zombieBot, nms);
                        trapHold = 6;                       // ~0.3s with wool out, then back to the sword
                        trapCd = 20 + Difficulty.current.trapOdds + rng.nextInt(40);
                    } else {
                        trapCd = 15;
                    }
                }

                // --- FIREBALLS ---
                if (fbCd > 0) fbCd--;
                LivingEntity ht = tb.getHuntTarget();
                boolean fbFree = fbCd == 0 && placeHold == 0 && trapHold == 0 && pillarPhase == 0
                        && nms.onGround && zombieBot.getHealth() > 8.0;
                if (ht != null && ht.isValid() && ht.getWorld() == zombieBot.getWorld()) {
                    // hunting: 40% chance per hunted opponent to throw one while chasing
                    if (!ht.getUniqueId().equals(huntRolledId)) {
                        huntRolledId = ht.getUniqueId();
                        huntWill = rng.nextInt(100) < Difficulty.current.fbHuntPct;
                    }
                    if (huntWill && fbFree) {
                        double hd = zombieBot.getLocation().distance(ht.getLocation());
                        if (hd >= 5.0 && hd <= 18.0 && zombieBot.hasLineOfSight(ht)
                                && throwFireball(zombieBot, nms, ht)) {
                            trapHold = 6; huntWill = false; fbCd = Difficulty.current.fbCd * 2 / 3;
                        }
                    }
                } else {
                    huntRolledId = null;
                    // normal PvP: rare random throw (~once per 15s while fighting at mid range)
                    if (combatTarget != null && fbFree && rng.nextInt(Difficulty.current.fbFightOdds) == 0) {
                        double cd2 = zombieBot.getLocation().distance(combatTarget.getLocation());
                        if (cd2 >= 2.5 && cd2 <= 9.0 && zombieBot.hasLineOfSight(combatTarget)
                                && throwFireball(zombieBot, nms, combatTarget)) {
                            trapHold = 6; fbCd = Difficulty.current.fbCd;
                        }
                    }
                }

                // --- STUCK IN COMBAT FOR 5s -> fireball at the closest opponent ---
                if (combatTarget != null && combatTarget.getWorld() == zombieBot.getWorld()
                        && zombieBot.getLocation().distanceSquared(combatTarget.getLocation()) > 9.0) {
                    Location sl = zombieBot.getLocation();
                    double sx = sl.getX() - stillX, sz = sl.getZ() - stillZ;
                    if (sx * sx + sz * sz > 0.25) { stillX = sl.getX(); stillZ = sl.getZ(); stillTicks = 0; }
                    else stillTicks++;
                    if (stillTicks >= 100 && placeHold == 0 && trapHold == 0 && pillarPhase == 0) {
                        LivingEntity near = tb.closestEnemy(zombieBot, 25.0);
                        if (near != null && throwFireball(zombieBot, nms, near)) { trapHold = 6; fbCd = Difficulty.current.fbCd; stillTicks = 0; }
                        else stillTicks = 80;   // retry in 1s
                    }
                } else stillTicks = 0;

                // --- BOW ---
                boolean bowOk = false;
                ItemStack inHand = zombieBot.getEquipment().getItemInHand();
                boolean heldBow = inHand != null && inHand.getType() == Material.BOW;
                if (tb.hasBow && tb.arrows > 0 && eatTicks == 0
                        && placeHold == 0 && trapHold == 0 && pillarPhase == 0 && !sliding) {
                    if ((bowTick++ & 3) == 0) {               // re-pick a visible target every 4 ticks
                        bowTgt = combatTarget != null && zombieBot.hasLineOfSight(combatTarget)
                                ? combatTarget : tb.closestEnemy(zombieBot, 50.0);
                        bowLos = bowTgt != null && zombieBot.hasLineOfSight(bowTgt);
                    }
                    if (bowLos && bowTgt != null && bowTgt.isValid() && !bowTgt.isDead()
                            && bowTgt.getWorld() == zombieBot.getWorld()) {
                        double bd = zombieBot.getLocation().distance(bowTgt.getLocation());
                        bowOk = bd <= 50.0 && bd > (heldBow ? 7.0 : 8.0);   // 7 or closer: melee
                        if (bowOk) {
                            if (!heldBow) zombieBot.getEquipment().setItemInHand(new ItemStack(Material.BOW));
                            Location tl = bowTgt.getLocation();
                            faceTo(zombieBot, nms, tl.getX(), tl.getY() + 1.0, tl.getZ());
                            if (bowCd > 0) bowCd--;
                            else {
                                if (bowDraw == 0)
                                    bowNeed = bd >= 22.0 ? 20 : (int) Math.round(8 + (bd - 7.0) / 15.0 * 12.0);
                                bowDraw++;
                                if (bowDraw % 4 == 2) sendBlock(zombieBot, true);   // aiming animation
                                if (bowDraw >= bowNeed) {
                                    double f = bowDraw / 20.0;
                                    shootArrow(zombieBot, nms, bowTgt, Math.min(1.0, (f * f + f * 2.0) / 3.0), rng);
                                    tb.arrows--;
                                    bowDraw = 0;
                                    sendBlock(zombieBot, false);
                                    bowCd = bd >= 22.0 ? 6 : 3;
                                }
                            }
                        }
                    }
                }
                if (!bowOk && (bowDraw > 0 || heldBow)) {     // too close / no sight / no arrows: sword
                    bowDraw = 0;
                    sendBlock(zombieBot, false);
                    if (heldBow) zombieBot.getEquipment().setItemInHand(tb.swordItem());
                }

                // --- KNOCKBACK STICK (aggressive bots) ---
                {
                    ItemStack hh = zombieBot.getEquipment().getItemInHand();
                    boolean holdStick = hh != null && hh.getType() == Material.STICK;
                    boolean wantStick = false;
                    if (System.currentTimeMillis() - Game.playingSince >= 300000L
                            && tb.pers == TeamBot.Personality.AGGRESSIVE && !bowOk && combatTarget != null && combatTarget.getWorld() == zombieBot.getWorld()
                            && placeHold == 0 && trapHold == 0 && pillarPhase == 0
                            && zombieBot.getLocation().distance(combatTarget.getLocation()) <= 4.0) {
                        long nowS = System.currentTimeMillis();
                        if (nowS - stickRoll > 3000L) { stickRoll = nowS; stickRand = rng.nextInt(100) < 20; }
                        wantStick = stickRand || voidBehind(zombieBot.getLocation(), combatTarget.getLocation());
                    }
                    if (wantStick && !holdStick) {
                        ItemStack st = new ItemStack(Material.STICK);
                        st.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.KNOCKBACK, 2);
                        zombieBot.getEquipment().setItemInHand(st);
                    } else if (!wantStick && holdStick) zombieBot.getEquipment().setItemInHand(tb.swordItem());
                }

                // --- COMBAT ---
                if (attackCooldown > 0) attackCooldown--;
                if (combatTarget != reactTgt) { reactTgt = combatTarget; reactAt = System.currentTimeMillis() + Difficulty.current.reactionDelay(); }
                if (attackCooldown == 0 && placeHold == 0 && trapHold == 0 && combatTarget != null
                        && System.currentTimeMillis() >= reactAt) {
                    if (tryAttack(zombieBot, nms, combatTarget, reach)) {
                        attackCooldown = Difficulty.current.attackInterval;
                        reach = rng.nextBoolean() ? 3.0 : 2.5;
                    }
                }

                // --- SPACING + BRIDGE ASSIST (toward combat target) ---
                if (combatTarget != null) {
                    Location cLoc = zombieBot.getLocation();
                    Location cT = combatTarget.getLocation();
                    double cdx = cT.getX() - cLoc.getX(), cdz = cT.getZ() - cLoc.getZ();
                    double cd = Math.sqrt(cdx * cdx + cdz * cdz);
                    if (retreatTicks == 0 && placeHold == 0 && trapHold == 0 && cd <= 6.0) tb.breakCover(zombieBot, combatTarget);

                    // --- RETREAT: low hp and no gapples -> run home (or away), pearl out if far from home ---
                    if (retreatTicks == 0 && (retreatCd == 0 || zombieBot.getHealth() <= 8.0) && tb.gapples == 0
                            && zombieBot.getHealth() <= tb.retreatHp() && cd <= 10.0) {
                        retreatTicks = 120; retreatCd = 200;
                        retreatWall.clear();
                        retreatHome = TeamUpgrades.onIsland(zombieBot, tb.key);
                        retreatBuild = rng.nextInt(100) < Difficulty.current.retreatBlockPct;
                        tb.forceHeal(zombieBot);
                    }
                    if (retreatTicks > 0) {
                        retreatTicks--;
                        double hpR = zombieBot.getHealth();
                        if (tb.healing() && cd <= 14.0 && retreatTicks < 20) retreatTicks = 60;   // keep running while still chased
                        if (hpR >= 12.0 || tb.gapples > 0) retreatTicks = 0;
                        else {
                            if (tb.pearls > 0 && pearlCd == 0 && cd <= 10.0) {
                                tb.throwRescuePearl(zombieBot);
                                pearlCd = 60;
                            }
                            if (retreatBuild && tb.blocks > 0 && trapHold == 0 && placeHold == 0 && cd <= 5.0) {
                                if (nms.onGround && (retreatTicks % 10) == 0) nms.motY = 0.42;          // sprint-jump
                                if ((retreatTicks & 1) == 0) {                                           // rapid wall between us and the chaser
                                    double inv2 = cd < 0.1 ? 0.0 : 1.7 / cd;
                                    int wx = (int) Math.floor(cLoc.getX() + cdx * inv2), wz = (int) Math.floor(cLoc.getZ() + cdz * inv2), wy = cLoc.getBlockY();
                                    boolean placedAny = false;
                                    for (int dy = 0; dy <= 1; dy++) {
                                        org.bukkit.block.Block wb = cLoc.getWorld().getBlockAt(wx, wy + dy, wz);
                                        String wk = wx + "," + (wy + dy) + "," + wz;
                                        if (wb.getType() == Material.AIR && !noPlace(zombieBot) && !retreatWall.contains(wk)
                                                && cLoc.getWorld().getBlockAt(wx, wy + dy - 1, wz).getType().isSolid()) {
                                            wb.setType(Material.WOOL); wb.setData(tb.team.wool); BlockTrack.add(wb); tb.blocks--; placedAny = true;
                                            retreatWall.add(wk);
                                        }
                                    }
                                    if (placedAny) {
                                        zombieBot.getEquipment().setItemInHand(tb.wool());
                                        lookDown(nms); swingArm(zombieBot, nms);
                                        cLoc.getWorld().playSound(cLoc, org.bukkit.Sound.DIG_WOOL, 1.0f, 1.0f);
                                        trapHold = 6;
                                    }
                                }
                            }
                            zombieBot.setTarget(null);
                            double tx, tz;
                            Location home = BlueNavigator.beds.get(tb.key);
                            Location healLoc = tb.healTarget();
                            if (healLoc != null) { tx = healLoc.getX(); tz = healLoc.getZ(); }
                            else if (retreatHome && home != null) { tx = home.getX() + 0.5; tz = home.getZ() + 0.5; }
                            else {
                                double inv = cd < 0.1 ? 0.0 : 8.0 / cd;
                                tx = cLoc.getX() - cdx * inv; tz = cLoc.getZ() - cdz * inv;
                                if (!hasFloor(cLoc.getWorld(), tx, cLoc.getY(), tz)) { tx = cLoc.getX(); tz = cLoc.getZ(); }
                            }
                            if (navTick++ % 4 == 0) nms.getNavigation().a(tx, cLoc.getY(), tz, 1.5D);
                            return;      // attacks above still fire if the enemy is in reach
                        }
                    }

                    // --- STRAFE inside fighting range (never steps off an edge) ---
                    if (cd <= STRAFE_RANGE) {
                        if (--strafeT <= 0) { strafeT = 8 + rng.nextInt(14); if (rng.nextInt(100) < 60) strafeDir = -strafeDir; }
                        double approach = cd > MAINTAIN_DIST + 0.4 ? 0.05 : 0.0;
                        if (!strafe(zombieBot, nms, cdx, cdz, cd, strafeDir, approach)) strafeDir = -strafeDir;
                        nms.getNavigation().n();
                        if (cd < MAINTAIN_DIST - 0.5) backOff(zombieBot, nms, cdx, cdz, cd);
                        assistTimer = 0; stuckCount = 0;
                        return;
                    }

                    // Stuck detection: barely moved for ~10 ticks while the enemy is out of reach -> build our own path
                    if (assistTimer == 0 && placeHold == 0 && nms.onGround && cd > MAINTAIN_DIST + 0.3) {
                        if (++stuckCheck >= 5) {
                            stuckCheck = 0;
                            double mx = cLoc.getX() - lastX, mz = cLoc.getZ() - lastZ;
                            stuckCount = (mx * mx + mz * mz < 0.04) ? stuckCount + 1 : 0;
                            lastX = cLoc.getX(); lastZ = cLoc.getZ();
                            if (stuckCount >= 2) {
                                assistTimer = 40; // 2 seconds of manual bridging/sidestepping
                                stuckCount = 0;
                                nms.getNavigation().n();
                            }
                        }
                    }

                    if (assistTimer > 0) {
                        assistTimer--;
                        if (assistPlaceCd > 0) assistPlaceCd--;
                        if (assistStep(zombieBot, nms, cdx, cdz, assistPlaceCd == 0, tb.team.wool)) {
                            assistPlaceCd = 3; // one wool every 3 ticks
                            if (placeHold == 0) {
                                zombieBot.getEquipment().setItemInHand(tb.wool());
                            }
                            placeHold = 10; // reuses your look-down + wool-in-hand pose
                            swingArm(zombieBot, nms);
                        }
                        return; // assist drives movement, skip vanilla navigation
                    }
                }

// --- NAVIGATION (re-path faster while fighting) ---
                int navInterval = (combatTarget != null) ? 4 : 10;
                if (navTick++ % navInterval != 0) return;

// An enemy bed close by beats the guide stand (but not a fight)
                Location bed = (combatTarget == null) ? tb.getNearbyEnemyBed(zombieBot.getLocation(), 8.0) : null;

                zombieBot.setTarget(combatTarget);

                try {
                    if (tb.isBusy()) {
                        nms.getNavigation().n();   // stand still while building / mining
                    } else if (bed != null) {
                        nms.getNavigation().a(bed.getX(), bed.getY(), bed.getZ(), 1.4D);
                    } else {
                        Entity goal = (combatTarget != null) ? combatTarget : tb.getGuideStand();
                        if (goal == null || !goal.isValid() || goal.isDead()) return;
                        net.minecraft.server.v1_8_R3.Entity nmsGoal = ((CraftEntity) goal).getHandle();
                        nms.getNavigation().a(nmsGoal.locX, nmsGoal.locY, nmsGoal.locZ, 1.4D);
                    }
                } catch (Exception ignored) {}
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    /** Sets every rotation field so body, head and look all snap together. */
    private static void applyYaw(EntityZombie nms, float yaw, float pitch) {
        nms.yaw = yaw;   nms.lastYaw = yaw;
        nms.pitch = pitch; nms.lastPitch = pitch;
        nms.aI = yaw;    nms.aJ = yaw;   // body
        nms.aK = yaw;    nms.aL = yaw;   // head
    }

    private static float wrapDeg(float a) {
        a %= 360f;
        if (a >= 180f) a -= 360f;
        if (a < -180f) a += 360f;
        return a;
    }

    /** Players may only break blocks placed during the match; they drop as items. Creative mode is exempt. */
    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerBreak(BlockBreakEvent e) {
        org.bukkit.block.Block b = e.getBlock();
        if (b.getY() < 60 && Math.abs(b.getX()) <= 2 && Math.abs(b.getZ()) <= 2 && e.getPlayer().getGameMode() != GameMode.CREATIVE) { e.setCancelled(true); return; }
        if (b.getType() == Material.BED_BLOCK) return;                    // beds are handled by onBedBreak
        if (e.getPlayer().getGameMode() == GameMode.CREATIVE) return;
        e.setCancelled(true);
        if (!BlockTrack.has(b)) return;                                   // arena: indestructible
        b.getWorld().playEffect(b.getLocation(), org.bukkit.Effect.STEP_SOUND, b.getTypeId());
        BlockTrack.breakAndDrop(b);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerPlace(org.bukkit.event.block.BlockPlaceEvent e) {
        BlockTrack.add(e.getBlock());
    }

    /** Clutch rule: never above an island; only after dropping off the END of one (island block within 4 blocks sideways). */
    public static boolean mayClutch(Location l) {
        for (TeamBot vt : BotManager.all()) {                    // a bot that is voiding on purpose must not clutch
            Zombie vz = vt.bot();
            if (vt.voiding && vz != null && vz.getWorld() == l.getWorld() && vz.getLocation().distanceSquared(l) < 4.0) return false;
        }
        World w = l.getWorld();
        int x = l.getBlockX(), z = l.getBlockZ(), y = (int) Math.floor(l.getY() + 0.05);
        for (int yy = y - 1; yy >= Math.max(0, y - 60); yy--) {
            org.bukkit.block.Block b = w.getBlockAt(x, yy, z);
            if (b.getType().isSolid() && !BlockTrack.has(b)) return false;      // island ground below us = we are above an island
        }
        for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) {
            if (dx * dx + dz * dz > 16) continue;                                // within 4 blocks
            for (int dy = -3; dy <= 10; dy++) {
                org.bukkit.block.Block b = w.getBlockAt(x + dx, y + dy, z + dz);
                if (b.getType().isSolid() && !BlockTrack.has(b)) return true;    // island edge block (not placed in the match)
            }
        }
        return false;
    }

    /** If 4 blocks below the bot are all non-solid, place one wool block directly under its feet. Skips if already falling. */
    private boolean placeSafetyBlock(Zombie bot, EntityZombie nms, byte wd) {
        if (noPlace(bot)) return false;
        if (nms.fallDistance > 1.0f) return false; // already falling -> stop placing

        Location l = bot.getLocation();
        World w = l.getWorld();
        int x = l.getBlockX(), z = l.getBlockZ();
        int y = (int) Math.floor(l.getY() + 0.05);

        for (int i = 1; i <= 4; i++) {
            if (w.getBlockAt(x, y - i, z).getType().isSolid()) return false;
        }
        if (!mayClutch(l)) return false;

        org.bukkit.block.Block b = w.getBlockAt(x, y - 1, z);
        if (b.getType() != Material.AIR) return false;
        b.setType(Material.WOOL);
        b.setData(wd); BlockTrack.add(b);
        w.playSound(b.getLocation(), org.bukkit.Sound.DIG_WOOL, 1.0f, 1.0f);
        return true;
    }

    /** Points the bot's look target just ahead of its feet (~70° down). Call every tick while it should look down. */
    private static void lookDown(EntityZombie nms) {
        double rad = Math.toRadians(nms.yaw);
        nms.getControllerLook().a(nms.locX - Math.sin(rad) * 0.6, nms.locY - 0.2, nms.locZ + Math.cos(rad) * 0.6, 30f, 60f);
    }

    /** Places wool on the opponent's side facing us, only if we're within 4 blocks. Returns true if placed. */
    private boolean trapBlock(Zombie bot, EntityZombie nms, LivingEntity target, byte wd) {
        if (target.getWorld() != bot.getWorld() || !nms.onGround) return false;
        Location b = bot.getLocation(), t = target.getLocation();
        if (b.distanceSquared(t) > 16.0 || Math.abs(b.getY() - t.getY()) > 2.0) return false;

        double dx = b.getX() - t.getX(), dz = b.getZ() - t.getZ();
        int sx = 0, sz = 0;
        if (Math.abs(dx) >= Math.abs(dz)) sx = dx >= 0 ? 1 : -1; else sz = dz >= 0 ? 1 : -1;

        World w = b.getWorld();
        int x = t.getBlockX() + sx, z = t.getBlockZ() + sz;
        int y = (int) Math.floor(t.getY() + 0.05);
        double cx = x + 0.5, cz = z + 0.5;

        // never place inside the bot or the opponent (would suffocate them)
        if (Math.abs(b.getX() - cx) < 0.8 && Math.abs(b.getZ() - cz) < 0.8) return false;
        if (Math.abs(t.getX() - cx) < 0.8 && Math.abs(t.getZ() - cz) < 0.8) return false;
        if (w.getBlockAt(x, y, z).getType() != Material.AIR) return false;
        if (!w.getBlockAt(x, y - 1, z).getType().isSolid()) return false;

        // the placed block must be within 4 blocks of the bot
        double ddx = cx - b.getX(), ddy = (y + 0.5) - (b.getY() + 1.62), ddz = cz - b.getZ();
        if (ddx * ddx + ddy * ddy + ddz * ddz > 16.0) return false;

        faceTo(bot, nms, cx, y + 0.5, cz);
        org.bukkit.block.Block blk = w.getBlockAt(x, y, z);
        blk.setType(Material.WOOL);
        blk.setData(wd); BlockTrack.add(blk);
        w.playSound(blk.getLocation(), org.bukkit.Sound.DIG_WOOL, 1.0f, 1.0f);
        return true;
    }

    /** Snap server + client rotation toward a point. */
    private static void faceTo(Zombie bot, EntityZombie nms, double x, double y, double z) {
        double dx = x - nms.locX, dy = y - (nms.locY + 1.62), dz = z - nms.locZ;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        applyYaw(nms, yaw, pitch);
        byte yb = (byte) (int) (yaw * 256.0F / 360.0F), pb = (byte) (int) (pitch * 256.0F / 360.0F);
        PacketPlayOutEntityHeadRotation head = new PacketPlayOutEntityHeadRotation(nms, yb);
        PacketPlayOutEntity.PacketPlayOutEntityLook look = new PacketPlayOutEntity.PacketPlayOutEntityLook(nms.getId(), yb, pb, nms.onGround);
        for (Player p : bot.getWorld().getPlayers()) {
            PlayerConnection pc = ((CraftPlayer) p).getHandle().playerConnection;
            pc.sendPacket(head);
            pc.sendPacket(look);
        }
    }

    private static void swingArm(Zombie bot, EntityZombie nms) {
        PacketPlayOutAnimation packet = new PacketPlayOutAnimation(nms, 0); // 0 = swing arm
        for (Player p : Bukkit.getOnlinePlayers()) {
            ((CraftPlayer) p).getHandle().playerConnection.sendPacket(packet);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBotDamaged(EntityDamageByEntityEvent e) {
        TeamBot tb = BotManager.of(e.getEntity());
        if (tb == null) return;
        tb.onDamaged(e);
        // 60% chance: can't place blocks under itself for 2 seconds after being hit
        if (!noPlace(e.getEntity()) && Math.random() < 0.60)
            noPlaceUntil.put(e.getEntity().getUniqueId(), System.currentTimeMillis() + 2000L);
    }

    private static final double MAINTAIN_DIST = 2.0; // stop walking at this horizontal distance
    private static final double STRAFE_RANGE = 3.6, RETREAT_HP = 7.0;
    private static boolean solidAt(World w, int x, int y, int z) {
        return w.getBlockAt(x, y, z).getType().isSolid();
    }

    /**
     * Moves one block toward the target, going around walls/pillars and placing wool over 4-deep gaps.
     * Returns true only if a wool block was placed this call.
     */
    private boolean assistStep(Zombie bot, EntityZombie nms, double dx, double dz, boolean mayPlace, byte wd) {
        if (noPlace(bot)) mayPlace = false;
        if (!nms.onGround || nms.fallDistance > 1.0f) return false;

        Location l = bot.getLocation();
        World w = l.getWorld();
        int bx = l.getBlockX(), bz = l.getBlockZ();
        int by = (int) Math.floor(l.getY() + 0.05);

        int sx = dx >= 0 ? 1 : -1, sz = dz >= 0 ? 1 : -1;
        // try: main axis toward target, other axis toward target, then sidesteps (never straight back)
        int[][] dirs = Math.abs(dx) >= Math.abs(dz)
                ? new int[][]{{sx, 0}, {0, sz}, {0, -sz}}
                : new int[][]{{0, sz}, {sx, 0}, {-sx, 0}};

        for (int[] d : dirs) {
            int cx = bx + d[0], cz = bz + d[1];

            // 1-block step: vanilla jump handles it. 2+ block wall/pillar: try the next direction.
            if (solidAt(w, cx, by, cz)) {
                if (solidAt(w, cx, by + 1, cz) || solidAt(w, cx, by + 2, cz)) continue;
                nms.getControllerMove().a(cx + 0.5, l.getY() + 1.0, cz + 0.5, 1.2D);
                return false;
            }
            if (solidAt(w, cx, by + 1, cz)) continue; // no head room

            boolean floor = false;
            for (int i = 1; i <= 4; i++) {
                if (solidAt(w, cx, by - i, cz)) { floor = true; break; }
            }

            boolean placed = false;
            if (!floor) { // 4+ deep air gap -> bridge it
                if (!mayPlace || !solidAt(w, bx, by - 1, bz)) return false; // wait / only extend from solid ground
                org.bukkit.block.Block b = w.getBlockAt(cx, by - 1, cz);
                b.setType(Material.WOOL);
                b.setData(wd); BlockTrack.add(b);
                w.playSound(b.getLocation(), org.bukkit.Sound.DIG_WOOL, 1.0f, 1.0f);
                placed = true;
            }
            nms.getControllerMove().a(cx + 0.5, l.getY(), cz + 0.5, 1.2D);
            return placed;
        }
        return false;
    }

    /** Steps 1 block away from the target (never off a ledge) so the bot doesn't stand inside it. */
    private static void backOff(Zombie bot, EntityZombie nms, double dx, double dz, double d) {
        if (d < 0.01 || !nms.onGround) return;
        Location l = bot.getLocation();
        double px = l.getX() - dx / d, pz = l.getZ() - dz / d;
        int fy = (int) Math.floor(l.getY() + 0.05) - 1;
        if (!l.getWorld().getBlockAt((int) Math.floor(px), fy, (int) Math.floor(pz)).getType().isSolid()) return;
        nms.getControllerMove().a(px, l.getY(), pz, 1.0D);
    }

    /** Circle-strafes around the target (+ tiny approach). Returns false if the step would leave solid ground. */
    private static boolean strafe(Zombie bot, EntityZombie nms, double dx, double dz, double d, int dir, double approach) {
        if (d < 0.01 || !nms.onGround) return true;
        double ux = dx / d, uz = dz / d;
        double vx = -uz * dir * 0.17 + ux * approach;
        double vz =  ux * dir * 0.17 + uz * approach;
        Location l = bot.getLocation();
        if (!hasFloor(l.getWorld(), l.getX() + vx * 6, l.getY(), l.getZ() + vz * 6)) return false;   // ~6 ticks ahead
        nms.motX = vx; nms.motZ = vz;
        return true;
    }

    private static boolean hasFloor(World w, double x, double y, double z) {
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z), by = (int) Math.floor(y + 0.05);
        for (int i = 1; i <= 3; i++) if (w.getBlockAt(bx, by - i, bz).getType().isSolid()) return true;
        return false;
    }

    @EventHandler
    public void onWeather(WeatherChangeEvent e) {
        if (e.toWeatherState()) e.setCancelled(true);
    }

    @EventHandler
    public void onThunder(ThunderChangeEvent e) {
        if (e.toThunderState()) e.setCancelled(true);
    }

    @EventHandler
    public void onPlayerDeath(final PlayerDeathEvent e) {
        final Player p = e.getEntity();
        new BukkitRunnable() {
            @Override public void run() {
                if (p.isOnline() && p.isDead()) p.spigot().respawn();
            }
        }.runTaskLater(this, 1L);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBedBreak(BlockBreakEvent e) {
        if (e.getBlock().getType() != Material.BED_BLOCK) return;
        e.setCancelled(true);
        BotManager.playerBrokeBed(e.getBlock(), e.getPlayer());
    }

    /** Use on any broadcast text: capitalizes the first letter after "> ". */
    public static String capAfterArrow(String s) {
        int i = s.indexOf("> ");
        if (i < 0) return s;
        int j = i + 2;
        while (j + 1 < s.length() && s.charAt(j) == '\u00A7') j += 2; // skip colour codes
        if (j >= s.length()) return s;
        return s.substring(0, j) + Character.toUpperCase(s.charAt(j)) + s.substring(j + 1);
    }

    public static void hideBot(Entity bot) {
        if (bot == null) return;
        final int id = bot.getEntityId();
        final PacketPlayOutEntityDestroy d = new PacketPlayOutEntityDestroy(id);
        for (Player p : Bukkit.getOnlinePlayers()) ((CraftPlayer) p).getHandle().playerConnection.sendPacket(d);
        Bukkit.getScheduler().runTaskLater(JavaPlugin.getProvidingPlugin(main.class), new Runnable() {
            @Override public void run() {
                for (Player p : Bukkit.getOnlinePlayers()) ((CraftPlayer) p).getHandle().playerConnection.sendPacket(d);
            }
        }, 2L);
    }

    public ShopManager getShopManager() {
        return this.shopManager;
    }

    private static ItemStack nameFireball(ItemStack s) {
        if (s != null && s.getType() == Material.FIREBALL) {
            org.bukkit.inventory.meta.ItemMeta m = s.getItemMeta();
            if (m != null && !(ChatColor.WHITE + "Fireball").equals(m.getDisplayName())) {
                m.setDisplayName(ChatColor.WHITE + "Fireball");
                s.setItemMeta(m);
            }
        }
        return s;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onFireballDamage(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof org.bukkit.entity.Fireball
                && !(e.getDamager() instanceof org.bukkit.entity.SmallFireball)
                && e.getEntity() instanceof LivingEntity) e.setDamage(4.0);
    }

    /** Top speed of a fireball in blocks/tick. Lower = slower. */
    private static final double FIREBALL_SPEED = 0.8;

    /** Fireballs accelerate by themselves, so cap their speed every tick. */
    private void capFireball(final org.bukkit.entity.Fireball fb) {
        new BukkitRunnable() {
            @Override public void run() {
                if (!fb.isValid() || fb.isDead()) { cancel(); return; }
                net.minecraft.server.v1_8_R3.EntityFireball h =
                        ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftFireball) fb).getHandle();
                double s = Math.sqrt(h.motX * h.motX + h.motY * h.motY + h.motZ * h.motZ);
                if (s <= FIREBALL_SPEED) return;
                double k = FIREBALL_SPEED / s;
                h.motX *= k; h.motY *= k; h.motZ *= k;     // set directly: no automatic velocity packet
                net.minecraft.server.v1_8_R3.PacketPlayOutEntityVelocity pk =
                        new net.minecraft.server.v1_8_R3.PacketPlayOutEntityVelocity(h.getId(), h.motX, h.motY, h.motZ);
                for (Player p : fb.getWorld().getPlayers())
                    ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer) p).getHandle().playerConnection.sendPacket(pk);
            }
        }.runTaskTimer(this, 1L, 1L);
    }

    /** pow = 0..1 (draw power). Aims with gravity drop and a little target lead. */
    private void shootArrow(Zombie bot, EntityZombie nms, LivingEntity target, double pow, java.util.Random rng) {
        Location eye = bot.getEyeLocation();
        Location tl = target.getLocation().add(0, 1.0, 0);
        double speed = Math.max(0.8, 3.0 * pow);
        double dist = eye.distance(tl);
        double t = dist / speed;                                   // flight time in ticks
        org.bukkit.util.Vector tv = target.getVelocity();
        double lead = Math.min(t, 15.0) * 0.6;
        double dx = tl.getX() + tv.getX() * lead - eye.getX();
        double dz = tl.getZ() + tv.getZ() * lead - eye.getZ();
        double dy = tl.getY() - eye.getY() + 0.03 * t * t;         // aim high to cancel arrow drop
        double err = 0.02 * dist;                                  // small inaccuracy
        dx += (rng.nextDouble() - 0.5) * err; dy += (rng.nextDouble() - 0.5) * err; dz += (rng.nextDouble() - 0.5) * err;
        org.bukkit.util.Vector v = new org.bukkit.util.Vector(dx, dy, dz).normalize().multiply(speed);
        faceTo(bot, nms, eye.getX() + v.getX() * 5, eye.getY() + v.getY() * 5, eye.getZ() + v.getZ() * 5);
        org.bukkit.entity.Arrow a = bot.launchProjectile(org.bukkit.entity.Arrow.class, v);
        a.setCritical(pow >= 0.95);
        bot.getWorld().playSound(bot.getLocation(), Sound.SHOOT_ARROW, 1.0f, (float) (0.8 + pow * 0.5));
        swingArm(bot, nms);
    }

    /** True if there is no ground 1-2 blocks behind the target (as seen from the attacker). */
    private boolean voidBehind(Location from, Location t) {
        double dx = t.getX() - from.getX(), dz = t.getZ() - from.getZ();
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.1) return false;
        dx /= len; dz /= len;
        for (int k = 1; k <= 2; k++) {
            int x = (int) Math.floor(t.getX() + dx * k), z = (int) Math.floor(t.getZ() + dz * k);
            for (int y = t.getBlockY() - 1; y >= t.getBlockY() - 6; y--)
                if (t.getWorld().getBlockAt(x, y, z).getType().isSolid()) return false;
        }
        return true;
    }

    private boolean throwFireball(Zombie bot, EntityZombie nms, LivingEntity target) {
        if (System.currentTimeMillis() - Game.playingSince < 300000L) return false;   // bots get fireballs 5 min into the match
        Location eye = bot.getEyeLocation();
        Location tl = target.getLocation().add(0, 1.0, 0);
        org.bukkit.util.Vector dir = tl.toVector().subtract(eye.toVector());
        if (dir.lengthSquared() < 4.0) return false;
        dir.normalize();
        faceTo(bot, nms, tl.getX(), tl.getY(), tl.getZ());
        org.bukkit.entity.Fireball fb = bot.launchProjectile(org.bukkit.entity.Fireball.class);
        fb.setDirection(dir);
        fb.setIsIncendiary(false);
        fb.setYield(2.6f); capFireball(fb);
        bot.getWorld().playSound(bot.getLocation(), org.bukkit.Sound.GHAST_FIREBALL, 1.0f, 1.0f);
        swingArm(bot, nms);
        bot.getEquipment().setItemInHand(nameFireball(new ItemStack(Material.FIREBALL)));
        return true;
    }

    private final java.util.Map<UUID, Long> fireballCd = new java.util.HashMap<>();

    @EventHandler
    public void onFireballUse(org.bukkit.event.player.PlayerInteractEvent e) {
        if (e.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_AIR
                && e.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) return;
        ItemStack it = e.getItem();
        if (it == null || it.getType() != Material.FIREBALL) return;
        e.setCancelled(true);                       // stops it placing fire
        Player p = e.getPlayer();
        if (p.getGameMode() != GameMode.SURVIVAL) return;

        long now = System.currentTimeMillis();
        Long last = fireballCd.get(p.getUniqueId());
        if (last != null && now - last < 500L) return;
        fireballCd.put(p.getUniqueId(), now);

        org.bukkit.entity.Fireball fb = p.launchProjectile(org.bukkit.entity.Fireball.class);
        fb.setDirection(p.getLocation().getDirection());
        fb.setIsIncendiary(false);
        fb.setYield(2.6f); capFireball(fb);
        p.getWorld().playSound(p.getLocation(), org.bukkit.Sound.GHAST_FIREBALL, 1.0f, 1.0f);

        if (it.getAmount() > 1) it.setAmount(it.getAmount() - 1);
        else p.setItemInHand(null);
        p.updateInventory();
    }

    private final java.util.Map<UUID, Long> blockUntil = new java.util.HashMap<>();

    private void sendBlock(Zombie z, boolean on) {
        DataWatcher dw = new DataWatcher(null);
        dw.a(0, (byte) (on ? 0x10 : 0));
        net.minecraft.server.v1_8_R3.PacketPlayOutEntityMetadata pk =
                new net.minecraft.server.v1_8_R3.PacketPlayOutEntityMetadata(z.getEntityId(), dw, true);
        for (Player p : Bukkit.getOnlinePlayers())
            ((CraftPlayer) p).getHandle().playerConnection.sendPacket(pk);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBotBlock(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Zombie) || BotManager.of(e.getEntity()) == null) return;
        if (!(e.getDamager() instanceof LivingEntity)) return;   // melee only
        final Zombie z = (Zombie) e.getEntity();
        ItemStack hand = z.getEquipment().getItemInHand();
        if (hand == null || !hand.getType().name().endsWith("_SWORD")) return;

        long now = System.currentTimeMillis();
        Long until = blockUntil.get(z.getUniqueId());
        boolean blocking = until != null && now < until;
        if (!blocking) {
            if (Math.random() > 0.40) return;                    // 40% chance to block when hit
            blockUntil.put(z.getUniqueId(), now + 600L);         // block lasts 12 ticks
            sendBlock(z, true);
            Bukkit.getScheduler().runTaskLater(this, new Runnable() {
                @Override public void run() { if (z.isValid()) sendBlock(z, false); }
            }, 12L);
        }
        e.setDamage(e.getDamage() / 2.0);                        // 6 -> 3, 3 -> 1.5
    }

    /** A bot that is blocking still gets knocked back by melee and arrows. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockingKnockback(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Zombie) || BotManager.of(e.getEntity()) == null) return;
        final Zombie z = (Zombie) e.getEntity();
        Long until = blockUntil.get(z.getUniqueId());
        if (until == null || System.currentTimeMillis() >= until) return;
        Entity d = e.getDamager();
        if (d instanceof Projectile && ((Projectile) d).getShooter() instanceof Entity) d = (Entity) ((Projectile) d).getShooter();
        if (!(d instanceof LivingEntity)) return;                       // blasts already have their own knockback
        org.bukkit.util.Vector v = z.getLocation().toVector().subtract(d.getLocation().toVector());
        v.setY(0);
        if (v.lengthSquared() < 0.0001) return;
        v.normalize();
        final org.bukkit.util.Vector kb = new org.bukkit.util.Vector(v.getX() * 0.45, 0.36, v.getZ() * 0.45);
        Bukkit.getScheduler().runTask(this, new Runnable() {
            @Override public void run() { if (z.isValid()) z.setVelocity(kb); }
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onArmorStandDamage(org.bukkit.event.entity.EntityDamageEvent e) {
        if (e.getEntity() instanceof org.bukkit.entity.ArmorStand) e.setCancelled(true);
    }

    /** Fireballs break wool + planks. TNT also breaks ladders + end stone. Beds, glass and the arena survive. */
    @EventHandler
    public void onFireballExplode(org.bukkit.event.entity.EntityExplodeEvent e) {
        boolean tnt = e.getEntity() instanceof org.bukkit.entity.TNTPrimed;
        if (!tnt && !(e.getEntity() instanceof org.bukkit.entity.Fireball)) return;
        Location c = e.getLocation();
        java.util.Iterator<org.bukkit.block.Block> iter = e.blockList().iterator();
        while (iter.hasNext()) {
            org.bukkit.block.Block eb = iter.next();
            if (!blastBreaks(eb, tnt) || shielded(c, eb.getLocation().add(0.5, 0.5, 0.5), eb)) iter.remove();
        }
        if (tnt) e.setYield(0f);
        LivingEntity pusher = null;
        if (tnt) {
            org.bukkit.entity.Entity so = ((org.bukkit.entity.TNTPrimed) e.getEntity()).getSource();
            if (so instanceof LivingEntity) pusher = (LivingEntity) so;
        } else {
            Object so = ((org.bukkit.entity.Fireball) e.getEntity()).getShooter();
            if (so instanceof LivingEntity) pusher = (LivingEntity) so;
        }
        blastKnockback(c, e.getEntity(), pusher);
    }

    private static boolean blastBreaks(org.bukkit.block.Block b, boolean tnt) {
        Material m = b.getType();
        boolean ok = m == Material.WOOL || m == Material.WOOD || (tnt && (m == Material.LADDER || m == Material.ENDER_STONE));
        return ok && BlockTrack.has(b);
    }

    /** Hypixel-style knockback (horizontal + vertical, stronger when close). Used by TNT, fireballs and bot fireball-jumps. */
    public void blastKnockback(Location c, org.bukkit.entity.Entity origin, LivingEntity pusher) {
        final double R = 6.0;
        for (org.bukkit.entity.Entity en : origin.getNearbyEntities(R, R, R)) {
            if (en == origin || !(en instanceof LivingEntity) || en instanceof org.bukkit.entity.ArmorStand) continue;
            org.bukkit.util.Vector v = en.getLocation().add(0, 0.9, 0).toVector().subtract(c.toVector());
            double d = v.length();
            if (d > R) continue;
            if (shielded(c, en.getLocation().add(0, 0.9, 0), null)) continue;      // blast-proof glass in the way
            double f = 1.0 - d / R;
            double hl = Math.sqrt(v.getX() * v.getX() + v.getZ() * v.getZ());
            double str = 1.4 * f + 0.25;
            double vx = hl < 0.01 ? 0 : v.getX() / hl * str;
            double vz = hl < 0.01 ? 0 : v.getZ() / hl * str;
            double vy = 0.80 + 0.60 * f;
            en.setVelocity(new org.bukkit.util.Vector(vx, vy, vz));
            if (pusher != null && pusher != en) {
                lastHitBy.put(en.getUniqueId(), pusher);
                lastHitAt.put(en.getUniqueId(), System.currentTimeMillis());
                lastHitter.put(vid(en), pusher);
            }
        }
    }

    /** Fireball-style block damage around a point (wool + planks that were placed in the match; glass shields). */
    public void blastBlocks(Location c, double r) {
        int n = (int) Math.ceil(r);
        for (int dx = -n; dx <= n; dx++) for (int dy = -n; dy <= n; dy++) for (int dz = -n; dz <= n; dz++) {
            org.bukkit.block.Block b = c.getWorld().getBlockAt(c.getBlockX() + dx, c.getBlockY() + dy, c.getBlockZ() + dz);
            Location bc = b.getLocation().add(0.5, 0.5, 0.5);
            if (bc.distance(c) > r || !blastBreaks(b, false) || shielded(c, bc, b)) continue;
            if (Math.random() < 0.3) BlockTrack.breakAndDrop(b); else BlockTrack.erase(b);   // like a real fireball: 30% drop
        }
    }

    /** True if a shop-bought glass block lies between the blast and the target. */
    public static boolean shielded(Location from, Location to, org.bukkit.block.Block ignore) {
        org.bukkit.util.Vector d = to.toVector().subtract(from.toVector());
        double len = d.length();
        if (len < 0.5) return false;
        d.normalize().multiply(0.4);
        Location p = from.clone();
        org.bukkit.block.Block start = from.getBlock();
        for (int i = 1; i < (int) (len / 0.4); i++) {
            p.add(d);
            org.bukkit.block.Block b = p.getBlock();
            if (b.equals(ignore) || b.equals(start)) continue;
            if ((b.getType() == Material.GLASS || b.getType() == Material.STAINED_GLASS) && BlockTrack.has(b)) return true;
        }
        return false;
    }

    /** Spawns TNT that is already lit (3 second fuse), credited to `src`. */
    public void spawnTnt(Location l, LivingEntity src) {
        net.minecraft.server.v1_8_R3.World nw = ((CraftWorld) l.getWorld()).getHandle();
        net.minecraft.server.v1_8_R3.EntityTNTPrimed t = new net.minecraft.server.v1_8_R3.EntityTNTPrimed(
                nw, l.getX(), l.getY(), l.getZ(), ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftLivingEntity) src).getHandle());
        t.fuseTicks = 60;
        nw.addEntity(t);
        l.getWorld().playSound(l, org.bukkit.Sound.FUSE, 1f, 1f);
    }

    /** Placing TNT lights it straight away. */
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    @SuppressWarnings("deprecation")
    public void onTntPlace(org.bukkit.event.block.BlockPlaceEvent e) {
        if (e.getBlockPlaced().getType() != Material.TNT) return;
        Player p = e.getPlayer();
        e.setCancelled(true);
        if (Game.teamOf(p) == null) return;
        ItemStack h = p.getItemInHand();
        if (h != null && h.getType() == Material.TNT) {
            if (h.getAmount() > 1) h.setAmount(h.getAmount() - 1); else p.setItemInHand(null);
            p.updateInventory();
        }
        spawnTnt(e.getBlockPlaced().getLocation().add(0.5, 0.0, 0.5), p);
    }

    /** TNT hurts much less than a fireball. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTntDamage(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof org.bukkit.entity.TNTPrimed) e.setDamage(e.getDamage() * 0.35);
    }

    /** Left-click (arm swing) a fireball within 4 blocks to send it back. */
    @EventHandler
    public void onFireballPunch(org.bukkit.event.player.PlayerAnimationEvent e) {
        Player p = e.getPlayer();
        org.bukkit.util.Vector dir = p.getEyeLocation().getDirection();
        org.bukkit.util.Vector eye = p.getEyeLocation().toVector();
        for (org.bukkit.entity.Entity en : p.getNearbyEntities(5, 5, 5)) {
            if (!(en instanceof org.bukkit.entity.Fireball) || en instanceof org.bukkit.entity.SmallFireball) continue;
            org.bukkit.util.Vector v = en.getLocation().toVector().subtract(eye);
            double t = v.dot(dir);
            if (t < 0 || t > 4.5) continue;
            if (v.clone().subtract(dir.clone().multiply(t)).length() > 1.0) continue;
            org.bukkit.entity.Fireball fb = (org.bukkit.entity.Fireball) en;
            fb.setShooter(p);
            fb.setDirection(dir);
            fb.setVelocity(dir.clone().multiply(FIREBALL_SPEED));
            return;
        }
    }

    @EventHandler
    public void onFireballPrime(org.bukkit.event.entity.ExplosionPrimeEvent e) {
        if (e.getEntity() instanceof org.bukkit.entity.Fireball) e.setFire(false);
    }

    // keep the item named "Fireball" when picked up / held
    @EventHandler
    public void onFireballPickup(org.bukkit.event.player.PlayerPickupItemEvent e) {
        ItemStack s = e.getItem().getItemStack();
        if (s.getType() == Material.FIREBALL) e.getItem().setItemStack(nameFireball(s));
    }

    @EventHandler
    public void onFireballHeld(org.bukkit.event.player.PlayerItemHeldEvent e) {
        nameFireball(e.getPlayer().getInventory().getItem(e.getNewSlot()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onArrowHitFeedback(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof org.bukkit.entity.Arrow)) return;
        org.bukkit.entity.Arrow a = (org.bukkit.entity.Arrow) e.getDamager();
        if (!(a.getShooter() instanceof Player) || !(e.getEntity() instanceof LivingEntity)) return;
        Player shooter = (Player) a.getShooter();
        LivingEntity v = (LivingEntity) e.getEntity();
        if (v.equals(shooter)) return;

        String name;
        ChatColor col = ChatColor.WHITE;
        TeamBot tb = BotManager.of(v);
        if (tb != null) {
            name = tb.botName();
            col = tb.team.chat;
        } else if (v instanceof Player) {
            name = ((Player) v).getName();
            BotTeam pt = Game.teamOf((Player) v);
            if (pt != null) col = pt.chat;
        } else return;

        double hearts = Math.max(0.0, v.getHealth() - e.getFinalDamage()) / 2.0;
        shooter.sendMessage(col + name + ChatColor.YELLOW + " is on " + ChatColor.RED
                + String.format("%.1f", hearts) + "\u2764");
        shooter.playSound(shooter.getLocation(), org.bukkit.Sound.ORB_PICKUP, 1.0f, 1.0f);
    }

    @EventHandler
    public void onBedEnter(org.bukkit.event.player.PlayerBedEnterEvent e) { e.setCancelled(true); }

    @EventHandler
    public void onPearlHit(org.bukkit.event.entity.ProjectileHitEvent e) {
        if (!(e.getEntity() instanceof org.bukkit.entity.EnderPearl)) return;
        Object sh = e.getEntity().getShooter();
        if (!(sh instanceof Zombie) || BotManager.of((Zombie) sh) == null) return;
        Zombie z = (Zombie) sh;
        if (z.isDead()) return;
        Location l = e.getEntity().getLocation();
        for (int i = 0; i < 3 && l.getBlock().getType().isSolid(); i++) l.add(0, 1, 0);   // don't land inside a block
        l.setYaw(z.getLocation().getYaw());
        l.setPitch(z.getLocation().getPitch());
        z.getWorld().playSound(z.getLocation(), org.bukkit.Sound.ENDERMAN_TELEPORT, 1.0f, 1.0f);   // where it left
        z.teleport(l);
        l.getWorld().playSound(l, org.bukkit.Sound.ENDERMAN_TELEPORT, 1.0f, 1.0f);                 // where it lands
        z.setFallDistance(0f);
        z.setVelocity(new Vector(0, 0, 0));
    }

    /** Nothing may be built within 5 blocks of a spawn, or 4 of a generator or shop. */
    public static boolean protectedSpot(org.bukkit.block.Block b) {
        if (BlockTrack.has(b)) return false;
        for (Arena.T t : Arena.teams.values()) {               // bed defense stays buildable
            java.util.List<int[]> cells = new java.util.ArrayList<int[]>(t.l1);
            cells.addAll(t.l2);
            for (int[] d : cells)
                if (d[0] == b.getX() && d[1] == b.getY() && d[2] == b.getZ()) return false;
        }
        World w = b.getWorld();
        Location c = b.getLocation().add(0.5, 0.5, 0.5);
        double r2 = 16.0;
        for (String k : TeamLoc.keys()) {
            Location s = TeamLoc.spawn(k, w);
            double dy = c.getY() - s.getY();
            if (Math.hypot(c.getX() - s.getX(), c.getZ() - s.getZ()) <= 5.0 && dy >= -3 && dy <= 6) return true;
            if (TeamLoc.gen(k, w).distanceSquared(c) <= r2) return true;
            if (Arena.upgradeShop(k, w).distanceSquared(c) <= r2) return true;
        }
        for (int[][] gens : new int[][][]{ResourceGens.diamonds(), ResourceGens.emeralds()})
            for (int[] g : gens)
                if (new Location(w, g[0] + 0.5, g[1] + 0.5, g[2] + 0.5).distanceSquared(c) <= r2) return true;
        for (Location s : BlueNavigator.shops.values()) if (s.getWorld() == w && s.distanceSquared(c) <= r2) return true;
        return false;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onProtectedPlace(org.bukkit.event.block.BlockPlaceEvent e) {
        if (e.getPlayer().getGameMode() == GameMode.CREATIVE) return;
        if (protectedSpot(e.getBlockPlaced())) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(ChatColor.RED + "You can't place blocks here!");
        }
    }
}