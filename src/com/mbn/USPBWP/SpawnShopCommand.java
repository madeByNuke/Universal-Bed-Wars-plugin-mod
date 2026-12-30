package com.mbn.USPBWP;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public class SpawnShopCommand implements CommandExecutor {

    private final main plugin;

    public SpawnShopCommand(main plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("Players only.");
            return true;
        }
        Player player = (Player) sender;
        plugin.getShopManager().spawnShopVillager(player.getLocation());
        player.sendMessage("§aShop Villager spawned!");
        return true;
    }
}