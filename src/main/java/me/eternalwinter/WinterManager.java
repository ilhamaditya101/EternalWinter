package me.eternalwinter;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Snowable;
import org.bukkit.block.data.type.Snow;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;

public final class WinterManager {
    private final JavaPlugin plugin;
    private final File dataFile;
    private final Set<String> winterWorlds = new HashSet<>();
    private final Set<String> thawingWorlds = new HashSet<>();
    /** world -> chunk key -> block key -> change. Indexed by chunk so thaw never scans every block. */
    private final Map<String, Map<Long, Map<Integer, Change>>> changes = new HashMap<>();
    /** world -> chunks still waiting for /winter melt. */
    private final Map<String, Set<Long>> meltQueue = new HashMap<>();
    private final Set<String> pendingLoads = new HashSet<>();
    private final Set<String> failedLoads = new HashSet<>();
    private final Random random = new Random();
    private final Object saveLock = new Object();
    private long saveVersion;
    private long writtenVersion;
    private volatile boolean dirty;
    private BukkitTask winterTask;
    private BukkitTask thawTask;
    private BukkitTask saveTask;

    public WinterManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.dataFile = new File(plugin.getDataFolder(), "data.yml");
        loadData();
        startTasks();
    }

    public boolean isWinter(String worldName) {
        return winterWorlds.contains(key(worldName));
    }

    public boolean isThawing(String worldName) {
        return thawingWorlds.contains(key(worldName));
    }

    public void enable(World world) {
        String name = key(world.getName());
        thawingWorlds.remove(name);
        meltQueue.remove(name);
        winterWorlds.add(name);
        saveAsync();
    }

    public void disable(World world) {
        String name = key(world.getName());
        winterWorlds.remove(name);
        failedLoads.clear();
        if (getTrackedBlockCount(name) > 0) {
            thawingWorlds.add(name);
        } else {
            thawingWorlds.remove(name);
        }
        saveAsync();
    }

    public int getTrackedBlockCount(String worldName) {
        int count = 0;
        for (Map<Integer, Change> blocks : changes.getOrDefault(key(worldName), Map.of()).values()) {
            count += blocks.size();
        }
        return count;
    }

    public int getTrackedChunkCount(String worldName) {
        return changes.getOrDefault(key(worldName), Map.of()).size();
    }

    public int getMeltRemaining(String worldName) {
        return meltQueue.getOrDefault(key(worldName), Set.of()).size();
    }

    /** Queue a square of chunks for cleanup of snow/ice that is no longer tracked. */
    public int queueMelt(World world, Chunk center, int radius) {
        Set<Long> queue = meltQueue.computeIfAbsent(key(world.getName()), k -> new LinkedHashSet<>());
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                queue.add(chunkKey(center.getX() + dx, center.getZ() + dz));
            }
        }
        failedLoads.clear();
        return queue.size();
    }

    private void startTasks() {
        long cycle = Math.max(20L, plugin.getConfig().getLong("winter.cycle-ticks", 60L));
        long autosave = Math.max(5L, plugin.getConfig().getLong("winter.autosave-seconds", 30L)) * 20L;
        winterTask = Bukkit.getScheduler().runTaskTimer(plugin, this::winterCycle, cycle, cycle);
        thawTask = Bukkit.getScheduler().runTaskTimer(plugin, this::thawTick, 1L, 1L);
        // Without this, a crash during winter loses the record of every block placed so far.
        saveTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (dirty) saveAsync();
        }, autosave, autosave);
    }

    private void winterCycle() {
        if (winterWorlds.isEmpty()) return;
        int columns = Math.max(1, plugin.getConfig().getInt("winter.columns-per-cycle", 24));
        for (String worldName : new HashSet<>(winterWorlds)) {
            World world = Bukkit.getWorld(worldName);
            if (world == null) continue;
            Chunk[] loaded = world.getLoadedChunks();
            if (loaded.length == 0) continue;

            for (int i = 0; i < columns; i++) {
                Chunk chunk = loaded[random.nextInt(loaded.length)];
                int x = (chunk.getX() << 4) + random.nextInt(16);
                int z = (chunk.getZ() << 4) + random.nextInt(16);
                int y = world.getHighestBlockYAt(x, z);
                if (y < world.getMinHeight() || y >= world.getMaxHeight() - 1) continue;

                Block surface = world.getBlockAt(x, y, z);
                // Increase only snow layers previously placed by this plugin.
                Change tracked = find(worldName, x, y, z);
                if (surface.getType() == Material.SNOW && tracked != null
                        && tracked.placed() == Material.SNOW
                        && surface.getBlockData() instanceof Snow snow) {
                    if (snow.getLayers() < snow.getMaximumLayers()) {
                        snow.setLayers(snow.getLayers() + 1);
                        surface.setBlockData(snow, false);
                    }
                    continue;
                }

                if (plugin.getConfig().getBoolean("winter.freeze-surface-water", true)
                        && surface.getType() == Material.WATER
                        && isSourceWater(surface)) {
                    recordAndSet(surface, Material.ICE);
                    continue;
                }

                if (!plugin.getConfig().getBoolean("winter.place-snow", true)) continue;
                Block above = world.getBlockAt(x, y + 1, z);
                if (above.getType() == Material.AIR && surface.getType().isSolid()) {
                    recordAndSet(above, Material.SNOW);
                }
            }
        }
    }

    private boolean isSourceWater(Block block) {
        if (!(block.getBlockData() instanceof Levelled levelled)) return true;
        return levelled.getLevel() == 0;
    }

    private void recordAndSet(Block block, Material placedType) {
        if (block.getType() != Material.AIR && placedType == Material.SNOW) return;
        if (placedType == Material.ICE && block.getType() != Material.WATER) return;

        Change change = new Change(block.getX(), block.getY(), block.getZ(), block.getType(), placedType);
        if (!track(key(block.getWorld().getName()), change)) return;
        block.setType(placedType, false);
        dirty = true;
    }

    /** Runs every tick: restores whole chunks until the time budget for this tick is used up. */
    private void thawTick() {
        if (thawingWorlds.isEmpty() && meltQueue.isEmpty()) return;
        long budget = Math.max(1, plugin.getConfig().getInt("winter.thaw-ms-per-tick", 10)) * 1_000_000L;
        long deadline = System.nanoTime() + budget;
        boolean loadUnloaded = plugin.getConfig().getBoolean("winter.thaw-load-unloaded-chunks", true);
        int maxLoads = Math.max(1, plugin.getConfig().getInt("winter.thaw-max-chunk-loads", 4));

        Set<String> worlds = new HashSet<>(thawingWorlds);
        worlds.addAll(meltQueue.keySet());
        for (String worldKey : worlds) {
            World world = Bukkit.getWorld(worldKey);
            if (world == null) continue;

            List<Long> targets = new ArrayList<>(meltQueue.getOrDefault(worldKey, Set.of()));
            if (thawingWorlds.contains(worldKey)) {
                targets.addAll(changes.getOrDefault(worldKey, Map.of()).keySet());
            }

            for (long chunkKey : targets) {
                if (System.nanoTime() >= deadline) return;
                int cx = (int) (chunkKey >> 32);
                int cz = (int) chunkKey;
                if (world.isChunkLoaded(cx, cz)) {
                    processChunk(world, worldKey, chunkKey);
                } else if (loadUnloaded && pendingLoads.size() < maxLoads) {
                    loadAndProcess(world, worldKey, chunkKey);
                }
            }
            finishIfDone(world, worldKey);
        }
    }

    private void loadAndProcess(World world, String worldKey, long chunkKey) {
        String id = worldKey + ":" + chunkKey;
        if (failedLoads.contains(id) || !pendingLoads.add(id)) return;
        int cx = (int) (chunkKey >> 32);
        int cz = (int) chunkKey;
        // gen=false: never generates new terrain. Paper completes this future on the main thread.
        world.getChunkAtAsync(cx, cz, false).whenComplete((chunk, error) -> {
            pendingLoads.remove(id);
            if (!plugin.isEnabled()) return;
            if (error != null) {
                failedLoads.add(id);
                plugin.getLogger().warning("Could not load chunk " + cx + "," + cz + ": " + error.getMessage());
            } else if (chunk == null) {
                forget(worldKey, chunkKey); // chunk no longer exists (region reset), nothing to restore
            } else {
                processChunk(world, worldKey, chunkKey);
            }
        });
    }

    private void processChunk(World world, String worldKey, long chunkKey) {
        Map<Long, Map<Integer, Change>> chunks = changes.get(worldKey);
        if (thawingWorlds.contains(worldKey) && chunks != null) {
            Map<Integer, Change> blocks = chunks.remove(chunkKey);
            if (blocks != null) {
                List<Change> ordered = new ArrayList<>(blocks.values());
                // Top first: snow lying on frozen water goes before the ice itself.
                ordered.sort(Comparator.comparingInt(Change::y).reversed());
                for (Change change : ordered) restore(world, change);
                dirty = true;
            }
        }
        Set<Long> melt = meltQueue.get(worldKey);
        if (melt != null && melt.remove(chunkKey)) {
            meltChunk(world, (int) (chunkKey >> 32), (int) chunkKey);
        }
    }

    private void restore(World world, Change change) {
        if (change.y() < world.getMinHeight() || change.y() >= world.getMaxHeight()) return;
        Block block = world.getBlockAt(change.x(), change.y(), change.z());
        // Restore only if the block still is what this plugin placed, so player edits stay.
        if (block.getType() != change.placed()) return;
        block.setType(change.original(), false);
        if (change.placed() == Material.SNOW) clearSnowy(block.getRelative(BlockFace.DOWN));
    }

    /** Remove leftover snow/ice, only where it is too warm for it to exist naturally. */
    private void meltChunk(World world, int cx, int cz) {
        for (int x = cx << 4; x < (cx << 4) + 16; x++) {
            for (int z = cz << 4; z < (cz << 4) + 16; z++) {
                int y = world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE);
                Block block = world.getBlockAt(x, y, z);
                while ((block.getType() == Material.SNOW || block.getType() == Material.ICE)
                        && block.getTemperature() >= 0.15) {
                    if (block.getType() == Material.SNOW) {
                        block.setType(Material.AIR, false);
                        clearSnowy(block.getRelative(BlockFace.DOWN));
                    } else {
                        block.setType(Material.WATER, false);
                    }
                    block = block.getRelative(BlockFace.DOWN);
                }
            }
        }
    }

    private void clearSnowy(Block ground) {
        if (ground.getBlockData() instanceof Snowable snowable && snowable.isSnowy()) {
            snowable.setSnowy(false);
            ground.setBlockData(snowable, false);
        }
    }

    private void finishIfDone(World world, String worldKey) {
        if (thawingWorlds.contains(worldKey) && getTrackedChunkCount(worldKey) == 0) {
            thawingWorlds.remove(worldKey);
            changes.remove(worldKey);
            announce("Thaw finished in " + world.getName() + ".");
            saveAsync();
        }
        Set<Long> melt = meltQueue.get(worldKey);
        if (melt != null && melt.isEmpty()) {
            meltQueue.remove(worldKey);
            announce("Melt finished in " + world.getName() + ".");
        }
    }

    private void announce(String message) {
        plugin.getLogger().info(message);
        Bukkit.broadcast(ChatColor.GREEN + message, "eternalwinter.admin");
    }

    private boolean track(String worldKey, Change change) {
        return changes.computeIfAbsent(worldKey, k -> new HashMap<>())
                .computeIfAbsent(chunkKey(change.x() >> 4, change.z() >> 4), k -> new HashMap<>())
                .putIfAbsent(blockKey(change.x(), change.y(), change.z()), change) == null;
    }

    private Change find(String worldKey, int x, int y, int z) {
        return changes.getOrDefault(worldKey, Map.of())
                .getOrDefault(chunkKey(x >> 4, z >> 4), Map.of())
                .get(blockKey(x, y, z));
    }

    private void forget(String worldKey, long chunkKey) {
        Map<Long, Map<Integer, Change>> chunks = changes.get(worldKey);
        if (chunks != null && chunks.remove(chunkKey) != null) dirty = true;
        Set<Long> melt = meltQueue.get(worldKey);
        if (melt != null) melt.remove(chunkKey);
    }

    private void loadData() {
        plugin.getDataFolder().mkdirs();
        if (!dataFile.exists()) return;
        YamlConfiguration data = new YamlConfiguration();
        try {
            data.load(dataFile);
        } catch (IOException | InvalidConfigurationException ex) {
            // Keep the unreadable file: saving over it would lose every tracked block.
            File broken = new File(plugin.getDataFolder(), "data.yml.broken-" + System.currentTimeMillis());
            plugin.getLogger().severe("data.yml is unreadable, moving it to " + broken.getName() + ": " + ex.getMessage());
            if (!dataFile.renameTo(broken)) throw new IllegalStateException("Cannot move unreadable data.yml");
            return;
        }
        try {
            Files.copy(dataFile.toPath(), dataFile.toPath().resolveSibling("data.yml.bak"),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not back up data.yml: " + ex.getMessage());
        }

        for (String name : data.getStringList("winter-worlds")) winterWorlds.add(key(name));
        for (String name : data.getStringList("thawing-worlds")) thawingWorlds.add(key(name));
        for (Map<?, ?> map : data.getMapList("changes")) {
            try {
                Change change = new Change(
                        Integer.parseInt(String.valueOf(map.get("x"))),
                        Integer.parseInt(String.valueOf(map.get("y"))),
                        Integer.parseInt(String.valueOf(map.get("z"))),
                        Material.valueOf(String.valueOf(map.get("original"))),
                        Material.valueOf(String.valueOf(map.get("placed"))));
                track(key(String.valueOf(map.get("world"))), change);
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("Skipped one invalid saved block-change entry.");
            }
        }
    }

    private void saveAsync() {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, snapshot());
    }

    /** Copies the state on the main thread; the returned task writes it (safe off-thread). */
    private Runnable snapshot() {
        List<String> winter = new ArrayList<>(winterWorlds);
        List<String> thawing = new ArrayList<>(thawingWorlds);
        Map<String, List<Change>> copy = new HashMap<>();
        changes.forEach((world, chunks) -> {
            List<Change> list = new ArrayList<>();
            chunks.values().forEach(blocks -> list.addAll(blocks.values()));
            copy.put(world, list);
        });
        long version = ++saveVersion;
        dirty = false;
        return () -> write(version, winter, thawing, copy);
    }

    private void write(long version, List<String> winter, List<String> thawing, Map<String, List<Change>> copy) {
        synchronized (saveLock) {
            if (version < writtenVersion) return; // a newer snapshot is already on disk
            YamlConfiguration data = new YamlConfiguration();
            data.set("winter-worlds", winter);
            data.set("thawing-worlds", thawing);
            List<Map<String, Object>> serialized = new ArrayList<>();
            copy.forEach((world, list) -> {
                for (Change change : list) {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("world", world);
                    map.put("x", change.x());
                    map.put("y", change.y());
                    map.put("z", change.z());
                    map.put("original", change.original().name());
                    map.put("placed", change.placed().name());
                    serialized.add(map);
                }
            });
            data.set("changes", serialized);
            File temp = new File(plugin.getDataFolder(), "data.yml.tmp");
            try {
                // Write to a temp file first so a crash mid-save cannot truncate data.yml.
                data.save(temp);
                Files.move(temp.toPath(), dataFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                writtenVersion = version;
            } catch (IOException ex) {
                dirty = true;
                plugin.getLogger().severe("Could not save data.yml: " + ex.getMessage());
            }
        }
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    private static int blockKey(int x, int y, int z) {
        return ((y + 2048) << 8) | ((z & 15) << 4) | (x & 15);
    }

    private String key(String value) {
        return value.toLowerCase(Locale.ROOT);
    }

    public void shutdown() {
        if (winterTask != null) winterTask.cancel();
        if (thawTask != null) thawTask.cancel();
        if (saveTask != null) saveTask.cancel();
        snapshot().run();
    }

    private record Change(int x, int y, int z, Material original, Material placed) {
    }
}
