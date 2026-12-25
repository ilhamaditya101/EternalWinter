package me.eternalwinter;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletionException;

public final class WinterManager implements Listener {
    private final JavaPlugin plugin;
    private final BiomeSnapshotStore store;
    private final Set<String> winterWorlds = new HashSet<>();
    private final Set<String> infiniteSnowfallWorlds = new HashSet<>();
    private final Queue<ChunkKey> queue = new ArrayDeque<>();
    private final Set<String> queued = new HashSet<>();
    private final Set<String> processing = new HashSet<>();
    private BukkitTask processorTask;
    private BukkitTask playerScanTask;
    private BukkitTask weatherTask;
    private BackgroundChunkScanner backgroundScanner;
    private volatile boolean ready;

    public WinterManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.store = new BiomeSnapshotStore(plugin);
        this.backgroundScanner = new BackgroundChunkScanner(plugin, this);
        Bukkit.getPluginManager().registerEvents(this, plugin);

        store.ready().thenCompose(ignored -> store.loadEnabledWorlds())
                .thenCombine(store.loadStormWorlds(), (worlds, storms) -> {
                    List<List<String>> result = new ArrayList<>();
                    result.add(worlds);
                    result.add(storms);
                    return result;
                }).whenComplete((states, failure) -> Bukkit.getScheduler().runTask(plugin, () -> {
                    if (failure != null) {
                        plugin.getLogger().severe("Could not load EternalWinter database: " + rootMessage(failure));
                        return;
                    }
                    for (String name : states.get(0)) winterWorlds.add(key(name));
                    for (String name : states.get(1)) infiniteSnowfallWorlds.add(key(name));
                    ready = true;
                    for (World world : Bukkit.getWorlds()) {
                        if (isWinter(world.getName())) {
                            enqueueLoadedChunks(world);
                            if (hasInfiniteSnowfall(world.getName())) applySnowstorm(world);
                        } else {
                            enqueueLoadedChunks(world);
                        }
                    }
                }));

        processorTask = Bukkit.getScheduler().runTaskTimer(plugin, this::processQueue, 1L, 1L);
        playerScanTask = Bukkit.getScheduler().runTaskTimer(plugin, this::scanPlayerBubbles, 40L, 40L);
        weatherTask = Bukkit.getScheduler().runTaskTimer(plugin, this::maintainWeather, 20L, 20L);
    }

    void enqueueForScan(Chunk chunk) { enqueue(chunk); }

    boolean isChunkBusy(String worldName, int x, int z) {
        String id = chunkId(key(worldName), x, z);
        return queued.contains(id) || processing.contains(id);
    }

    public void setScanRadius(World world, int radius) { backgroundScanner.setRadius(world, radius); }
    public void setSpreadInterval(int seconds) { backgroundScanner.setIntervalSeconds(seconds); }
    public int getSpreadInterval() { return backgroundScanner.getIntervalSeconds(); }
    public void startScan(World world) { backgroundScanner.start(world); }
    public void pauseScan() { backgroundScanner.pause(); }
    public String scanStatus() { return backgroundScanner.status(); }

    public boolean isWinter(String worldName) {
        return winterWorlds.contains(key(worldName));
    }

    public boolean isThawing(String worldName) {
        return !isWinter(worldName) && processing.stream().anyMatch(value -> value.startsWith(key(worldName) + "|"));
    }

    public boolean hasInfiniteSnowfall(String worldName) {
        return infiniteSnowfallWorlds.contains(key(worldName));
    }

    public void setInfiniteSnowfall(World world, boolean enabled) {
        String name = key(world.getName());
        if (enabled) {
            infiniteSnowfallWorlds.add(name);
            applySnowstorm(world);
        } else {
            infiniteSnowfallWorlds.remove(name);
            world.setStorm(false);
            world.setThundering(false);
            world.setWeatherDuration(0);
            world.setThunderDuration(0);
        }
        store.setStormEnabled(name, enabled).exceptionally(failure -> {
            plugin.getLogger().severe("Could not save snowstorm state: " + rootMessage(failure));
            return null;
        });
    }

    public void enable(World world) {
        String name = key(world.getName());
        if (!ready) {
            plugin.getLogger().warning("Winter activation ignored because the biome database is not ready yet.");
            return;
        }
        winterWorlds.add(name);
        store.setWorldEnabled(name, true).exceptionally(failure -> {
            plugin.getLogger().severe("Could not save winter state: " + rootMessage(failure));
            return null;
        });
        enqueueLoadedChunks(world);
    }

    public void disable(World world) {
        String name = key(world.getName());
        winterWorlds.remove(name);
        store.setWorldEnabled(name, false).exceptionally(failure -> {
            plugin.getLogger().severe("Could not save winter state: " + rootMessage(failure));
            return null;
        });
        enqueueLoadedChunks(world);
    }

    public int getTrackedBlockCount(String worldName) {
        String prefix = key(worldName) + "|";
        int count = 0;
        for (String chunk : queued) if (chunk.startsWith(prefix)) count++;
        for (String chunk : processing) if (chunk.startsWith(prefix)) count++;
        return count;
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!ready) return;
        enqueue(event.getChunk());
    }

    private void scanPlayerBubbles() {
        if (!ready) return;
        if (!plugin.getConfig().getBoolean("biome.player-bubble.enabled", true)) return;
        int radius = Math.max(0, plugin.getConfig().getInt("biome.player-bubble.radius-chunks", 4));
        for (World world : Bukkit.getWorlds()) {
            if (!isWinter(world.getName())) continue;
            for (org.bukkit.entity.Player player : world.getPlayers()) {
                int centerX = player.getLocation().getChunk().getX();
                int centerZ = player.getLocation().getChunk().getZ();
                for (int x = -radius; x <= radius; x++) {
                    for (int z = -radius; z <= radius; z++) {
                        int chunkX = centerX + x;
                        int chunkZ = centerZ + z;
                        if (world.isChunkLoaded(chunkX, chunkZ)) {
                            enqueue(world.getChunkAt(chunkX, chunkZ));
                        }
                    }
                }
            }
        }
    }

    private void enqueueLoadedChunks(World world) {
        for (Chunk chunk : world.getLoadedChunks()) enqueue(chunk);
    }

    private void enqueue(Chunk chunk) {
        String world = key(chunk.getWorld().getName());
        String id = chunkId(world, chunk.getX(), chunk.getZ());
        if (queued.add(id) && !processing.contains(id)) {
            queue.add(new ChunkKey(world, chunk.getX(), chunk.getZ()));
        }
    }

    private void processQueue() {
        if (!ready || queue.isEmpty()) return;
        int budget = Math.max(1, plugin.getConfig().getInt("biome.chunks-per-tick", 1));
        for (int i = 0; i < budget && !queue.isEmpty(); i++) {
            ChunkKey key = queue.poll();
            String id = chunkId(key.world, key.x, key.z);
            queued.remove(id);
            World world = Bukkit.getWorld(key.world);
            if (world == null || !world.isChunkLoaded(key.x, key.z)) continue;
            if (!processing.add(id)) continue;
            if (isWinter(key.world)) convertChunk(world, key);
            else restoreChunk(world, key);
        }
    }

    private void convertChunk(World world, ChunkKey chunk) {
        Biome target = getTargetBiome();
        if (target == null) {
            processing.remove(chunkId(chunk.world, chunk.x, chunk.z));
            return;
        }

        List<BiomeSnapshotStore.Snapshot> snapshots = new ArrayList<>();
        int baseX = chunk.x << 4;
        int baseZ = chunk.z << 4;
        for (int xOffset = 2; xOffset < 16; xOffset += 4) {
            for (int zOffset = 2; zOffset < 16; zOffset += 4) {
                int x = baseX + xOffset;
                int z = baseZ + zOffset;
                int y = world.getHighestBlockYAt(x, z);
                if (y < world.getMinHeight() || y >= world.getMaxHeight()) continue;
                Biome original = world.getBiome(x, y, z);
                if (original.equals(target)) continue;
                NamespacedKey biomeKey = original.getKey();
                if (biomeKey == null) {
                    plugin.getLogger().warning("Skipped biome without a registry key at " + x + "," + y + "," + z);
                    continue;
                }
                snapshots.add(new BiomeSnapshotStore.Snapshot(chunk.world, x, y, z, biomeKey.toString()));
            }
        }

        store.saveSnapshots(snapshots).whenComplete((ignored, failure) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    String id = chunkId(chunk.world, chunk.x, chunk.z);
                    processing.remove(id);
                    if (failure != null) {
                        plugin.getLogger().severe("Biome backup failed; chunk was not changed: " + rootMessage(failure));
                        return;
                    }
                    World currentWorld = Bukkit.getWorld(chunk.world);
                    if (currentWorld == null || !currentWorld.isChunkLoaded(chunk.x, chunk.z)
                            || !isWinter(chunk.world)) return;
                    Biome currentTarget = getTargetBiome();
                    if (currentTarget == null) return;
                    for (BiomeSnapshotStore.Snapshot snapshot : snapshots) {
                        currentWorld.setBiome(snapshot.x, snapshot.y, snapshot.z, currentTarget);
                    }
                }));
    }

    private void restoreChunk(World world, ChunkKey chunk) {
        store.loadChunk(chunk.world, chunk.x, chunk.z).whenComplete((snapshots, failure) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    String id = chunkId(chunk.world, chunk.x, chunk.z);
                    if (failure != null) {
                        processing.remove(id);
                        plugin.getLogger().severe("Could not read biome backup: " + rootMessage(failure));
                        return;
                    }
                    World currentWorld = Bukkit.getWorld(chunk.world);
                    if (currentWorld == null || !currentWorld.isChunkLoaded(chunk.x, chunk.z)) {
                        processing.remove(id);
                        return;
                    }
                    for (BiomeSnapshotStore.Snapshot snapshot : snapshots) {
                        NamespacedKey key = NamespacedKey.fromString(snapshot.biome);
                        Biome original = key == null ? null : Registry.BIOME.get(key);
                        if (original != null) {
                            currentWorld.setBiome(snapshot.x, snapshot.y, snapshot.z, original);
                        } else {
                            plugin.getLogger().warning("Saved biome is unavailable and was kept in the database: " + snapshot.biome);
                            processing.remove(id);
                            return;
                        }
                    }
                    store.deleteChunk(chunk.world, chunk.x, chunk.z).whenComplete((ignored, deleteFailure) ->
                            Bukkit.getScheduler().runTask(plugin, () -> {
                                processing.remove(id);
                                if (deleteFailure != null) {
                                    plugin.getLogger().severe("Restored biomes but could not clear their snapshot: " + rootMessage(deleteFailure));
                                }
                                if (isWinter(chunk.world) && currentWorld.isChunkLoaded(chunk.x, chunk.z)) {
                                    enqueue(currentWorld.getChunkAt(chunk.x, chunk.z));
                                }
                            }));
                }));
    }

    private void maintainWeather() {
        for (String worldName : new HashSet<>(infiniteSnowfallWorlds)) {
            World world = Bukkit.getWorld(worldName);
            if (world != null && (!world.hasStorm() || world.getWeatherDuration() < 100)) {
                applySnowstorm(world);
            }
        }
    }

    private void applySnowstorm(World world) {
        world.setStorm(true);
        world.setWeatherDuration(12000);
        world.setThundering(false);
        world.setThunderDuration(0);
    }

    private Biome getTargetBiome() {
        String value = plugin.getConfig().getString("biome.target", "minecraft:snowy_plains");
        NamespacedKey key = NamespacedKey.fromString(value == null ? "minecraft:snowy_plains" : value);
        Biome biome = key == null ? null : Registry.BIOME.get(key);
        if (biome == null) plugin.getLogger().warning("Unknown winter target biome: " + value);
        return biome;
    }

    private String chunkId(String world, int x, int z) {
        return world + "|" + x + "|" + z;
    }

    private String key(String value) {
        return value.toLowerCase(Locale.ROOT);
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current instanceof CompletionException && current.getCause() != null) current = current.getCause();
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    public void shutdown() {
        if (processorTask != null) processorTask.cancel();
        if (playerScanTask != null) playerScanTask.cancel();
        if (weatherTask != null) weatherTask.cancel();
        if (backgroundScanner != null) backgroundScanner.shutdown();
        store.close();
    }

    private static final class ChunkKey {
        final String world;
        final int x;
        final int z;

        ChunkKey(String world, int x, int z) {
            this.world = world;
            this.x = x;
            this.z = z;
        }
    }
}
