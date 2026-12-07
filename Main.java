package ru.example.snowclicker;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Lever;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * «Снежный Кликер» — мини-игра на 10 секунд.
 * Один файл: главный класс + вложенные менеджер, слушатель, обработчик команд.
 */
public final class SnowClickerPlugin extends JavaPlugin {

    private GameManager gameManager;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        gameManager = new GameManager(this);
        getServer().getPluginManager().registerEvents(new ClickListener(gameManager), this);

        CommandHandler handler = new CommandHandler(gameManager);
        PluginCommand start = getCommand("startgame");
        PluginCommand stop = getCommand("stopgame");

        if (start != null) {
            start.setExecutor(handler);
        }
        if (stop != null) {
            stop.setExecutor(handler);
        }
    }

    @Override
    public void onDisable() {
        // Если сервер гасят посреди игры — возвращаем блоки
        if (gameManager != null) {
            gameManager.forceStop();
        }
    }

    // =====================================================================
    // МЕНЕДЖЕР ИГРЫ
    // =====================================================================

    static final class GameManager {

        private enum GameState { IDLE, PREPARING, ACTIVE, FINISHING }

        private final SnowClickerPlugin plugin;

        private final Map<UUID, Integer> clicks = new HashMap<UUID, Integer>();
        private final Map<UUID, String> names = new HashMap<UUID, String>();
        private final Map<Block, BlockData> originalBlocks = new LinkedHashMap<Block, BlockData>();
        private final Map<Block, UUID> levers = new HashMap<Block, UUID>();

        private GameState state = GameState.IDLE;

        private Location arenaCenter;
        private World world;

        private BukkitRunnable countdownTask;
        private BukkitRunnable activeTask;
        private BukkitRunnable particleTask;

        private int remainingTicks;

        private final int minPlayers;
        private final int arenaRadius;
        private final int prepareSeconds;
        private final int activeSeconds;
        private final int cookieDisplayTicks;

        GameManager(SnowClickerPlugin plugin) {
            this.plugin = plugin;
            this.minPlayers = Math.max(2, plugin.getConfig().getInt("min-players", 2));
            this.arenaRadius = plugin.getConfig().getInt("arena-radius", 30);
            this.prepareSeconds = plugin.getConfig().getInt("prepare-seconds", 10);
            this.activeSeconds = plugin.getConfig().getInt("active-seconds", 10);
            this.cookieDisplayTicks = plugin.getConfig().getInt("cookie-display-ticks", 100);
        }

        boolean isRunning() {
            return state != GameState.IDLE;
        }

        int getMinPlayers() {
            return minPlayers;
        }

        int getArenaRadius() {
            return arenaRadius;
        }

        boolean isParticipant(Player player) {
            return state == GameState.ACTIVE && clicks.containsKey(player.getUniqueId());
        }

        boolean isOwnLever(Player player, Block block) {
            UUID owner = levers.get(block);
            return owner != null && owner.equals(player.getUniqueId());
        }

        boolean start(Player host, List<Player> participants) {
            if (state != GameState.IDLE) {
                return false;
            }
            if (participants.size() < minPlayers) {
                return false;
            }

            state = GameState.PREPARING;
            clicks.clear();
            names.clear();
            originalBlocks.clear();
            levers.clear();

            this.arenaCenter = host.getLocation().clone();
            this.world = host.getWorld();

            for (Player p : participants) {
                clicks.put(p.getUniqueId(), 0);
                names.put(p.getUniqueId(), p.getName());
            }

            Bukkit.broadcastMessage("");
            Bukkit.broadcastMessage(ChatColor.AQUA.toString() + ChatColor.BOLD + "[Снежный Кликер] "
                    + ChatColor.RESET + ChatColor.WHITE
                    + "После «Старт!» кликайте ПКМ по рычагу у ног как можно быстрее.");
            Bukkit.broadcastMessage(ChatColor.GRAY
                    + "Кто нажмёт меньше всех — ест печеньку. Кто больше всех — забирает приз.");
            Bukkit.broadcastMessage("");

            for (Player p : participants) {
                p.sendTitle(ChatColor.AQUA + "Это очень страшно...",
                        ChatColor.WHITE + "Приготовьтесь к старту: " + prepareSeconds, 0, 25, 5);
            }

            startCountdown();
            return true;
        }

        private void startCountdown() {
            final int[] seconds = {prepareSeconds};

            countdownTask = new BukkitRunnable() {
                @Override
                public void run() {
                    if (state != GameState.PREPARING) {
                        cancel();
                        return;
                    }

                    if (seconds[0] <= 0) {
                        cancel();
                        countdownTask = null;
                        startActivePhase();
                        return;
                    }

                    for (Player p : onlineParticipants()) {
                        p.sendTitle(ChatColor.AQUA + "Это очень страшно...",
                                ChatColor.WHITE + "Приготовьтесь к старту: " + seconds[0], 0, 25, 5);
                        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_HAT, 0.5f,
                                1.0f + (prepareSeconds - seconds[0]) * 0.05f);
                    }

                    seconds[0]--;
                }
            }.runTaskTimer(plugin, 20L, 20L);
        }

        private void startActivePhase() {
            state = GameState.ACTIVE;
            remainingTicks = activeSeconds * 20;

            for (Player p : onlineParticipants()) {
                placeLever(p);
                p.sendTitle(ChatColor.GREEN.toString() + ChatColor.BOLD + "Старт!",
                        ChatColor.WHITE + "Нажимайте на рычаг", 0, 30, 10);
                p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.4f);
                updateActionBar(p);
            }

            activeTask = new BukkitRunnable() {
                @Override
                public void run() {
                    if (state != GameState.ACTIVE) {
                        cancel();
                        return;
                    }

                    remainingTicks -= 2;

                    if (remainingTicks <= 0) {
                        cancel();
                        activeTask = null;
                        finish();
                        return;
                    }

                    for (Player p : onlineParticipants()) {
                        updateActionBar(p);
                    }
                }
            }.runTaskTimer(plugin, 2L, 2L);
        }

        /** Камень в 2 блоках перед игроком + рычаг сверху. */
        private void placeLever(Player player) {
            Location base = player.getLocation();
            Vector direction = base.getDirection().setY(0);

            if (direction.lengthSquared() < 0.01) {
                direction = new Vector(0, 0, 1);
            }
            direction.normalize();

            Block stone = base.clone().add(direction.clone().multiply(2)).getBlock();
            Block lever = stone.getLocation().add(0, 1, 0).getBlock();

            remember(stone);
            remember(lever);

            stone.setBlockData(Material.STONE.createBlockData(), false);

            BlockData data = Material.LEVER.createBlockData();
            if (data instanceof Lever) {
                Lever leverData = (Lever) data;
                leverData.setAttachedFace(BlockFace.DOWN);
                leverData.setFacing(faceToward(lever.getLocation(), base));
                lever.setBlockData(leverData, false);
            } else {
                lever.setType(Material.LEVER, false);
            }

            levers.put(lever, player.getUniqueId());
        }

        private static BlockFace faceToward(Location from, Location to) {
            double dx = to.getX() - from.getX();
            double dz = to.getZ() - from.getZ();

            if (Math.abs(dx) >= Math.abs(dz)) {
                return dx >= 0 ? BlockFace.EAST : BlockFace.WEST;
            }
            return dz >= 0 ? BlockFace.SOUTH : BlockFace.NORTH;
        }

        private void remember(Block block) {
            if (!originalBlocks.containsKey(block)) {
                originalBlocks.put(block, block.getBlockData().clone());
            }
        }

        void registerClick(Player player) {
            if (state != GameState.ACTIVE) {
                return;
            }

            Integer current = clicks.get(player.getUniqueId());
            if (current == null) {
                return;
            }

            clicks.put(player.getUniqueId(), current + 1);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.5f, 1.9f);
            updateActionBar(player);
        }

        private void updateActionBar(Player player) {
            Integer count = clicks.get(player.getUniqueId());
            if (count == null) {
                return;
            }

            String text = ChatColor.AQUA + "[+] " + ChatColor.WHITE + "Нажатия: " + ChatColor.YELLOW + count
                    + ChatColor.GRAY + " | " + ChatColor.WHITE + "Осталось: "
                    + String.format(Locale.US, "%.1f", remainingTicks / 20.0) + " с";

            player.spigot().sendMessage(ChatMessageType.ACTION_BAR, new TextComponent(text));
        }

        private void clearActionBar(Player player) {
            player.spigot().sendMessage(ChatMessageType.ACTION_BAR, new TextComponent(""));
        }

        private void finish() {
            state = GameState.FINISHING;
            restoreBlocks();

            for (Player p : onlineParticipants()) {
                clearActionBar(p);
                p.sendTitle(ChatColor.GOLD.toString() + ChatColor.BOLD + "Успели!",
                        ChatColor.WHITE + "Весь снег полетел в печеньку", 0, 60, 20);
            }

            Block cookieBlock = arenaCenter.getBlock();
            if (!cookieBlock.isPassable()) {
                cookieBlock = cookieBlock.getRelative(BlockFace.UP);
            }
            remember(cookieBlock);
            cookieBlock.setBlockData(Material.CAKE.createBlockData(), false);

            startParticleFly(cookieBlock.getLocation().add(0.5, 0.9, 0.5));
            publishResults();

            new BukkitRunnable() {
                @Override
                public void run() {
                    restoreBlocks();
                    clicks.clear();
                    names.clear();
                    arenaCenter = null;
                    world = null;
                    state = GameState.IDLE;
                }
            }.runTaskLater(plugin, cookieDisplayTicks);
        }

        private void startParticleFly(final Location target) {
            if (world == null) {
                return;
            }

            particleTask = new BukkitRunnable() {
                private int tick = 0;

                @Override
                public void run() {
                    if (tick > 40) {
                        cancel();
                        particleTask = null;
                        world.spawnParticle(Particle.SNOWBALL, target, 60, 0.4, 0.4, 0.4, 0.02);
                        world.playSound(target, Sound.BLOCK_SNOW_BREAK, 1.0f, 1.2f);
                        return;
                    }

                    double base = tick / 40.0;

                    for (Player p : onlineParticipants()) {
                        Location from = p.getEyeLocation();

                        for (int i = 0; i < 3; i++) {
                            double t = Math.min(1.0, base + i * 0.12);
                            Location point = lerp(from, target, t).add(
                                    (Math.random() - 0.5) * 0.3,
                                    (Math.random() - 0.5) * 0.3,
                                    (Math.random() - 0.5) * 0.3);

                            world.spawnParticle(Particle.SNOWBALL, point, 1, 0, 0, 0, 0);
                        }
                    }

                    tick += 2;
                }
            }.runTaskTimer(plugin, 0L, 2L);
        }

        private static Location lerp(Location from, Location to, double t) {
            return new Location(from.getWorld(),
                    from.getX() + (to.getX() - from.getX()) * t,
                    from.getY() + (to.getY() - from.getY()) * t,
                    from.getZ() + (to.getZ() - from.getZ()) * t);
        }

        private void publishResults() {
            if (clicks.isEmpty()) {
                return;
            }

            List<Map.Entry<UUID, Integer>> sorted = new ArrayList<Map.Entry<UUID, Integer>>(clicks.entrySet());
            Collections.sort(sorted, new Comparator<Map.Entry<UUID, Integer>>() {
                @Override
                public int compare(Map.Entry<UUID, Integer> a, Map.Entry<UUID, Integer> b) {
                    return b.getValue().compareTo(a.getValue());
                }
            });

            Bukkit.broadcastMessage(ChatColor.AQUA.toString() + ChatColor.BOLD + "— Результаты —");

            int shown = 0;
            for (Map.Entry<UUID, Integer> entry : sorted) {
                if (shown >= 10) {
                    break;
                }
                shown++;
                String name = names.get(entry.getKey());
                if (name == null) {
                    name = "???";
                }
                Bukkit.broadcastMessage(ChatColor.WHITE + String.valueOf(shown) + ". "
                        + ChatColor.YELLOW + name + ChatColor.GRAY + " - "
                        + ChatColor.AQUA + entry.getValue() + ChatColor.GRAY + " кликов");
            }

            int max = sorted.get(0).getValue();
            int min = sorted.get(sorted.size() - 1).getValue();

            List<Player> winners = new ArrayList<Player>();
            List<Player> losers = new ArrayList<Player>();

            for (Map.Entry<UUID, Integer> entry : sorted) {
                Player player = Bukkit.getPlayer(entry.getKey());
                if (player == null || !player.isOnline()) {
                    continue;
                }
                if (entry.getValue().intValue() == max) {
                    winners.add(player);
                }
                if (entry.getValue().intValue() == min) {
                    losers.add(player);
                }
            }

            for (Player winner : winners) {
                giveOrDrop(winner, new ItemStack(Material.DIAMOND, 3));
                winner.playSound(winner.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);
            }
            for (Player loser : losers) {
                giveOrDrop(loser, new ItemStack(Material.COOKIE, 1));
                loser.playSound(loser.getLocation(), Sound.ENTITY_GENERIC_EAT, 1.0f, 1.0f);
            }

            if (!winners.isEmpty()) {
                Bukkit.broadcastMessage(ChatColor.GOLD + "[!] Печенька: "
                        + joinNames(winners) + " забирает приз!");
            }
            if (!losers.isEmpty()) {
                Bukkit.broadcastMessage(ChatColor.RED + "[!] Печенька: "
                        + joinNames(losers) + " съедает печеньку!");
            }
        }

        private static String joinNames(List<Player> players) {
            StringBuilder builder = new StringBuilder();
            for (Player p : players) {
                if (builder.length() > 0) {
                    builder.append(", ");
                }
                builder.append(p.getName());
            }
            return builder.toString();
        }

        private static void giveOrDrop(Player player, ItemStack item) {
            Map<Integer, ItemStack> left = player.getInventory().addItem(item);
            for (ItemStack rest : left.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), rest);
            }
        }

        void forceStop() {
            if (state == GameState.IDLE) {
                return;
            }
            state = GameState.IDLE;

            cancelTasks();
            restoreBlocks();

            for (Player p : onlineParticipants()) {
                clearActionBar(p);
                p.sendTitle(ChatColor.RED.toString() + ChatColor.BOLD + "Игра прервана",
                        ChatColor.WHITE + "Сессия остановлена", 0, 40, 10);
            }

            Bukkit.broadcastMessage(ChatColor.AQUA + "[Снежный Кликер] " + ChatColor.GRAY + "Игра остановлена.");

            clicks.clear();
            names.clear();
            arenaCenter = null;
            world = null;
        }

        private void cancelTasks() {
            if (countdownTask != null) {
                countdownTask.cancel();
                countdownTask = null;
            }
            if (activeTask != null) {
                activeTask.cancel();
                activeTask = null;
            }
            if (particleTask != null) {
                particleTask.cancel();
                particleTask = null;
            }
        }

        private void restoreBlocks() {
            for (Map.Entry<Block, BlockData> entry : originalBlocks.entrySet()) {
                entry.getKey().setBlockData(entry.getValue(), false);
            }
            originalBlocks.clear();
            levers.clear();
        }

        List<Player> onlineParticipants() {
            List<Player> list = new ArrayList<Player>();
            for (UUID id : clicks.keySet()) {
                Player player = Bukkit.getPlayer(id);
                if (player != null && player.isOnline()) {
                    list.add(player);
                }
            }
            return list;
        }
    }

    // =====================================================================
    // СЛУШАТЕЛЬ КЛИКОВ
    // =====================================================================

    static final class ClickListener implements Listener {

        private final GameManager manager;

        ClickListener(GameManager manager) {
            this.manager = manager;
        }

        @EventHandler(priority = EventPriority.NORMAL)
        public void onInteract(PlayerInteractEvent event) {
            if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
                return;
            }
            // Без этого фильтра один клик придёт дважды (основная и вторая рука)
            if (event.getHand() != EquipmentSlot.HAND) {
                return;
            }

            Block block = event.getClickedBlock();
            if (block == null || block.getType() != Material.LEVER) {
                return;
            }

            Player player = event.getPlayer();

            if (!manager.isParticipant(player) || !manager.isOwnLever(player, block)) {
                return;
            }

            manager.registerClick(player);
            // Событие не отменяем: ванильное переключение рычага даёт визуальный отклик
        }
    }

    // =====================================================================
    // КОМАНДЫ
    // =====================================================================

    static final class CommandHandler implements CommandExecutor {

        private final GameManager manager;

        CommandHandler(GameManager manager) {
            this.manager = manager;
        }

        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {

            if (!sender.hasPermission("snowclicker.use")) {
                sender.sendMessage(ChatColor.RED + "Нет прав на мини-игру.");
                return true;
            }

            if (command.getName().equalsIgnoreCase("stopgame")) {
                manager.forceStop();
                return true;
            }

            if (!(sender instanceof Player)) {
                sender.sendMessage(ChatColor.RED + "Команду вводит игрок.");
                return true;
            }

            Player host = (Player) sender;

            if (manager.isRunning()) {
                host.sendMessage(ChatColor.RED + "Игра уже идёт. Используй /stopgame.");
                return true;
            }

            double radius = manager.getArenaRadius();
            double radiusSq = radius * radius;
            Location origin = host.getLocation();

            List<Player> participants = new ArrayList<Player>();
            for (Player candidate : host.getWorld().getPlayers()) {
                if (candidate.getGameMode() == GameMode.SPECTATOR) {
                    continue;
                }
                if (candidate.getLocation().distanceSquared(origin) <= radiusSq) {
                    participants.add(candidate);
                }
            }

            if (participants.size() < manager.getMinPlayers()) {
                host.sendMessage(ChatColor.RED + "Нужно минимум " + manager.getMinPlayers()
                        + " игроков в радиусе " + (int) radius + " блоков.");
                return true;
            }

            if (!manager.start(host, participants)) {
                host.sendMessage(ChatColor.RED + "Не удалось запустить игру.");
            }

            return true;
        }
    }
}
