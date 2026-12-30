package com.mbn.USPBWP;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.*;

public class ScanCommand implements CommandExecutor {

    static final String[] COLORS = {"white", "orange", "magenta", "light blue", "yellow", "lime",
            "pink", "gray", "light gray", "cyan", "purple", "blue", "brown", "green", "red", "black"};
    private final main plugin;
    private final List<int[]> touched = new ArrayList<int[]>();
    static ScanCommand instance;

    public ScanCommand(main plugin) {
        instance = this;
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) { sender.sendMessage("Players only."); return true; }
        Player p = (Player) sender;
        if (!p.isOp()) { p.sendMessage("Operators only."); return true; }
        String a = args.length > 0 ? args[0].toLowerCase() : "info";

        if (a.equals("rescan")) {
            if (Game.state != Game.State.LOBBY) { p.sendMessage("Only possible in the lobby."); return true; }
            AutoBridge.clearCache();
            BlueNavigator.initGraph(p.getWorld());
            a = "info";
        }
        if (a.equals("arena")) {
            if (Game.state != Game.State.LOBBY) { p.sendMessage("Only possible in the lobby."); return true; }
            if (Arena.scan(p.getWorld())) {
                AutoBridge.clearCache();
                BlueNavigator.initGraph(p.getWorld());
            }
            return true;
        }
        if (a.equals("live")) {
            if (args.length > 1 && args[1].equalsIgnoreCase("off")) { PlacedScan.stop(p); p.sendMessage("Live view off."); }
            else { PlacedScan.start(plugin, p); p.sendMessage("Live view on. /scan live off to stop."); }
            return true;
        }
        if (AutoBridge.viewIslands.isEmpty()) { p.sendMessage("No scan data yet. Use /scan rescan in the lobby."); return true; }

        if (a.equals("info")) info(p);
        else if (a.equals("show")) show(p);
        else if (a.equals("weight")) weight(p);
        else if (a.equals("bridge")) bridges(p, args.length > 1 && args[1].equalsIgnoreCase("all"));
        else if (a.equals("reset")) reset(p);
        else p.sendMessage("/scan [info|show|weight|bridge test|bridge all|reset|rescan]");
        return true;
    }

    private void info(Player p) {
        p.sendMessage("Islands: " + AutoBridge.viewIslands.size() + ", bridges in graph: " + AutoBridge.viewPicked.size()
                + ", candidates: " + AutoBridge.viewAll.size());
        int i = 0;
        for (AutoBridge.Isl is : AutoBridge.viewIslands) {
            p.sendMessage("#" + (i + 1) + " [" + COLORS[i % 16] + "] " + is.zone + " blocks=" + is.count
                    + " x[" + is.minX + ".." + is.maxX + "] z[" + is.minZ + ".." + is.maxZ + "]");
            i++;
        }
        p.sendMessage("Try: /scan show, weight, bridge test, bridge all, reset");
    }

    private void show(Player p) {
        List<int[]> blocks = new ArrayList<int[]>();
        int i = 0;
        for (AutoBridge.Isl is : AutoBridge.viewIslands) {
            for (int k = 0; k < is.n; k += 3) blocks.add(new int[]{is.pts[k], is.pts[k + 1], is.pts[k + 2], i % 16});
            i++;
        }
        p.sendMessage("Painting islands (colours as listed in /scan)...");
        paint(p, blocks);
    }

    private static int thermal(double len, double minLen) {
        double r = len / minLen, d = len - minLen;
        if (d <= 2 || r <= 1.15) return 14;
        if (r <= 1.5) return 1;
        if (r <= 2.2) return 4;
        if (r <= 3.5) return 5;
        return 3;
    }

    private void weight(Player p) {
        List<int[]> blocks = new ArrayList<int[]>();
        for (AutoBridge.Isl is : AutoBridge.viewIslands) {
            for (int k = 0; k < is.n; k += 3) {
                int x = is.pts[k], y = is.pts[k + 1], z = is.pts[k + 2];
                int col = (x - AutoBridge.gx1) * AutoBridge.gsz + (z - AutoBridge.gz1);
                int c = 11;
                if (col >= 0 && col < AutoBridge.gOwn.length && AutoBridge.gOwn[col] == is.id
                        && AutoBridge.gHeat[col] != Double.MAX_VALUE) c = thermal(AutoBridge.gHeat[col], is.minLen);
                blocks.add(new int[]{x, y, z, c});
            }
        }
        p.sendMessage("Thermal: red=closest, orange, yellow, lime, light blue=far, blue=nothing facing");
        paint(p, blocks);
    }

    private void bridges(Player p, boolean all) {
        List<int[]> blocks = new ArrayList<int[]>();
        Map<String, double[]> pairs = new TreeMap<String, double[]>();
        for (AutoBridge.Lnk l : AutoBridge.viewPicked) {
            addBridge(blocks, l, l.diag ? 9 : 2);
            String k = AutoBridge.viewById.get(l.a).zone + " <-> " + AutoBridge.viewById.get(l.b).zone;
            double[] v = pairs.get(k);
            if (v == null) { v = new double[]{0, Double.MAX_VALUE}; pairs.put(k, v); }
            v[0]++;
            if (l.len < v[1]) v[1] = l.len;
        }
        p.sendMessage("Bridges the bots can use: " + AutoBridge.viewPicked.size() + " (magenta = straight, cyan = diagonal)");
        int shown = 0;
        for (Map.Entry<String, double[]> en : pairs.entrySet()) {
            if (shown++ >= 30) break;
            p.sendMessage(en.getKey() + ": " + (int) en.getValue()[0] + " bridges, shortest gap " + Math.round(en.getValue()[1]));
        }
        paint(p, blocks);
    }

    private void addBridge(List<int[]> blocks, AutoBridge.Lnk l, int color) {
        int dx = Integer.signum(l.ex - l.ax), dz = Integer.signum(l.ez - l.az);
        int steps = Math.max(Math.abs(l.ex - l.ax), Math.abs(l.ez - l.az));
        for (int i = 1; i < steps; i++) {
            int y = l.ay + (int) Math.round((l.ey - l.ay) * (double) i / steps);
            blocks.add(new int[]{l.ax + dx * i, y, l.az + dz * i, color});
        }
    }

    void reset(Player p) {
        List<int[]> blocks = new ArrayList<int[]>();
        for (int[] t : touched) blocks.add(new int[]{t[0], t[1], t[2], -1});
        touched.clear();
        p.sendMessage("Restoring blocks...");
        paint(p, blocks);
    }

    @SuppressWarnings("deprecation")
    void paint(final Player p, final List<int[]> list) {
        final World w = AutoBridge.viewWorld;
        for (int[] b : list) if (b[3] >= 0) touched.add(new int[]{b[0], b[1], b[2]});
        new BukkitRunnable() {
            int i = 0;
            public void run() {
                int budget = 4000;
                while (budget-- > 0 && i < list.size()) {
                    int[] b = list.get(i++);
                    Location loc = new Location(w, b[0], b[1], b[2]);
                    if (b[3] >= 0) p.sendBlockChange(loc, Material.WOOL, (byte) b[3]);
                    else {
                        Block bl = w.getBlockAt(b[0], b[1], b[2]);
                        p.sendBlockChange(loc, bl.getType(), bl.getData());
                    }
                }
                if (i >= list.size()) { cancel(); p.sendMessage("Done."); }
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }
}