package com.mbn.USPBWP;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.World;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

public class ShopManager implements Listener {

    /** Puts item in the slot of the first old item found (replacing it), else adds it. */
    private void giveReplacing(Player p, ItemStack item, Material... old) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s == null) continue;
            for (Material m : old) if (s.getType() == m) { inv.setItem(i, item); return; }
        }
        inv.addItem(item);
    }

    private final JavaPlugin plugin;
    public static final String SHOP_METADATA = "bedwars_shop";

    // Inventory Titles
    public static final String TITLE_QUICK_BUY = "§8Quick Buy";
    public static final String TITLE_BLOCKS = "§8Blocks";
    public static final String TITLE_WEAPONS = "§8Weapons";
    public static final String TITLE_ARMOR = "§8Armor";
    public static final String TITLE_TOOLS = "§8Tools";
    public static final String TITLE_ARCHERY = "§8Archery";
    public static final String TITLE_POTIONS = "§8Potions";
    public static final String TITLE_UTILITY = "§8Utility";
    public static final String TITLE_MISC = "§8Miscellaneous";

    // Store players' custom quick buy layouts (UUID -> Array of 28 ItemStacks)
    private final HashMap<UUID, ItemStack[]> quickBuyLayouts = new HashMap<>();
    private final HashMap<String, ShopItem> shopItems = new HashMap<>();

    // Center layouts
    private final int[] QUICK_BUY_SLOTS = {
            19, 20, 21, 22, 23, 24, 25,
            28, 29, 30, 31, 32, 33, 34,
            37, 38, 39, 40, 41, 42, 43,
            46, 47, 48, 49, 50, 51, 52
    };

    private final int[] CATEGORY_SLOTS = {
            10, 11, 12, 13, 14, 15, 16,
            19, 20, 21, 22, 23, 24, 25,
            28, 29, 30, 31, 32, 33, 34,
            37, 38, 39, 40, 41, 42, 43,
            46, 47, 48, 49, 50, 51, 52
    };

    public ShopManager(JavaPlugin plugin) {
        this.plugin = plugin;
        registerItems();
        loadLayouts();
    }

    private java.io.File layoutFile;
    private org.bukkit.configuration.file.YamlConfiguration layoutCfg;

    private void loadLayouts() {
        plugin.getDataFolder().mkdirs();
        layoutFile = new java.io.File(plugin.getDataFolder(), "quickbuy.yml");
        layoutCfg = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(layoutFile);
        for (String id : layoutCfg.getKeys(false)) {
            try {
                List<String> keys = layoutCfg.getStringList(id);
                ItemStack[] layout = new ItemStack[28];
                for (int i = 0; i < 28 && i < keys.size(); i++) {
                    ShopItem s = keys.get(i) == null || keys.get(i).isEmpty() ? null : shopItems.get(keys.get(i));
                    layout[i] = s == null ? null : s.getDisplayItem();
                }
                quickBuyLayouts.put(UUID.fromString(id), layout);
            } catch (IllegalArgumentException ignored) { }
        }
    }

    private void saveLayout(UUID id) {
        ItemStack[] layout = quickBuyLayouts.get(id);
        if (layout == null || layoutCfg == null) return;
        List<String> keys = new ArrayList<String>();
        for (int i = 0; i < 28; i++) {
            ItemStack it = i < layout.length ? layout[i] : null;
            String k = (it == null || it.getType() == Material.AIR) ? null : keyOf(it);
            keys.add(k == null ? "" : k);
        }
        layoutCfg.set(id.toString(), keys);
        try { layoutCfg.save(layoutFile); } catch (java.io.IOException ex) { plugin.getLogger().warning("Could not save quickbuy.yml: " + ex.getMessage()); }
    }

    private void registerItems() {
        // 1. Blocks
        shopItems.put("wool", new ShopItem("wool", "§aWool (x16)", Material.WOOL, 16, (short) 0, Material.IRON_INGOT, 4, null));
        shopItems.put("planks", new ShopItem("planks", "§aPlanks (x16)", Material.WOOD, 16, (short) 0, Material.GOLD_INGOT, 4, null));
        shopItems.put("endstone", new ShopItem("endstone", "§aEnd Stone (x12)", Material.ENDER_STONE, 12, (short) 0, Material.IRON_INGOT, 24, null));
        shopItems.put("ladders", new ShopItem("ladders", "§aLadders (x16)", Material.LADDER, 16, (short) 0, Material.IRON_INGOT, 4, null));
        shopItems.put("glass", new ShopItem("glass", "§aGlass (x4)", Material.STAINED_GLASS, 4, (short) 0, Material.IRON_INGOT, 12, null));
        shopItems.put("obsidian", new ShopItem("obsidian", "§aObsidian (x4)", Material.OBSIDIAN, 4, (short) 0, Material.EMERALD, 4, null));

        // 2. Weapons
        shopItems.put("stone_sword", new ShopItem("stone_sword", "§aStone Sword", Material.STONE_SWORD, 1, (short) 0, Material.IRON_INGOT, 10, null));
        shopItems.put("iron_sword", new ShopItem("iron_sword", "§aIron Sword", Material.IRON_SWORD, 1, (short) 0, Material.GOLD_INGOT, 7, null));
        shopItems.put("diamond_sword", new ShopItem("diamond_sword", "§aDiamond Sword", Material.DIAMOND_SWORD, 1, (short) 0, Material.EMERALD, 4, null));
        shopItems.put("kb_stick", new ShopItem("kb_stick", "§aKnockback I Stick", Material.STICK, 1, (short) 0, Material.GOLD_INGOT, 10, null));

        // 3. Tools (Only base tools are shown in the shop, upgrades are handled by purchase logic)
        shopItems.put("wood_pickaxe", new ShopItem("wood_pickaxe", "§aWooden Pickaxe", Material.WOOD_PICKAXE, 1, (short) 0, Material.IRON_INGOT, 10, null));
        shopItems.put("wood_axe", new ShopItem("wood_axe", "§aWooden Axe", Material.WOOD_AXE, 1, (short) 0, Material.IRON_INGOT, 10, null));
        shopItems.put("shears", new ShopItem("shears", "§aShears", Material.SHEARS, 1, (short) 0, Material.IRON_INGOT, 20, null));

        // 4. Armor
        shopItems.put("chain_armor", new ShopItem("chain_armor", "§aChainmail Armor", Material.CHAINMAIL_LEGGINGS, 1, (short) 0, Material.IRON_INGOT, 32, null));
        shopItems.put("iron_armor", new ShopItem("iron_armor", "§aIron Armor", Material.IRON_LEGGINGS, 1, (short) 0, Material.GOLD_INGOT, 12, null));
        shopItems.put("diamond_armor", new ShopItem("diamond_armor", "§aDiamond Armor", Material.DIAMOND_LEGGINGS, 1, (short) 0, Material.EMERALD, 6, null));

        // 5. Archery
        shopItems.put("bow", new ShopItem("bow", "§aBow", Material.BOW, 1, (short) 0, Material.GOLD_INGOT, 12, null));
        shopItems.put("bow_power", new ShopItem("bow_power", "§aBow (Power I)", Material.BOW, 1, (short) 0, Material.GOLD_INGOT, 24, null));
        shopItems.put("bow_punch", new ShopItem("bow_punch", "§aBow (Power I, Punch I)", Material.BOW, 1, (short) 0, Material.EMERALD, 6, null));
        shopItems.put("arrows", new ShopItem("arrows", "§aArrows (x8)", Material.ARROW, 8, (short) 0, Material.GOLD_INGOT, 2, null));

        // 6. Potions
        shopItems.put("speed_pot", new ShopItem("speed_pot", "§aSpeed II Potion (0:45)", Material.POTION, 1, (short) 8194, Material.EMERALD, 1, null));
        shopItems.put("jump_pot", new ShopItem("jump_pot", "§aJump Boost IV Potion (0:45)", Material.POTION, 1, (short) 8196, Material.EMERALD, 1, null));
        shopItems.put("magic_milk", new ShopItem("magic_milk", "§fMagic Milk", Material.MILK_BUCKET, 1, (short) 0, Material.GOLD_INGOT, 4, null));
        shopItems.put("tnt", new ShopItem("tnt", "§cTNT", Material.TNT, 1, (short) 0, Material.GOLD_INGOT, 4, null));
        // 7. Utility
        shopItems.put("golden_apple", new ShopItem("golden_apple", "§6Golden Apple", Material.GOLDEN_APPLE, 1, (short) 0, Material.GOLD_INGOT, 3, null));
        shopItems.put("fireball", new ShopItem("fireball", "§aFireball", Material.FIREBALL, 1, (short) 0, Material.IRON_INGOT, 40, null));
        shopItems.put("water_bucket", new ShopItem("water_bucket", "§aWater Bucket", Material.WATER_BUCKET, 1, (short) 0, Material.GOLD_INGOT, 3, null));
        shopItems.put("ender_pearl", new ShopItem("ender_pearl", "§aEnder Pearl", Material.ENDER_PEARL, 1, (short) 0, Material.EMERALD, 4, null));
        shopItems.put("bedbug", new ShopItem("bedbug", "§aBed Bug", Material.SNOW_BALL, 1, (short) 0, Material.IRON_INGOT, 24, null));
        shopItems.put("dream_defender", new ShopItem("dream_defender", "§aDream Defender", Material.MONSTER_EGG, 1, (short) 99, Material.IRON_INGOT, 120, null));
        shopItems.put("bridge_egg", new ShopItem("bridge_egg", "§aBridge Egg", Material.EGG, 1, (short) 0, Material.EMERALD, 1, null));
        shopItems.put("sponge", new ShopItem("sponge", "§aSponge", Material.SPONGE, 4, (short) 0, Material.GOLD_INGOT, 2, null));
        shopItems.put("tracker", new ShopItem("tracker", "§aPlayer Tracker", Material.COMPASS, 1, (short) 0, Material.EMERALD, 1, null));
    }

    public void spawnShopVillager(Location location) {
        Villager villager = location.getWorld().spawn(location, Villager.class);
        villager.setMetadata(SHOP_METADATA, new FixedMetadataValue(plugin, true));
        villager.setCustomNameVisible(false);
        Holo.spawn(plugin, location.clone().add(0, 1.95, 0), "§e§lITEM SHOP", "shop");

        try {
            net.minecraft.server.v1_8_R3.Entity nmsVillager = ((org.bukkit.craftbukkit.v1_8_R3.entity.CraftVillager) villager).getHandle();
            net.minecraft.server.v1_8_R3.NBTTagCompound tag = new net.minecraft.server.v1_8_R3.NBTTagCompound();
            nmsVillager.c(tag);
            tag.setInt("NoAI", 1);
            nmsVillager.f(tag);
        } catch (Exception e) { e.printStackTrace(); }

        villager.setProfession(Villager.Profession.BLACKSMITH);
        villager.setRemoveWhenFarAway(false);
        shops.add(villager);
        villager.setMetadata("shop_yaw", new FixedMetadataValue(plugin, location.getYaw()));
    }

    public void openQuickBuy(Player player) {
        Inventory inv = Bukkit.createInventory(null, 54, TITLE_QUICK_BUY);

        // Add Top Row Filters
        addFilterButtons(inv);

        if (!quickBuyLayouts.containsKey(player.getUniqueId())) {
            ItemStack[] defaultLayout = new ItemStack[28];
            defaultLayout[0] = shopItems.get("wool").getDisplayItem();
            defaultLayout[1] = shopItems.get("planks").getDisplayItem();
            defaultLayout[2] = shopItems.get("endstone").getDisplayItem();
            defaultLayout[3] = shopItems.get("stone_sword").getDisplayItem();
            defaultLayout[4] = shopItems.get("iron_sword").getDisplayItem();
            defaultLayout[5] = shopItems.get("diamond_sword").getDisplayItem();
            defaultLayout[6] = shopItems.get("iron_armor").getDisplayItem();
            defaultLayout[7] = shopItems.get("diamond_armor").getDisplayItem();
            defaultLayout[8] = shopItems.get("fireball").getDisplayItem();
            defaultLayout[9] = shopItems.get("magic_milk").getDisplayItem();
            defaultLayout[10] = shopItems.get("shears").getDisplayItem();
            defaultLayout[11] = shopItems.get("ender_pearl").getDisplayItem();
            defaultLayout[12] = shopItems.get("water_bucket").getDisplayItem();
            defaultLayout[13] = shopItems.get("bow").getDisplayItem();
            defaultLayout[14] = shopItems.get("speed_pot").getDisplayItem();
            defaultLayout[15] = shopItems.get("jump_pot").getDisplayItem();
            defaultLayout[16] = shopItems.get("wood_pickaxe").getDisplayItem();
            defaultLayout[17] = shopItems.get("wood_axe").getDisplayItem();
            defaultLayout[18] = shopItems.get("golden_apple").getDisplayItem();
            quickBuyLayouts.put(player.getUniqueId(), defaultLayout);
            defaultLayout[19] = shopItems.get("tnt").getDisplayItem();
            saveLayout(player.getUniqueId());
        }

        ItemStack[] layout = quickBuyLayouts.get(player.getUniqueId());
        for (int i = 0; i < QUICK_BUY_SLOTS.length; i++) {
            if (i < layout.length) {
                inv.setItem(QUICK_BUY_SLOTS[i], layout[i]);
            }
        }
        refresh(player, inv, true);
        player.openInventory(inv);
    }

    private void openCategory(Player player, String title, String[] itemKeys) {
        Inventory inv = Bukkit.createInventory(null, 54, title);

        addFilterButtons(inv);

        int index = 0;
        for (String key : itemKeys) {
            if (index >= CATEGORY_SLOTS.length) break;
            ShopItem item = shopItems.get(key);
            if (item != null) {
                inv.setItem(CATEGORY_SLOTS[index], item.getDisplayItem());
                index++;
            }
        }
        refresh(player, inv, false);
        player.openInventory(inv);
    }

    private void addFilterButtons(Inventory inv) {
        inv.setItem(0, createNavItem(Material.NETHER_STAR, "§aQuick Buy", "§7Return to Quick Buy"));
        inv.setItem(1, createNavItem(Material.STAINED_CLAY, "§eBlocks", "§7Click to view blocks"));
        inv.setItem(2, createNavItem(Material.GOLD_SWORD, "§eWeapons", "§7Click to view weapons"));
        inv.setItem(3, createNavItem(Material.CHAINMAIL_CHESTPLATE, "§eArmor", "§7Click to view armor"));
        inv.setItem(4, createNavItem(Material.IRON_PICKAXE, "§eTools", "§7Click to view tools"));
        inv.setItem(5, createNavItem(Material.BOW, "§eArchery", "§7Click to view archery"));
        inv.setItem(6, createNavItem(Material.POTION, "§ePotions", "§7Click to view potions"));
        inv.setItem(7, createNavItem(Material.TNT, "§eMiscellaneous", "§7Click to view miscellaneous"));
    }

    @EventHandler
    public void onInteractVillager(PlayerInteractEntityEvent event) {
        if (event.getRightClicked() instanceof Villager) {
            Villager villager = (Villager) event.getRightClicked();
            if (villager.hasMetadata(SHOP_METADATA)) {
                event.setCancelled(true);

                // Make the villager look at the player interacting with it
                Location villagerLoc = villager.getLocation();
                Location playerLoc = event.getPlayer().getLocation();
                double dx = playerLoc.getX() - villagerLoc.getX();
                double dz = playerLoc.getZ() - villagerLoc.getZ();
                float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));

                villagerLoc.setYaw(yaw);
                villager.teleport(villagerLoc);

                openShop(event.getPlayer());
            }
        }
    }

    @EventHandler
    public void onVillagerDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Villager && event.getEntity().hasMetadata(SHOP_METADATA)) {
            if (event instanceof org.bukkit.event.entity.EntityDamageByEntityEvent) {
                org.bukkit.event.entity.EntityDamageByEntityEvent damageEvent = (org.bukkit.event.entity.EntityDamageByEntityEvent) event;
                if (damageEvent.getDamager() instanceof Player) {
                    Player player = (Player) damageEvent.getDamager();
                    if (player.getGameMode() == GameMode.CREATIVE) return;
                }
            }
            event.setCancelled(true);
        }
    }

    public void openShop(Player player) {
        openQuickBuy(player);
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        String title = event.getInventory().getName();
        if (!title.startsWith("§8")) return;

        Player player = (Player) event.getWhoClicked();
        int slot = event.getSlot();

        // --- FILTER NAVIGATION CLICKS ---
        if (slot >= 0 && slot <= 7) {
            event.setCancelled(true);
            if (slot == 0) openQuickBuy(player);
            if (slot == 1) openCategory(player, TITLE_BLOCKS, new String[]{"wool", "planks", "endstone", "ladders", "glass"});
            if (slot == 2) openCategory(player, TITLE_WEAPONS, new String[]{"stone_sword", "iron_sword", "diamond_sword", "kb_stick"});
            if (slot == 3) openCategory(player, TITLE_ARMOR, new String[]{"chain_armor", "iron_armor", "diamond_armor"});
            if (slot == 4) openCategory(player, TITLE_TOOLS, new String[]{"wood_pickaxe", "wood_axe", "shears"});
            if (slot == 5) openCategory(player, TITLE_ARCHERY, new String[]{"bow", "bow_power", "bow_punch", "arrows"});
            if (slot == 6) openCategory(player, TITLE_POTIONS, new String[]{"speed_pot", "jump_pot"});
            if (slot == 7) openCategory(player, TITLE_MISC, new String[]{"fireball", "ender_pearl", "golden_apple", "magic_milk", "tnt", "water_bucket", "bedbug", "dream_defender", "bridge_egg", "sponge", "tracker"});
            return;
        }

        // --- QUICK BUY CUSTOMIZATION & PURCHASING ---
        if (title.equals(TITLE_QUICK_BUY)) {
            event.setCancelled(true);

            // Check if clicked slot is one of our designated Quick Buy slots
            int arrayIndex = -1;
            for (int i = 0; i < QUICK_BUY_SLOTS.length; i++) {
                if (QUICK_BUY_SLOTS[i] == slot) {
                    arrayIndex = i;
                    break;
                }
            }

            if (arrayIndex != -1) {
                if (event.isShiftClick()) {
                    // Clear slot
                    quickBuyLayouts.get(player.getUniqueId())[arrayIndex] = null;
                    saveLayout(player.getUniqueId());
                    openQuickBuy(player);
                } else {
                    ItemStack clicked = event.getCurrentItem();
                    if (clicked != null && clicked.getType() != Material.AIR) {
                        purchaseItem(player, clicked);
                        refresh(player, event.getInventory(), true);
                    }
                }
            }
        }
        // --- PURCHASING FROM CATEGORIES & SWAPPING QUICK BUY ---
        else {
            event.setCancelled(true);
            ItemStack clicked = event.getCurrentItem();
            if (clicked == null || clicked.getType() == Material.AIR) return;

            if (event.isShiftClick()) {
                // Add to Quick Buy
                ItemStack[] layout = quickBuyLayouts.get(player.getUniqueId());
                if (layout == null) {
                    layout = new ItemStack[28];
                    quickBuyLayouts.put(player.getUniqueId(), layout);
                }

                for (int i = 0; i < 28; i++) {
                    if (layout[i] == null || layout[i].getType() == Material.AIR) {
                        layout[i] = clicked;
                        saveLayout(player.getUniqueId());
                        player.sendMessage("§aAdded to Quick Buy slot " + (i + 1));
                        openQuickBuy(player);
                        return;
                    }
                }
                player.sendMessage("§cYour Quick Buy is full!");
            } else {
                purchaseItem(player, clicked);
                refresh(player, event.getInventory(), false);
            }
        }
    }

    // --- PURCHASE LOGIC ---
    private void purchaseItem(Player player, ItemStack displayItem) {
        ShopItem itemToBuy = shopItems.get(keyOf(displayItem));
        if (itemToBuy == null) return;

        // --- TOOL UPGRADE LOGIC ---
        if (itemToBuy.key.equals("wood_pickaxe") || itemToBuy.key.equals("wood_axe")) {
            Tier t = nextTier(player, itemToBuy.key.equals("wood_pickaxe"));
            if (t.maxed) { player.sendMessage("§cYou already have the max tier!"); return; }
            if (!player.getInventory().contains(t.cost, t.amount)) {
                player.sendMessage("§cYou can not afford this!");
                player.playSound(player.getLocation(), Sound.VILLAGER_NO, 1f, 1f);
                return;
            }
            player.getInventory().removeItem(new ItemStack(t.cost, t.amount));
            ItemStack upgrade = new ItemStack(t.next);
            upgrade.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.DURABILITY, 1);
            if (t.current != null) giveReplacing(player, upgrade, t.current);
            else player.getInventory().addItem(upgrade);
            player.playSound(player.getLocation(), Sound.NOTE_PLING, 1f, 2f);
            player.sendMessage("§aUpgraded to " + t.next.name().toLowerCase().replace("_", " ") + "!");
            return;
        }

        if (itemToBuy.key.equals("shears") && player.getInventory().contains(Material.SHEARS)) {
            player.sendMessage("§cYou already have shears!");
            return;
        }
        if (itemToBuy.key.equals("tracker") && Game.trackers.contains(player.getUniqueId())) {
            player.sendMessage("§cYou already have a Player Tracker!");
            player.playSound(player.getLocation(), Sound.VILLAGER_NO, 1f, 1f);
            return;
        }
        // --- STANDARD PURCHASES ---
        if (itemToBuy.key.endsWith("_armor")) {
            Material cur = player.getInventory().getLeggings() == null ? Material.AIR : player.getInventory().getLeggings().getType();
            int have = cur == Material.CHAINMAIL_LEGGINGS ? 1 : cur == Material.IRON_LEGGINGS ? 2 : cur == Material.DIAMOND_LEGGINGS ? 3 : 0;
            int want = itemToBuy.key.equals("chain_armor") ? 1 : itemToBuy.key.equals("iron_armor") ? 2 : 3;
            if (have >= want) {
                player.sendMessage(have == want ? "§cYou already bought this armor!" : "§cYou already have better armor!");
                player.playSound(player.getLocation(), Sound.VILLAGER_NO, 1f, 1f);
                return;
            }
        }

        if (!player.getInventory().contains(itemToBuy.costMaterial, itemToBuy.costAmount)) {
            player.sendMessage("§cYou don't have enough " + itemToBuy.costMaterial.toString().toLowerCase().replace("_", " ") + "s!");
            player.playSound(player.getLocation(), Sound.VILLAGER_NO, 1f, 1f);
            return;
        }

        player.getInventory().removeItem(new ItemStack(itemToBuy.costMaterial, itemToBuy.costAmount));

        ItemStack purchased = itemToBuy.getItem();
        String k = itemToBuy.key;
        if (k.equals("chain_armor") || k.equals("iron_armor") || k.equals("diamond_armor")) {
            Material legs = k.equals("chain_armor") ? Material.CHAINMAIL_LEGGINGS : k.equals("iron_armor") ? Material.IRON_LEGGINGS : Material.DIAMOND_LEGGINGS;
            Material boots = k.equals("chain_armor") ? Material.CHAINMAIL_BOOTS : k.equals("iron_armor") ? Material.IRON_BOOTS : Material.DIAMOND_BOOTS;
            player.getInventory().setLeggings(unbreakable(new ItemStack(legs)));
            player.getInventory().setBoots(unbreakable(new ItemStack(boots)));
            Game.noteArmor(player);
        } else {
            if (k.equals("wool") || k.equals("glass")) {
                BotTeam bt = Game.teamOf(player);
                if (bt != null) purchased.setDurability(bt.wool);
            }
            if (k.endsWith("_sword")) giveReplacing(player, purchased, Material.WOOD_SWORD);
            else player.getInventory().addItem(purchased);
        }
        if (k.equals("tracker")) Game.trackers.add(player.getUniqueId());
        player.playSound(player.getLocation(), Sound.NOTE_PLING, 1f, 2f);
        player.sendMessage("§aPurchased " + itemToBuy.displayName + "!");
    }

    private ItemStack unbreakable(ItemStack i) {
        ItemMeta m = i.getItemMeta();
        m.spigot().setUnbreakable(true);
        m.addItemFlags(org.bukkit.inventory.ItemFlag.HIDE_UNBREAKABLE, org.bukkit.inventory.ItemFlag.HIDE_ATTRIBUTES);
        i.setItemMeta(m);
        return i;
    }

    private ItemStack createNavItem(Material mat, String name, String lore) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        meta.setLore(Arrays.asList(lore));
        item.setItemMeta(meta);
        return item;
    }

    private static class Tier { Material current, next, cost; int amount; boolean maxed; }

    private Tier nextTier(Player p, boolean pick) {
        Material[] m = pick
                ? new Material[]{Material.WOOD_PICKAXE, Material.STONE_PICKAXE, Material.IRON_PICKAXE, Material.DIAMOND_PICKAXE}
                : new Material[]{Material.WOOD_AXE, Material.STONE_AXE, Material.IRON_AXE, Material.DIAMOND_AXE};
        int owned = -1;
        for (int i = 0; i < m.length; i++) if (p.getInventory().contains(m[i])) owned = i;
        Tier t = new Tier();
        t.maxed = owned == 3;
        int n = t.maxed ? 3 : owned + 1;
        t.current = owned < 0 ? null : m[owned];
        t.next = m[n];
        t.cost = n < 2 ? Material.IRON_INGOT : Material.GOLD_INGOT;
        t.amount = n < 2 ? 10 : pick ? (n == 2 ? 6 : 8) : (n == 2 ? 4 : 6);
        return t;
    }

    private static String[] describe(String key) {
        if (key.equals("bedbug")) return new String[]{"Spawns silverfish where the snowball", "lands to distract your enemies.", "Lasts 15 seconds."};
        if (key.equals("dream_defender")) return new String[]{"Iron Golem to help defend your", "base. Lasts 4 minutes."};
        if (key.equals("bridge_egg")) return new String[]{"This egg creates a bridge in its trail", "after being thrown."};
        if (key.equals("sponge")) return new String[]{"Great for soaking up water."};
        if (key.equals("tracker")) return new String[]{"Points to the nearest opponent."};
        return null;
    }

    private static String price(Material m, int n) {
        String c = m == Material.GOLD_INGOT ? "§6" : m == Material.DIAMOND ? "§b" : m == Material.EMERALD ? "§a" : "§f";
        String name = m == Material.IRON_INGOT ? "Iron Ingot" : m == Material.GOLD_INGOT ? "Golden Ingot"
                : m == Material.DIAMOND ? "Diamond" : "Emerald";
        return c + n + " " + name + (n == 1 ? "" : "s");
    }

    private String keyOf(ItemStack i) {
        if (i == null || !i.hasItemMeta() || !i.getItemMeta().hasDisplayName()) return null;
        String name = i.getItemMeta().getDisplayName();
        if (!name.startsWith("§a\u25B8 ")) return null;
        if (i.getType().name().endsWith("_PICKAXE")) return "wood_pickaxe";
        if (i.getType().name().endsWith("_AXE")) return "wood_axe";
        for (ShopItem s : shopItems.values())
            if (s.getDisplayItem().getItemMeta().getDisplayName().equals(name)) return s.key;
        return null;
    }

    private ItemStack render(Player p, ShopItem s, boolean quick) {
        ItemStack item = s.getDisplayItem();
        if (s.key.equals("glass")) { BotTeam gt = Game.teamOf(p); if (gt != null) item.setDurability(gt.wool); }
        Material cost = s.costMaterial;
        int amt = s.costAmount;
        boolean maxed = false;
        String title = null;
        if (s.key.equals("wood_pickaxe") || s.key.equals("wood_axe")) {
            boolean pick = s.key.equals("wood_pickaxe");
            Tier t = nextTier(p, pick);
            item.setType(t.next);
            cost = t.cost; amt = t.amount; maxed = t.maxed;
            String w = t.next.name().split("_")[0];
            w = w.equals("WOOD") ? "Wooden" : w.charAt(0) + w.substring(1).toLowerCase();
            title = "§a\u25B8 " + w + (pick ? " Pickaxe" : " Axe") + " §7x1";
        }
        ItemMeta meta = item.getItemMeta();
        if (title != null) meta.setDisplayName(title);
        List<String> lore = new ArrayList<String>();
        String[] desc = describe(s.key);
        if (desc != null) { for (String d : desc) lore.add("§7" + d); lore.add(""); }
        if (s.key.equals("speed_pot")) lore.add("§7 \u25AB Swiftness II 45 sec.");
        if (s.key.equals("jump_pot")) lore.add("§7 \u25AB Jump Boost IV 45 sec.");
        lore.add("");
        lore.add("§7Costs: " + price(cost, amt));
        lore.add("");
        if (s.key.endsWith("_armor")) {
            String a = s.key.startsWith("chain") ? "Chainmail" : s.key.startsWith("iron") ? "Iron" : "Diamond";
            lore.add("§b\u25C6 §f" + a + " Leggings");
            lore.add("§b\u25C6 §f" + a + " Boots");
            lore.add("");
        }
        lore.add(quick ? "§e\u25B8 Sneak click to remove from Quick Buy" : "§e\u25B8 Sneak click to add to Quick Buy");
        lore.add(maxed ? "§c\u25B8 You already have the highest tier"
                : p.getInventory().contains(cost, amt) ? "§a\u25B8 Click to buy" : "§c\u25B8 You can not afford this");
        meta.setLore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private void refresh(Player p, Inventory inv, boolean quick) {
        for (int i = 8; i < inv.getSize(); i++) {
            ShopItem s = shopItems.get(keyOf(inv.getItem(i)));
            if (s != null) inv.setItem(i, render(p, s, quick));
        }
    }

    private class ShopItem {
        String key;
        String displayName;
        Material material;
        int amount;
        short data;
        Material costMaterial;
        int costAmount;
        Material requiredTool;

        public ShopItem(String key, String displayName, Material material, int amount, short data, Material costMaterial, int costAmount, Material requiredTool) {
            this.key = key;
            this.displayName = displayName;
            this.material = material;
            this.amount = amount;
            this.data = data;
            this.costMaterial = costMaterial;
            this.costAmount = costAmount;
            this.requiredTool = requiredTool;
        }

        public ItemStack getDisplayItem() {
            ItemStack item = getItem();
            ItemMeta meta = item.getItemMeta();
            String n = org.bukkit.ChatColor.stripColor(displayName).replaceAll(" \\((x\\d+|0:45)\\)", "");
            meta.setDisplayName("§a\u25B8 " + n + " §7x" + amount);
            meta.addItemFlags(org.bukkit.inventory.ItemFlag.HIDE_ATTRIBUTES,
                    org.bukkit.inventory.ItemFlag.HIDE_ENCHANTS,
                    org.bukkit.inventory.ItemFlag.HIDE_POTION_EFFECTS);
            item.setItemMeta(meta);
            return item;
        }

        public ItemStack getItem() {
            ItemStack item = new ItemStack(material, amount, data);

            if (key.equals("kb_stick")) {
                item.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.KNOCKBACK, 1);
            }
            if (key.equals("bow_power")) {
                item.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.ARROW_DAMAGE, 1);
            }
            if (key.equals("bow_punch")) {
                item.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.ARROW_DAMAGE, 1);
                item.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.ARROW_KNOCKBACK, 1);
            }
            if (key.equals("speed_pot") || key.equals("jump_pot")) {
                ItemMeta pm = item.getItemMeta();
                pm.setDisplayName(displayName);
                pm.addItemFlags(org.bukkit.inventory.ItemFlag.HIDE_POTION_EFFECTS);
                item.setItemMeta(pm);
            }
            if (key.equals("fireball")) {
                ItemMeta fm = item.getItemMeta();
                fm.setDisplayName("§fFireball");               // same name main.nameFireball uses, so every fireball stacks
                item.setItemMeta(fm);
            }
            // Pre-enchant base tools with Unbreaking I so players know they are shop items
            if (key.equals("wood_pickaxe") || key.equals("wood_axe")) {
                item.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.DURABILITY, 1);
            }
            String nm = key.equals("bedbug") ? "§aBed Bug" : key.equals("dream_defender") ? "§aDream Defender"
                    : key.equals("bridge_egg") ? "§aBridge Egg" : key.equals("tracker") ? "§aPlayer Tracker" : null;
            if (nm != null) {
                ItemMeta im = item.getItemMeta();
                im.setDisplayName(nm);
                item.setItemMeta(im);
            }
            return item;
        }
    }

    private final List<Villager> shops = new ArrayList<>();
    private BukkitRunnable lookTask;

    public void spawnAllShops(World w) {
        removeAllShops(w);
        for (String k : Arena.teams.keySet()) spawnShopVillager(Arena.itemShop(k, w));

        lookTask = new BukkitRunnable() {
            @Override public void run() {
                for (Villager v : shops) {
                    if (v.isDead()) continue;
                    Location vl = v.getLocation();
                    float yaw = v.getMetadata("shop_yaw").get(0).asFloat(), pitch = 0f;
                    Player best = null; double bd = 64;
                    for (Player p : v.getWorld().getPlayers()) {
                        if (p.getGameMode() == GameMode.SPECTATOR) continue;
                        double d = p.getLocation().distanceSquared(vl);
                        if (d < bd) { bd = d; best = p; }
                    }
                    if (best != null) {
                        Location eye = best.getEyeLocation();
                        double dx = eye.getX() - vl.getX(), dy = eye.getY() - (vl.getY() + 1.6), dz = eye.getZ() - vl.getZ();
                        yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
                        pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
                    }
                    if (Math.abs(((vl.getYaw() - yaw + 540) % 360) - 180) < 4 && Math.abs(vl.getPitch() - pitch) < 4) continue;
                    vl.setYaw(yaw); vl.setPitch(pitch);
                    v.teleport(vl);
                }
            }
        };
        lookTask.runTaskTimer(plugin, 5L, 5L);
    }

    public void removeAllShops(World w) {
        if (lookTask != null) { lookTask.cancel(); lookTask = null; }
        Holo.removeAll(w, "shop", "ITEM SHOP");
        for (Villager v : w.getEntitiesByClass(Villager.class))
            if (v.hasMetadata(SHOP_METADATA)) v.remove();
        shops.clear();
    }
}