package com.mbn.USPBWP;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.ChatColor;
import org.bukkit.entity.ArmorStand;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.plugin.Plugin;

public class Holo {
    public static ArmorStand spawn(Plugin pl, Location l, String text, String tag) {
        ArmorStand s = (ArmorStand) l.getWorld().spawn(l, ArmorStand.class);
        s.setVisible(false);
        s.setGravity(false);
        s.setMarker(true);
        s.setCustomName(text);
        s.setCustomNameVisible(true);
        s.setMetadata("bw_holo", new FixedMetadataValue(pl, tag));
        return s;
    }

    /** Removes holograms of this tag (also old ones left after a restart, found by their text). */
    public static void removeAll(World w, String tag, String... words) {
        if (w == null) return;
        for (ArmorStand a : w.getEntitiesByClass(ArmorStand.class)) {
            boolean mine = a.hasMetadata("bw_holo") && tag.equals(a.getMetadata("bw_holo").get(0).asString());
            String n = a.getCustomName() == null ? "" : ChatColor.stripColor(a.getCustomName());
            boolean old = false;
            for (String k : words) if (n.contains(k)) old = true;
            if (mine || old) a.remove();
        }
    }
}