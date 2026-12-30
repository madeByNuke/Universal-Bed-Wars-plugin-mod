package com.mbn.USPBWP;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

import java.util.HashSet;
import java.util.Set;

/** Remembers which blocks were placed during the match. Everything else (the arena) is unbreakable. */
public class BlockTrack {
    private static final Set<Long> placed = new HashSet<Long>();

    private static long k(Block b) {
        return ((long) (b.getX() & 0x3FFFFFF) << 38) | ((long) (b.getZ() & 0x3FFFFFF) << 12) | (b.getY() & 0xFFF);
    }

    /** Every bot placement calls this. A block put down inside a protected zone is removed again. */
    public static void add(Block b) {
        if (!placed.contains(k(b)) && main.protectedSpot(b)) { b.setType(Material.AIR); return; }
        placed.add(k(b));
    }
    public static boolean has(Block b) { return placed.contains(k(b)); }
    public static void clear() { placed.clear(); }
    /** Removes the block without dropping anything (explosion damage). */
    public static void erase(Block b) { placed.remove(k(b)); b.setType(Material.AIR); }
    public static long key(int x, int y, int z) { return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF); }
    public static long[] snapshot() { long[] a = new long[placed.size()]; int i = 0; for (Long l : placed) a[i++] = l; return a; }
    public static int kx(long k) { return (int) (k >> 38); }
    public static int kz(long k) { return ((int) ((k >> 12) & 0x3FFFFFF) << 6) >> 6; }
    public static int ky(long k) { return (int) (k & 0xFFF); }
    public static boolean has(int x, int y, int z) {
        return placed.contains(((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF));
    }

    private static final java.util.Set<Material> SAFE = java.util.EnumSet.of(Material.WOOL, Material.WOOD, Material.ENDER_STONE,
            Material.GLASS, Material.STAINED_GLASS, Material.STAINED_CLAY, Material.OBSIDIAN, Material.LADDER, Material.SPONGE);

    /** Removes the block and drops it as an item (anyone can pick it up). */
    @SuppressWarnings("deprecation")
    public static void breakAndDrop(Block b) {
        if (!SAFE.contains(b.getType())) return;      // only blocks players/bots can place are ever breakable
        Material m = b.getType();
        byte d = b.getData();
        placed.remove(k(b));
        b.setType(Material.AIR);
        if (m == Material.GLASS || m == Material.STAINED_GLASS || m == Material.SPONGE) return;   // these never drop
        boolean coloured = m == Material.WOOL || m == Material.WOOD
                || m == Material.STAINED_GLASS || m == Material.STAINED_CLAY;
        b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.3, 0.5),
                new ItemStack(m, 1, coloured ? (short) d : (short) 0));
    }
}