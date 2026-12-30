package com.mbn.USPBWP;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import java.util.*;

public class Traps {
    /** every 10 ticks (called by TeamUpgrades) */
    public static void tick() {
        if (Game.state != Game.State.PLAYING) return;
        for (BotTeam bt : BotTeam.values()) {
            TeamUpgrades.State s = TeamUpgrades.get(bt.key);
            if (!s.blind && !s.fatigue) continue;
            Location bed = BlueNavigator.beds.get(bt.key);   // stays armed even after the bed is destroyed
            if (bed == null) continue;
            List<LivingEntity> hit = opponents(bt.key, bed);
            if (hit.isEmpty()) continue;
            if (s.blind) { s.blind = false; fire(bt, hit, false); }
            else { s.fatigue = false; fire(bt, hit, true); }
        }
    }

    private static List<LivingEntity> opponents(String team, Location bed) {
        List<LivingEntity> out = new ArrayList<LivingEntity>();
        for (Player p : bed.getWorld().getPlayers()) {
            BotTeam pt = Game.teamOf(p);
            if (pt == null || pt.key.equals(team) || p.isDead() || p.getGameMode() != GameMode.SURVIVAL) continue;
            if (MagicMilk.active(p)) continue;   // magic milk: invisible to traps
            if (p.getLocation().distanceSquared(bed) <= 100.0) out.add(p);
        }
        for (TeamBot tb : BotManager.all()) {
            Zombie z = tb.bot();
            if (z == null || z.isDead() || tb.key.equals(team) || z.getWorld() != bed.getWorld()) continue;
            if (z.getLocation().distanceSquared(bed) <= 100.0) out.add(z);
        }
        return out;
    }

    private static void fire(BotTeam owner, List<LivingEntity> hit, boolean fatigue) {
        for (LivingEntity v : hit) {
            if (fatigue) {
                v.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_DIGGING, 200, 1), true);
                TeamBot tb = BotManager.of(v);
                if (tb != null) tb.fatigueUntil = System.currentTimeMillis() + 10000L;   // bots mine +3s per block
            } else {
                v.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 200, 0), true);
                v.addPotionEffect(new PotionEffect(PotionEffectType.SLOW, 200, 1), true);
            }
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (Game.teamOf(p) != owner) continue;
            Game.title(p, ChatColor.RED + "Trap Triggered",
                    ChatColor.WHITE + (fatigue ? "Your miner-fatigue trap has been set off!" : "Your blindness trap has been set off!"), 5, 50, 10);
            p.playSound(p.getLocation(), Sound.ENDERMAN_TELEPORT, 1.0f, 1.0f);
        }
    }
}