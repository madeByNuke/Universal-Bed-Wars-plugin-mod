package com.mbn.USPBWP;

import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.*;

public class DetectCommand implements CommandExecutor {

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    private static int heat(double r) {
        if (r >= 0.80) return 14;   // red
        if (r >= 0.55) return 1;    // orange
        if (r >= 0.30) return 4;    // yellow
        if (r >= 0.12) return 5;    // lime
        return 3;                   // light blue
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) { sender.sendMessage("Players only."); return true; }
        Player p = (Player) sender;
        if (!p.isOp()) { p.sendMessage("Operators only."); return true; }
        if (args.length >= 1 && args[0].equalsIgnoreCase("reset")) { ScanCommand.instance.reset(p); return true; }
        if (args.length < 1 || !args[0].equalsIgnoreCase("flat")) { p.sendMessage("/detect flat areas | /detect reset"); return true; }
        if (AutoBridge.viewIslands.isEmpty() || AutoBridge.viewWorld == null) {
            p.sendMessage("No scan data yet. Use /scan rescan in the lobby.");
            return true;
        }
        flat(p);
        return true;
    }

    private void flat(Player p) {
        World w = AutoBridge.viewWorld;
        List<int[]> blocks = new ArrayList<int[]>();
        int[] dx = {1, -1, 0, 0}, dz = {0, 0, 1, -1};
        p.sendMessage("Flat areas: red = biggest flat area of the island, orange, yellow, lime, light blue = tiny patch, blue = not flat");

        for (AutoBridge.Isl is : AutoBridge.viewIslands) {
            // standable cells: solid surface block with two free blocks above it
            int cap = is.n / 3;
            int[] cx = new int[cap], cy = new int[cap], cz = new int[cap];
            HashMap<Long, Integer> idx = new HashMap<Long, Integer>();
            int m = 0;
            for (int k = 0; k < is.n; k += 3) {
                int x = is.pts[k], y = is.pts[k + 1], z = is.pts[k + 2];
                if (!w.getBlockAt(x, y + 1, z).getType().isSolid() && !w.getBlockAt(x, y + 2, z).getType().isSolid()) {
                    cx[m] = x; cy[m] = y; cz[m] = z;
                    idx.put(key(x, y, z), m);
                    m++;
                }
            }

            // flat patches = connected standable cells at the same height
            int[] patch = new int[m];
            Arrays.fill(patch, -1);
            List<Integer> sizes = new ArrayList<Integer>(), levels = new ArrayList<Integer>();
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
                        Integer nb = idx.get(key(cx[c] + dx[d], cy[c], cz[c] + dz[d]));
                        if (nb != null && patch[nb] < 0) { patch[nb] = id; queue.add(nb); }
                    }
                }
                sizes.add(size);
                levels.add(cy[i]);
            }

            int best = -1, max = 0;
            for (int i = 0; i < sizes.size(); i++) if (sizes.get(i) > max) { max = sizes.get(i); best = i; }

            for (int k = 0; k < is.n; k += 3) {
                int x = is.pts[k], y = is.pts[k + 1], z = is.pts[k + 2];
                Integer ci = idx.get(key(x, y, z));
                int color = 11;                                              // blue: not flat
                if (ci != null && max > 0) color = heat(sizes.get(patch[ci]) / (double) max);
                blocks.add(new int[]{x, y, z, color});
            }

            if (best >= 0)
                p.sendMessage(is.zone + ": biggest flat area " + max + " blocks at y=" + levels.get(best)
                        + " (" + Math.round(100.0 * max / m) + "% of its flat ground, " + sizes.size() + " patches)");
            else
                p.sendMessage(is.zone + ": no flat ground found");
        }
        ScanCommand.instance.paint(p, blocks);
    }
}