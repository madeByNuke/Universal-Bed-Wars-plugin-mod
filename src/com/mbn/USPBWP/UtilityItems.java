package com.mbn.USPBWP;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerEggThrowEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.scheduler.BukkitRunnable;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import java.util.UUID;

/** Bed Bug, Dream Defender, Bridge Egg, Sponge and Player Tracker. */
public class UtilityItems implements Listener {
    private static final String META = "bw_summon";
    private static final int BRIDGE_WIDTH_SIDES = 1;          // 1 = three blocks wide, 0 = one block wide
    private static main plugin;

    public static void init(main p) {
        plugin = p;
        new BukkitRunnable() {
            @Override public void run() { tracker(); }
        }.runTaskTimer(p, 10L, 10L);
    }

    // ------------------------------------------------------------------ helpers
    public static String summonTeam(Entity e) {
        for (MetadataValue v : e.getMetadata(META)) if (v.getOwningPlugin() == plugin) return v.asString();
        return null;
    }

    private static String sideOf(Entity e) {
        String s = summonTeam(e);
        if (s != null) return s;
        if (e instanceof Player) { BotTeam t = Game.teamOf((Player) e); return t == null ? null : t.key; }
        return BotManager.teamKey(e);
    }

    private static void tag(Entity e, String team) { e.setMetadata(META, new FixedMetadataValue(plugin, team)); }

    private static final String OWNER = "bw_owner", LABEL = "bw_label";

    /** Remembers who summoned it ("Player 1's Iron Golem"), for names and kill credit. */
    private static void tagOwner(Entity s, BotTeam bt, Entity owner, String what) {
        TeamBot ob = BotManager.of(owner);
        String on = owner instanceof Player ? ((Player) owner).getName() : ob != null ? ob.label() : bt.display;
        s.setMetadata(OWNER, new FixedMetadataValue(plugin, ob != null ? "b:" + ob.id : "p:" + owner.getUniqueId()));
        s.setMetadata(LABEL, new FixedMetadataValue(plugin, bt.chat + on + "'s " + what));
    }

    public static String summonLabel(Entity e) {
        for (MetadataValue v : e.getMetadata(LABEL)) if (v.getOwningPlugin() == plugin) return v.asString();
        return null;
    }

    /** The player or bot that summoned this entity, or null. */
    public static Entity summonOwner(Entity e) {
        for (MetadataValue v : e.getMetadata(OWNER)) {
            if (v.getOwningPlugin() != plugin) continue;
            String s = v.asString();
            if (s.startsWith("p:")) return Bukkit.getPlayer(UUID.fromString(s.substring(2)));
            TeamBot tb = BotManager.get(s.substring(2));
            return tb == null ? null : tb.bot();
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static void takeOne(Player p) {
        ItemStack h = p.getItemInHand();
        if (h == null) return;
        if (h.getAmount() > 1) h.setAmount(h.getAmount() - 1); else p.setItemInHand(null);
        p.updateInventory();
    }

    /** Targets the closest enemy within range, or clears the target. */
    private static boolean retarget(Creature c, String team, double range) {
        LivingEntity best = null;
        double bd = range * range;
        for (Entity en : c.getNearbyEntities(range, range, range)) {
            if (!(en instanceof LivingEntity)) continue;
            String s = sideOf(en);
            if (s == null || s.equals(team)) continue;
            if (en instanceof Player && ((Player) en).getGameMode() != GameMode.SURVIVAL) continue;
            double d = en.getLocation().distanceSquared(c.getLocation());
            if (d < bd) { bd = d; best = (LivingEntity) en; }
        }
        c.setTarget(best);
        return best != null;
    }

    // ------------------------------------------------------------------ Bridge Egg
    @EventHandler
    public void onEggLaunch(ProjectileLaunchEvent e) {
        if (!(e.getEntity() instanceof Egg)) return;
        final Egg egg = (Egg) e.getEntity();
        if (!(egg.getShooter() instanceof Player)) return;
        final BotTeam bt = Game.teamOf((Player) egg.getShooter());
        if (bt == null) return;
        new BukkitRunnable() {
            int t = 0;
            Location last = egg.getLocation();
            @Override public void run() {
                if (!egg.isValid() || egg.isDead() || ++t > 60) { egg.remove(); cancel(); return; }   // 3 seconds, or it hit something
                Location now = egg.getLocation();
                lay(last, now, bt);
                if (t % 2 == 0) now.getWorld().playSound(now, Sound.CHICKEN_EGG_POP, 1f, 1f);
                last = now;
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    @EventHandler
    public void onEggThrow(PlayerEggThrowEvent e) { e.setHatching(false); }

    private static void lay(Location from, Location to, BotTeam bt) {
        double dx = to.getX() - from.getX(), dz = to.getZ() - from.getZ();
        double len = Math.sqrt(dx * dx + dz * dz + Math.pow(to.getY() - from.getY(), 2));
        int steps = (int) (len / 0.5) + 1;
        int sx = Math.abs(dx) > Math.abs(dz) ? 0 : 1, sz = sx == 0 ? 1 : 0;       // sideways direction
        for (int i = 0; i <= steps; i++) {
            double f = steps == 0 ? 1 : (double) i / steps;
            int x = (int) Math.floor(from.getX() + (to.getX() - from.getX()) * f);
            int y = (int) Math.floor(from.getY() + (to.getY() - from.getY()) * f) - 2;   // under the egg, never in its way
            int z = (int) Math.floor(from.getZ() + (to.getZ() - from.getZ()) * f);
            for (int s = -BRIDGE_WIDTH_SIDES; s <= BRIDGE_WIDTH_SIDES; s++)
                put(to.getWorld().getBlockAt(x + sx * s, y, z + sz * s), bt);
        }
    }

    @SuppressWarnings("deprecation")
    private static void put(Block b, BotTeam bt) {
        if (b.getType() != Material.AIR || main.protectedSpot(b)) return;
        b.setTypeIdAndData(35, bt.wool, false);
        BlockTrack.add(b);
    }

    // ------------------------------------------------------------------ Bed Bug
    @EventHandler
    public void onSnowball(ProjectileHitEvent e) {
        if (!(e.getEntity() instanceof Snowball)) return;
        Snowball sb = (Snowball) e.getEntity();
        if (!(sb.getShooter() instanceof Player) || Game.state != Game.State.PLAYING) return;
        final BotTeam bt = Game.teamOf((Player) sb.getShooter());
        if (bt == null) return;
        summonBugs(sb.getLocation(), bt, (Player) sb.getShooter());
    }

    // ------------------------------------------------------------------ Dream Defender
    @EventHandler
    public void onGolemEgg(PlayerInteractEvent e) {
        ItemStack it = e.getItem();
        if (it == null || it.getType() != Material.MONSTER_EGG || !it.hasItemMeta()
                || !String.valueOf(it.getItemMeta().getDisplayName()).contains("Dream Defender")) return;
        e.setCancelled(true);
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        final BotTeam bt = Game.teamOf(p);
        if (bt == null || Game.state != Game.State.PLAYING) return;
        Location l = e.getAction() == Action.RIGHT_CLICK_BLOCK
                ? e.getClickedBlock().getRelative(e.getBlockFace()).getLocation().add(0.5, 0, 0.5) : p.getLocation();
        takeOne(p);
        summonGolem(l, bt, p);
    }

    public static void summonBugs(Location l, final BotTeam bt, Entity owner) {
        final List<Silverfish> bugs = new ArrayList<Silverfish>();
        Silverfish s = l.getWorld().spawn(l.clone().add(0, 0.3, 0), Silverfish.class);
        tag(s, bt.key);
        tagOwner(s, bt, owner, "Silverfish");
        s.setCustomNameVisible(true);
        bugs.add(s);
        new BukkitRunnable() {
            int sec = 15;
            @Override public void run() {
                if (sec <= 0 || Game.state != Game.State.PLAYING) { for (Silverfish s : bugs) s.remove(); cancel(); return; }
                for (Silverfish s : bugs) {
                    if (!s.isValid()) continue;
                    s.setCustomName(summonLabel(s) + " §7[" + sec + "s]");
                    retarget(s, bt.key, 15.0);
                }
                sec--;
            }
        }.runTaskTimer(plugin, 0L, 20L);
    }

    public static void summonGolem(Location l, final BotTeam bt, Entity owner) {
        final IronGolem g = l.getWorld().spawn(l, IronGolem.class);
        g.setPlayerCreated(true);
        g.setCustomNameVisible(true);
        tag(g, bt.key);
        tagOwner(g, bt, owner, "Iron Golem");
        final Location home = l.clone();
        new BukkitRunnable() {
            int ticks = 0;
            @Override public void run() {
                if (!g.isValid() || ticks > 240 * 20 || Game.state != Game.State.PLAYING) { g.remove(); cancel(); return; }
                if (ticks % 20 == 0) {
                    int left = 240 - ticks / 20;
                    g.setCustomName(summonLabel(g) + " §7[" + (left / 60) + ":" + (left % 60 < 10 ? "0" : "") + (left % 60) + "]");
                }
                ticks += 5;
                if (!retarget(g, bt.key, 15.0) && g.getLocation().distanceSquared(home) > 9.0)
                    ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftCreature) g).getHandle().getNavigation()
                            .a(home.getX(), home.getY(), home.getZ(), 1.0D);
            }
        }.runTaskTimer(plugin, 5L, 5L);
    }

    /** Summons never attack their own team (including its bots), or anything that isn't a player/bot/summon. */
    @EventHandler
    public void onSummonTarget(EntityTargetEvent e) {
        if (e.getTarget() == null) return;
        String mine = summonTeam(e.getEntity());
        if (mine == null) return;
        String ts = sideOf(e.getTarget());
        if (ts == null || ts.equals(mine)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onSummonDamage(EntityDamageByEntityEvent e) {
        Entity a = e.getDamager();
        if (a instanceof Projectile && ((Projectile) a).getShooter() instanceof Entity) a = (Entity) ((Projectile) a).getShooter();
        String sa = sideOf(a), sv = sideOf(e.getEntity());
        if (sa != null && sa.equals(sv) && !a.equals(e.getEntity())) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ Sponge
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSponge(BlockPlaceEvent e) {
        if (e.getBlockPlaced().getType() != Material.SPONGE) return;
        final Block b = e.getBlockPlaced();
        new BukkitRunnable() {
            int n = 0;
            @Override public void run() {
                if (b.getType() != Material.SPONGE) { cancel(); return; }       // broken early
                if (n++ >= 12) { b.setType(Material.AIR); cancel(); return; }   // 3 seconds
                puff(b);
            }
        }.runTaskTimer(plugin, 0L, 5L);
    }

    /** Mob-death smoke puffs spread about 2 blocks around the block. */
    private static void puff(Block b) {
        Location c = b.getLocation().add(0.5, 0.5, 0.5);
        net.minecraft.server.v1_8_R3.PacketPlayOutWorldParticles pk = new net.minecraft.server.v1_8_R3.PacketPlayOutWorldParticles(
                net.minecraft.server.v1_8_R3.EnumParticle.EXPLOSION_NORMAL, true,
                (float) c.getX(), (float) c.getY(), (float) c.getZ(), 1.0f, 1.0f, 1.0f, 0.02f, 25);
        for (Player p : c.getWorld().getPlayers())
            if (p.getLocation().distanceSquared(c) < 4096.0)
                ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer) p).getHandle().playerConnection.sendPacket(pk);
    }

    private static boolean botsAlive() {
        for (TeamBot tb : BotManager.all()) if (tb.bot() != null) return true;
        return false;
    }

    /** 30s after a player places water, a sponge replaces its source block for 3 seconds (only if bots are playing). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWater(PlayerBucketEmptyEvent e) {
        if (e.getBucket() != Material.WATER_BUCKET || !botsAlive()) return;
        final Block src = e.getBlockClicked().getRelative(e.getBlockFace());
        Bukkit.getScheduler().runTaskLater(plugin, new Runnable() {
            @Override public void run() {
                Material m = src.getType();
                if (Game.state != Game.State.PLAYING || !botsAlive() || (m != Material.WATER && m != Material.STATIONARY_WATER)) return;
                src.setType(Material.SPONGE);
                puff(src);
                Bukkit.getScheduler().runTaskLater(plugin, new Runnable() {
                    @Override public void run() { if (src.getType() == Material.SPONGE) src.setType(Material.AIR); }
                }, 60L);
            }
        }, 600L);
    }

    // ------------------------------------------------------------------ Player Tracker
    private static boolean isTracker(ItemStack s) {
        return s != null && s.getType() == Material.COMPASS && s.hasItemMeta() && s.getItemMeta().hasDisplayName()
                && s.getItemMeta().getDisplayName().contains("Player Tracker");
    }

    @SuppressWarnings("deprecation")
    private static void tracker() {
        if (Game.state != Game.State.PLAYING) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            BotTeam mine = Game.teamOf(p);
            if (mine == null || p.isDead()) continue;
            boolean has = false;
            for (ItemStack s : p.getInventory().getContents()) if (isTracker(s)) { has = true; break; }
            if (!has) continue;
            Location me = p.getLocation(), bl = null;
            double best = Double.MAX_VALUE;
            String name = null;
            for (Player q : p.getWorld().getPlayers()) {
                BotTeam qt = Game.teamOf(q);
                if (qt == null || qt == mine || q.isDead() || q.getGameMode() != GameMode.SURVIVAL) continue;
                double d = q.getLocation().distanceSquared(me);
                if (d < best) { best = d; bl = q.getLocation(); name = qt.chat + q.getName(); }
            }
            for (TeamBot tb : BotManager.all()) {
                Zombie z = tb.bot();
                if (z == null || z.isDead() || tb.team == mine || z.getWorld() != me.getWorld()) continue;
                double d = z.getLocation().distanceSquared(me);
                if (d < best) { best = d; bl = z.getLocation(); name = tb.team.chat + tb.label(); }
            }
            boolean holding = isTracker(p.getItemInHand());
            if (bl == null) { if (holding) actionBar(p, "§cNo opponents found"); continue; }
            p.setCompassTarget(bl);
            if (holding) actionBar(p, name + " §7- §f" + (int) Math.round(Math.sqrt(best)) + " blocks");
        }
    }

    private static void actionBar(Player p, String msg) {
        net.minecraft.server.v1_8_R3.IChatBaseComponent c =
                net.minecraft.server.v1_8_R3.IChatBaseComponent.ChatSerializer.a("{\"text\":\"" + msg + "\"}");
        ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer) p).getHandle().playerConnection
                .sendPacket(new net.minecraft.server.v1_8_R3.PacketPlayOutChat(c, (byte) 2));
    }
}