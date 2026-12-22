package kern;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.*;

public class KernSMP extends JavaPlugin implements Listener {
    private enum Rank {
        SPIELER("§f",2,10,3,5), PREMIUM("§6",6,15,6,15), MEDIA("§d",6,15,6,15), SUPPORTER("§a",6,15,6,15),
        MODERATOR("§9",8,15,6,20), ADMIN("§c",10,15,6,30), OWNER("§4",20,20,6,50);
        final String color; final int homes, clan, rows, ah;
        Rank(String color, int homes, int clan, int rows, int ah) {
            this.color = color; this.homes = homes; this.clan = clan; this.rows = rows; this.ah = ah;
        }
    }

    private static class EnderBox implements InventoryHolder {
        final UUID owner;
        Inventory inv;
        EnderBox(UUID owner, int size) { this.owner = owner; inv = Bukkit.createInventory(this, size, "§5Enderchest"); }
        @Override public Inventory getInventory() { return inv; }
    }

    private final Map<UUID, String> invites = new HashMap<>();
    private File file;
    private YamlConfiguration data;
    private final Map<UUID, UUID> requests = new HashMap<>();
    private final Map<UUID, Long> requestTime = new HashMap<>();
    private final Map<UUID, Long> rtpCooldown = new HashMap<>();

    private static class Menu implements InventoryHolder {
        final List<Consumer<Player>> actions = new ArrayList<>();
        final Inventory inv;
        Menu(String title) { inv = Bukkit.createInventory(this, 54, title); }
        void add(ItemStack icon, Consumer<Player> action) {
            if (actions.size() >= 54) return;
            inv.setItem(actions.size(), icon);
            actions.add(action);
        }
        @Override public Inventory getInventory() { return inv; }
    }

    private static class SellBox implements InventoryHolder {
        final Inventory inv = Bukkit.createInventory(this, 54, "§8Verkaufen: Items rein, schließen");
        @Override public Inventory getInventory() { return inv; }
    }

    @Override public void onEnable() {
        saveDefaultConfig();
        file = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(file);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::sidebar, 20L, 40L);
        getServer().getScheduler().runTaskTimer(this, this::minute, 1200L, 1200L);
    }

    @Override public void onDisable() {
        storeOpen();
        for (Player p : Bukkit.getOnlinePlayers()) if (p.getOpenInventory().getTopInventory().getHolder() instanceof EnderBox) p.closeInventory();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof SellBox box) {
                sell(p, box.inv);
                p.closeInventory();
            }
        }
        save();
    }

    private void save() {
        try { data.save(file); } catch (IOException e) { getLogger().severe("Speichern fehlgeschlagen: " + e.getMessage()); }
    }

    private long get(String type, UUID id) { return data.getLong(type + "." + id); }
    private void add(String type, UUID id, long n) { data.set(type + "." + id, get(type, id) + n); }

    private void minute() {
        storeOpen();
        Location afk = data.getLocation("afk");
        if (afk != null && afk.getWorld() != null) {
            for (Player p : afk.getWorld().getPlayers()) {
                if (p.getLocation().distanceSquared(afk) <= 100) add("shards", p.getUniqueId(), 1);
            }
        }
        save();
    }

    private void sidebar() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Scoreboard board = Bukkit.getScoreboardManager().getNewScoreboard();
            Objective o = board.registerNewObjective("kern", Criteria.DUMMY, "§b§lKernSMP");
            o.setDisplaySlot(DisplaySlot.SIDEBAR);
            o.getScore("§aGeld: §f$" + get("money", p.getUniqueId())).setScore(3);
            o.getScore("§dShards: §f" + get("shards", p.getUniqueId())).setScore(2);
            o.getScore("§eOnline: §f" + Bukkit.getOnlinePlayers().size()).setScore(1);
            p.setScoreboard(board);
        }
    }

    private static long number(String s) {
        try { long n = Long.parseLong(s); return n > 0 && n <= 1_000_000_000L ? n : 0; }
        catch (NumberFormatException e) { return 0; }
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] a) {
        if (cmd.getName().equals("rank")) { setRank(sender, a); return true; }
        if (!(sender instanceof Player p)) return true;
        UUID id = p.getUniqueId();
        switch (cmd.getName()) {
            case "bal" -> p.sendMessage("§aGeld: $" + get("money", id) + " §dShards: " + get("shards", id));
            case "pay" -> {
                Player t = a.length == 2 ? Bukkit.getPlayerExact(a[0]) : null;
                long n = a.length == 2 ? number(a[1]) : 0;
                if (t == null || t.equals(p) || n == 0 || get("money", id) < n) { p.sendMessage("§c/pay <Spieler> <Betrag>"); return true; }
                add("money", id, -n); add("money", t.getUniqueId(), n); save();
                p.sendMessage("§aGesendet: $" + n);
                t.sendMessage("§a$" + n + " von " + p.getName());
            }
            case "sell" -> p.openInventory(new SellBox().inv);
            case "shop" -> shop(p);
            case "ah" -> {
                if (a.length == 2 && a[0].equalsIgnoreCase("sell")) list(p, number(a[1]));
                else auctions(p);
            }
            case "sethome" -> {
                String n = homeName(a);
                ConfigurationSection h = data.getConfigurationSection("homes." + id);
                if (n == null) p.sendMessage("§cName: nur Buchstaben und Zahlen.");
                else if ((h == null || !h.contains(n)) && h != null && h.getKeys(false).size() >= rank(id).homes)
                    p.sendMessage("§cMaximal " + rank(id).homes + " Homes.");
                else { data.set("homes." + id + "." + n, p.getLocation()); save(); p.sendMessage("§aHome " + n + " gesetzt."); }
            }
            case "home" -> go(p, homeName(a) == null ? null : data.getLocation("homes." + id + "." + homeName(a)));
            case "delhome" -> {
                if (homeName(a) != null) { data.set("homes." + id + "." + homeName(a), null); save(); p.sendMessage("§aGelöscht."); }
            }
            case "homes" -> {
                ConfigurationSection h = data.getConfigurationSection("homes." + id);
                p.sendMessage("§aHomes: " + (h == null ? "keine" : String.join(", ", h.getKeys(false))));
            }
            case "ec" -> openEnder(p);
            case "ranks" -> {
                for (Rank r : Rank.values()) p.sendMessage(r.color + "§l" + r.name() + "§7 Homes: " + r.homes
                        + " Clan: " + r.clan + " Enderchest: " + r.rows + " Reihen AH: " + r.ah);
            }
            case "clan" -> clan(p, a);
            case "setafk" -> {
                if (!p.isOp()) return true;
                data.set("afk", p.getLocation()); save(); p.sendMessage("§aAFK-Zone gesetzt.");
            }
            case "afk" -> go(p, data.getLocation("afk"));
            case "rtp" -> rtp(p);
            case "tpa" -> {
                Player t = a.length == 1 ? Bukkit.getPlayerExact(a[0]) : null;
                if (t == null || t.equals(p)) { p.sendMessage("§c/tpa <Spieler>"); return true; }
                requests.put(t.getUniqueId(), id);
                requestTime.put(t.getUniqueId(), System.currentTimeMillis());
                t.sendMessage("§e" + p.getName() + " will zu dir: /tpaccept");
                p.sendMessage("§aAnfrage gesendet.");
            }
            case "tpaccept" -> {
                UUID from = requests.remove(id);
                Player t = from == null ? null : Bukkit.getPlayer(from);
                if (t == null || System.currentTimeMillis() - requestTime.get(id) > 60_000) p.sendMessage("§cKeine gültige Anfrage.");
                else go(t, p.getLocation());
            }
            default -> { return false; }
        }
        return true;
    }

    private Rank rank(UUID id) {
        try { return Rank.valueOf(data.getString("rank." + id, "SPIELER")); }
        catch (IllegalArgumentException e) { return Rank.SPIELER; }
    }

    private void showRank(Player p) {
        Rank r = rank(p.getUniqueId());
        String name = r.color + "§l" + r.name() + " §r" + r.color + p.getName() + "§r";
        p.setDisplayName(name);
        p.setPlayerListName(name);
    }

    private void setRank(CommandSender sender, String[] a) {
        if (!sender.isOp()) { sender.sendMessage("§cKeine Rechte."); return; }
        OfflinePlayer t = a.length == 2 ? Bukkit.getOfflinePlayerIfCached(a[0]) : null;
        try {
            if (t == null) throw new IllegalArgumentException();
            data.set("rank." + t.getUniqueId(), Rank.valueOf(a[1].toUpperCase(Locale.ROOT)).name());
        } catch (IllegalArgumentException e) { sender.sendMessage("§c/rank <Spieler> <Rang>"); return; }
        save();
        if (t.getPlayer() != null) showRank(t.getPlayer());
        sender.sendMessage("§aRang gesetzt.");
    }

    @EventHandler public void join(PlayerJoinEvent e) { showRank(e.getPlayer()); }

    @SuppressWarnings("deprecation")
    @EventHandler public void chat(AsyncPlayerChatEvent e) { e.setFormat("%1$s§7: §f%2$s"); }

    private static String homeName(String[] a) {
        String n = a.length == 0 ? "home" : a[0].toLowerCase(Locale.ROOT);
        return n.matches("[a-z0-9_]{1,16}") ? n : null;
    }

    private void openEnder(Player p) {
        UUID id = p.getUniqueId();
        List<?> saved = data.getList("ec." + id);
        ItemStack[] items = saved == null ? p.getEnderChest().getContents() : saved.toArray(new ItemStack[0]);
        int size = rank(id).rows * 9;
        for (int n = size; n < items.length; n++) if (items[n] != null) size = (n / 9 + 1) * 9;
        EnderBox box = new EnderBox(id, size);
        for (int n = 0; n < Math.min(size, items.length); n++) box.inv.setItem(n, items[n]);
        if (saved == null) { store(box); p.getEnderChest().clear(); save(); }
        p.openInventory(box.inv);
    }

    private void store(EnderBox box) { data.set("ec." + box.owner, Arrays.asList(box.inv.getContents())); }

    private void storeOpen() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof EnderBox box) store(box);
        }
    }

    @EventHandler public void enderClose(InventoryCloseEvent e) {
        if (e.getInventory().getHolder() instanceof EnderBox box) { store(box); save(); }
    }

    @EventHandler public void enderBlock(InventoryOpenEvent e) {
        if (e.getInventory().getType() != InventoryType.ENDER_CHEST || !(e.getPlayer() instanceof Player p)) return;
        e.setCancelled(true);
        Bukkit.getScheduler().runTask(this, () -> openEnder(p));
    }

    private void clan(Player p, String[] a) {
        String id = p.getUniqueId().toString();
        String mine = data.getString("clanof." + id);
        String sub = a.length == 0 ? "info" : a[0].toLowerCase(Locale.ROOT);
        boolean leader = mine != null && id.equals(data.getString("clans." + mine + ".leader"));
        List<String> members = mine == null ? new ArrayList<>() : data.getStringList("clans." + mine + ".members");
        if (sub.equals("create") && mine == null && a.length == 2 && a[1].matches("[A-Za-z0-9]{2,12}")
                && !data.contains("clans." + a[1].toLowerCase(Locale.ROOT))) {
            String n = a[1].toLowerCase(Locale.ROOT);
            data.set("clans." + n + ".leader", id);
            data.set("clans." + n + ".members", List.of(id));
            data.set("clanof." + id, n);
            p.sendMessage("§aClan erstellt.");
        } else if (sub.equals("invite") && leader && a.length == 2 && Bukkit.getPlayerExact(a[1]) != null) {
            Player t = Bukkit.getPlayerExact(a[1]);
            invites.put(t.getUniqueId(), mine);
            t.sendMessage("§eEinladung in Clan " + mine + ": /clan accept");
            p.sendMessage("§aEingeladen.");
        } else if (sub.equals("accept") && mine == null && invites.containsKey(p.getUniqueId())) {
            String n = invites.remove(p.getUniqueId());
            String boss = data.getString("clans." + n + ".leader");
            List<String> list = data.getStringList("clans." + n + ".members");
            if (boss == null || list.size() >= rank(UUID.fromString(boss)).clan) { p.sendMessage("§cClan voll oder gelöscht."); return; }
            list.add(id);
            data.set("clans." + n + ".members", list);
            data.set("clanof." + id, n);
            p.sendMessage("§aBeigetreten.");
        } else if (sub.equals("leave") && mine != null) {
            if (leader) {
                for (String m : members) data.set("clanof." + m, null);
                data.set("clans." + mine, null);
            } else {
                members.remove(id);
                data.set("clans." + mine + ".members", members);
                data.set("clanof." + id, null);
            }
            p.sendMessage("§aClan verlassen.");
        } else if (sub.equals("info") && mine != null) {
            p.sendMessage("§bClan " + mine + ": " + members.size() + " Mitglieder");
        } else p.sendMessage("§c/clan create <Name> | invite <Spieler> | accept | leave | info");
        save();
    }

    private void go(Player p, Location to) {
        if (to == null || to.getWorld() == null) p.sendMessage("§cOrt noch nicht gesetzt.");
        else p.teleportAsync(to);
    }

    private void rtp(Player p) {
        long now = System.currentTimeMillis();
        if (now - rtpCooldown.getOrDefault(p.getUniqueId(), 0L) < 30_000) { p.sendMessage("§cBitte kurz warten."); return; }
        rtpCooldown.put(p.getUniqueId(), now);
        World w = Bukkit.getWorlds().get(0);
        int r = Math.max(100, getConfig().getInt("rtp-radius"));
        int x = ThreadLocalRandom.current().nextInt(-r, r);
        int z = ThreadLocalRandom.current().nextInt(-r, r);
        w.getChunkAtAsync(x >> 4, z >> 4).thenAccept(chunk -> {
            org.bukkit.block.Block b = w.getHighestBlockAt(x, z);
            if (!b.getType().isSolid() || b.getType() == Material.MAGMA_BLOCK) {
                rtpCooldown.remove(p.getUniqueId());
                p.sendMessage("§cKein sicherer Platz, nochmal /rtp.");
            } else p.teleportAsync(b.getLocation().add(0.5, 1, 0.5));
        });
    }

    private static final Set<String> BLACKLIST = Set.of("BEDROCK", "SPAWNER", "BARRIER", "COMMAND_BLOCK", "END_PORTAL_FRAME");

    private void sell(Player p, Inventory box) {
        long total = 0;
        for (ItemStack s : box.getContents()) {
            if (s == null) continue;
            String name = s.getType().name();
            if (s.hasItemMeta() || BLACKLIST.contains(name)) {
                for (ItemStack rest : p.getInventory().addItem(s).values()) p.getWorld().dropItem(p.getLocation(), rest);
                continue;
            }
            long price = getConfig().getLong("sell." + name, getConfig().getLong("default-sell", 1));
            total += price * s.getAmount();
        }
        box.clear();
        add("money", p.getUniqueId(), total); save();
        p.sendMessage("§aVerkauft für $" + total);
    }

    @EventHandler public void close(InventoryCloseEvent e) {
        if (e.getInventory().getHolder() instanceof SellBox box && e.getPlayer() instanceof Player p) sell(p, box.inv);
    }

    private static ItemStack labeled(ItemStack item, String text) {
        ItemStack copy = item.clone();
        ItemMeta m = copy.getItemMeta();
        List<String> lore = m.getLore() == null ? new ArrayList<>() : new ArrayList<>(m.getLore());
        lore.add(text);
        m.setLore(lore);
        copy.setItemMeta(m);
        return copy;
    }

    private static ItemStack icon(Material m, String name) {
        ItemStack i = new ItemStack(m);
        ItemMeta meta = i.getItemMeta();
        meta.setDisplayName(name);
        i.setItemMeta(meta);
        return i;
    }

    private void offer(Menu menu, ItemStack item, String currency, long price) {
        String tag = currency.equals("money") ? "§a$" + price : "§d" + price + " Shards";
        menu.add(labeled(item, tag), p -> {
            UUID id = p.getUniqueId();
            if (p.getInventory().firstEmpty() < 0) p.sendMessage("§cInventar voll.");
            else if (get(currency, id) < price) p.sendMessage("§cNicht genug.");
            else {
                add(currency, id, -price);
                p.getInventory().addItem(item.clone());
                save();
            }
        });
    }

    private void open(Player p, Menu menu) {
        Bukkit.getScheduler().runTask(this, () -> p.openInventory(menu.inv));
    }

    private void shop(Player p) {
        Menu main = new Menu("§8Shop");
        main.add(icon(Material.STONE_BRICKS, "§eBlöcke"), this::blocks);
        main.add(icon(Material.NETHERITE_CHESTPLATE, "§bAusrüstung"), x -> gear(x, "money", 1000));
        main.add(icon(Material.COOKED_BEEF, "§6Essen"), this::food);
        main.add(icon(Material.AMETHYST_SHARD, "§dShard-Shop"), x -> gear(x, "shards", 1));
        p.openInventory(main.inv);
    }

    private void blocks(Player p) {
        Menu m = new Menu("§8Blöcke (64 Stück)");
        for (String n : ("STONE COBBLESTONE DEEPSLATE STONE_BRICKS SMOOTH_STONE BRICKS SANDSTONE DIRT GRASS_BLOCK SAND GRAVEL GLASS "
                + "OAK_LOG SPRUCE_LOG BIRCH_LOG DARK_OAK_LOG CHERRY_LOG OAK_PLANKS SPRUCE_PLANKS QUARTZ_BLOCK OBSIDIAN GLOWSTONE SEA_LANTERN "
                + "NETHERRACK NETHER_BRICKS BLACKSTONE BASALT END_STONE PURPUR_BLOCK PRISMARINE TERRACOTTA WHITE_CONCRETE BLACK_CONCRETE "
                + "GRAY_CONCRETE RED_CONCRETE BLUE_CONCRETE WHITE_WOOL SLIME_BLOCK ICE PACKED_ICE MUD_BRICKS TUFF_BRICKS").split(" ")) {
            Material mat = Material.matchMaterial(n);
            if (mat != null) offer(m, new ItemStack(mat, 64), "money", 640);
        }
        open(p, m);
    }

    private void food(Player p) {
        Menu m = new Menu("§8Essen");
        offer(m, new ItemStack(Material.COOKED_BEEF, 64), "money", 1000);
        offer(m, new ItemStack(Material.GOLDEN_CARROT, 64), "money", 2000);
        offer(m, new ItemStack(Material.GOLDEN_APPLE, 16), "money", 3000);
        open(p, m);
    }

    private static ItemStack max(Material m, Object... ench) {
        ItemStack i = new ItemStack(m);
        i.addUnsafeEnchantment(Enchantment.UNBREAKING, 3);
        i.addUnsafeEnchantment(Enchantment.MENDING, 1);
        for (int n = 0; n < ench.length; n += 2) i.addUnsafeEnchantment((Enchantment) ench[n], (Integer) ench[n + 1]);
        return i;
    }

    private void gear(Player p, String c, long f) {
        Menu m = new Menu(c.equals("money") ? "§8Ausrüstung" : "§8Shard-Shop");
        Enchantment prot = Enchantment.PROTECTION;
        offer(m, max(Material.NETHERITE_HELMET, prot, 4, Enchantment.RESPIRATION, 3, Enchantment.AQUA_AFFINITY, 1), c, 1500 * f);
        offer(m, max(Material.NETHERITE_CHESTPLATE, prot, 4), c, 1500 * f);
        offer(m, max(Material.NETHERITE_LEGGINGS, prot, 4, Enchantment.SWIFT_SNEAK, 3), c, 1500 * f);
        offer(m, max(Material.NETHERITE_BOOTS, prot, 4, Enchantment.FEATHER_FALLING, 4, Enchantment.DEPTH_STRIDER, 3, Enchantment.SOUL_SPEED, 3), c, 1500 * f);
        offer(m, max(Material.NETHERITE_SWORD, Enchantment.SHARPNESS, 5, Enchantment.LOOTING, 3, Enchantment.FIRE_ASPECT, 2, Enchantment.SWEEPING_EDGE, 3), c, 1500 * f);
        offer(m, max(Material.NETHERITE_PICKAXE, Enchantment.EFFICIENCY, 5, Enchantment.FORTUNE, 3), c, 1000 * f);
        offer(m, max(Material.NETHERITE_PICKAXE, Enchantment.EFFICIENCY, 5, Enchantment.SILK_TOUCH, 1), c, 1000 * f);
        offer(m, max(Material.NETHERITE_AXE, Enchantment.EFFICIENCY, 5, Enchantment.SHARPNESS, 5), c, 600 * f);
        offer(m, max(Material.NETHERITE_SHOVEL, Enchantment.EFFICIENCY, 5), c, 800 * f);
        offer(m, max(Material.MACE, Enchantment.DENSITY, 5, Enchantment.WIND_BURST, 3), c, 2000 * f);
        offer(m, max(Material.BOW, Enchantment.POWER, 5, Enchantment.PUNCH, 2, Enchantment.FLAME, 1), c, 500 * f);
        if (c.equals("shards")) {
            for (EntityType t : new EntityType[]{EntityType.PIG, EntityType.COW, EntityType.SPIDER, EntityType.ZOMBIE,
                    EntityType.SKELETON, EntityType.CREEPER, EntityType.ZOMBIFIED_PIGLIN, EntityType.BLAZE, EntityType.IRON_GOLEM}) {
                offer(m, spawner(t), c, 1500);
            }
        }
        open(p, m);
    }

    private ItemStack spawner(EntityType t) {
        ItemStack i = icon(Material.SPAWNER, "§d" + t.name() + " Spawner");
        ItemMeta meta = i.getItemMeta();
        meta.getPersistentDataContainer().set(new NamespacedKey(this, "mob"), PersistentDataType.STRING, t.name());
        i.setItemMeta(meta);
        return i;
    }

    @EventHandler(ignoreCancelled = true) public void place(BlockPlaceEvent e) {
        ItemMeta meta = e.getItemInHand().getItemMeta();
        if (meta == null) return;
        String mob = meta.getPersistentDataContainer().get(new NamespacedKey(this, "mob"), PersistentDataType.STRING);
        if (mob != null && e.getBlockPlaced().getState() instanceof CreatureSpawner cs) {
            cs.setSpawnedType(EntityType.valueOf(mob));
            cs.update();
        }
    }

    @EventHandler(ignoreCancelled = true) public void mine(BlockBreakEvent e) {
        if (e.getPlayer().getGameMode() == GameMode.CREATIVE
                || !e.getPlayer().getInventory().getItemInMainHand().containsEnchantment(Enchantment.SILK_TOUCH)
                || !(e.getBlock().getState() instanceof CreatureSpawner cs) || cs.getSpawnedType() == null) return;
        e.setExpToDrop(0);
        e.getBlock().getWorld().dropItemNaturally(e.getBlock().getLocation(), spawner(cs.getSpawnedType()));
    }

    private void list(Player p, long price) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        ConfigurationSection ah = data.getConfigurationSection("ah");
        if (price == 0 || hand.getType().isAir()) { p.sendMessage("§c/ah sell <Preis> mit Item in der Hand"); return; }
        long own = ah == null ? 0 : ah.getKeys(false).stream()
                .filter(k -> p.getUniqueId().toString().equals(ah.getString(k + ".seller"))).count();
        if (own >= rank(p.getUniqueId()).ah) { p.sendMessage("§cDein Rang erlaubt " + rank(p.getUniqueId()).ah + " Angebote."); return; }
        String key = "ah." + UUID.randomUUID();
        data.set(key + ".item", hand.clone());
        data.set(key + ".price", price);
        data.set(key + ".seller", p.getUniqueId().toString());
        p.getInventory().setItemInMainHand(null);
        save();
        p.sendMessage("§aEingestellt für $" + price);
    }

    private void auctions(Player p) { auctions(p, 0); }

    private void auctions(Player p, int page) {
        Menu menu = new Menu("§8Auktionshaus Seite " + (page + 1));
        ConfigurationSection ah = data.getConfigurationSection("ah");
        List<String> keys = ah == null ? new ArrayList<>() : new ArrayList<>(ah.getKeys(false));
        for (int n = page * 53; n < Math.min(keys.size(), (page + 1) * 53); n++) {
            String key = keys.get(n);
            ItemStack item = ah.getItemStack(key + ".item");
            if (item != null) menu.add(labeled(item, "§a$" + ah.getLong(key + ".price")), x -> buyAuction(x, key));
        }
        if (keys.size() > (page + 1) * 53) menu.add(icon(Material.ARROW, "§eNächste Seite"),
                x -> Bukkit.getScheduler().runTask(this, () -> auctions(x, page + 1)));
        p.openInventory(menu.inv);
    }

    private void buyAuction(Player p, String key) {
        String path = "ah." + key;
        ItemStack item = data.getItemStack(path + ".item");
        UUID id = p.getUniqueId();
        if (item == null) { p.sendMessage("§cSchon weg."); return; }
        if (p.getInventory().firstEmpty() < 0) { p.sendMessage("§cInventar voll."); return; }
        UUID seller = UUID.fromString(data.getString(path + ".seller"));
        long price = data.getLong(path + ".price");
        if (!seller.equals(id)) {
            if (get("money", id) < price) { p.sendMessage("§cNicht genug Geld."); return; }
            add("money", id, -price);
            add("money", seller, price);
        }
        data.set(path, null);
        p.getInventory().addItem(item);
        save();
        Bukkit.getScheduler().runTask(this, () -> p.closeInventory());
    }

    @EventHandler public void click(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        e.setCancelled(true);
        int slot = e.getRawSlot();
        if (e.getWhoClicked() instanceof Player p && slot >= 0 && slot < menu.actions.size()) menu.actions.get(slot).accept(p);
    }

    @EventHandler public void drag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    @EventHandler public void death(PlayerDeathEvent e) {
        Player killer = e.getEntity().getKiller();
        if (killer != null && !killer.equals(e.getEntity())) {
            add("money", killer.getUniqueId(), getConfig().getLong("kill-reward"));
            add("shards", killer.getUniqueId(), 100);
        }
    }
}
