package me.eternalwinter;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.block.Block;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.type.Snow;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.*;

public final class WinterManager implements Listener {
    private final JavaPlugin plugin;
    private final File dataFile;
    private YamlConfiguration data;
    private final Set<String> winterWorlds = new HashSet<>();
    private final Set<String> thawingWorlds = new HashSet<>();
    private final Set<String> infiniteSnowfallWorlds = new HashSet<>();
    private final LinkedHashMap<String, Change> changes = new LinkedHashMap<>();
    private final LinkedHashMap<String, BiomeChange> biomeChanges = new LinkedHashMap<>();
    private final Random random = new Random();
    private BukkitTask winterTask;
    private BukkitTask thawTask;
    private BukkitTask snowfallTask;
    private BukkitTask dataSaveTask;
    private final AtomicLong saveRevision = new AtomicLong();

    public WinterManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.dataFile = new File(plugin.getDataFolder(), "data.yml");
        loadData();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        startTasks();
        Bukkit.getScheduler().runTask(plugin, this::restoreOrApplyLoadedChunks);
    }

    public boolean isWinter(String worldName) {
        return winterWorlds.contains(worldName.toLowerCase(Locale.ROOT));
    }

    public boolean isThawing(String worldName) {
        return thawingWorlds.contains(worldName.toLowerCase(Locale.ROOT));
    }

    public boolean hasInfiniteSnowfall(String worldName) {
        return infiniteSnowfallWorlds.contains(key(worldName));
    }

    public void setInfiniteSnowfall(World world, boolean enabled) {
        String name = key(world.getName());
        if (enabled) {
            infiniteSnowfallWorlds.add(name);
            applyInfiniteSnowfall(world);
        } else {
            infiniteSnowfallWorlds.remove(name);
            // Release the forced weather and let the world's normal weather cycle resume.
            world.setWeatherDuration(0);
            world.setThunderDuration(0);
            world.setThundering(false);
            world.setStorm(false);
        }
        saveData();
    }

    private void applyInfiniteSnowfall(World world) {
        world.setStorm(true);
        world.setWeatherDuration(Integer.MAX_VALUE);
    }

    public void enable(World world) {
        String name = key(world.getName());
        thawingWorlds.remove(name);
        winterWorlds.add(name);
        for (Chunk chunk : world.getLoadedChunks()) applyWinterBiome(chunk);
        saveData();
    }

    public void disable(World world) {
        String name = key(world.getName());
        winterWorlds.remove(name);
        for (Chunk chunk : world.getLoadedChunks()) restoreBiome(chunk);
        if (hasChanges(name)) {
            thawingWorlds.add(name);
        } else {
            thawingWorlds.remove(name);
        }
        saveData();
    }

    public int getTrackedBlockCount(String worldName) {
        int count = 0;
        for (Change change : changes.values()) {
            if (change.worldName.equalsIgnoreCase(worldName)) count++;
        }
        return count;
    }

    private void startTasks() {
        long cycle = Math.max(20L, plugin.getConfig().getLong("winter.cycle-ticks", 60L));
        long thawCycle = Math.max(1L, plugin.getConfig().getLong("winter.thaw-cycle-ticks", 20L));
        winterTask = Bukkit.getScheduler().runTaskTimer(plugin, this::winterCycle, cycle, cycle);
        thawTask = Bukkit.getScheduler().runTaskTimer(plugin, this::thawCycle, thawCycle, thawCycle);
        snowfallTask = Bukkit.getScheduler().runTaskTimer(plugin, this::maintainInfiniteSnowfall, 1L, 20L);
    }

    private void maintainInfiniteSnowfall() {
        for (String worldName : new HashSet<>(infiniteSnowfallWorlds)) {
            World world = Bukkit.getWorld(worldName);
            if (world != null && (!world.hasStorm() || world.getWeatherDuration() < 20)) {
                applyInfiniteSnowfall(world);
            }
        }
    }

    private void restoreOrApplyLoadedChunks() {
        for (World world : Bukkit.getWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) {
                if (isWinter(world.getName())) applyWinterBiome(chunk);
                else restoreBiome(chunk);
            }
        }
        saveData();
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        Chunk chunk = event.getChunk();
        if (isWinter(chunk.getWorld().getName())) applyWinterBiome(chunk);
        else restoreBiome(chunk);
        saveData();
    }

    private void applyWinterBiome(Chunk chunk) {
        World world = chunk.getWorld();
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight();
        int baseX = chunk.getX() << 4;
        int baseZ = chunk.getZ() << 4;
        for (int x = baseX; x < baseX + 16; x += 4) {
            for (int z = baseZ; z < baseZ + 16; z += 4) {
                for (int y = minY; y < maxY; y += 4) {
                    String biomeKey = biomeId(world.getName(), x, y, z);
                    Biome current = world.getBiome(x, y, z);
                    if (!biomeChanges.containsKey(biomeKey)) {
                        biomeChanges.put(biomeKey, new BiomeChange(world.getName(), x, y, z, current.name()));
                    }
                    if (current != Biome.SNOWY_PLAINS) world.setBiome(x, y, z, Biome.SNOWY_PLAINS);
                }
            }
        }
    }

    private void restoreBiome(Chunk chunk) {
        World world = chunk.getWorld();
        Iterator<Map.Entry<String, BiomeChange>> iterator = biomeChanges.entrySet().iterator();
        boolean changed = false;
        while (iterator.hasNext()) {
            BiomeChange biome = iterator.next().getValue();
            if (!key(biome.worldName).equals(key(world.getName()))
                    || (biome.x >> 4) != chunk.getX() || (biome.z >> 4) != chunk.getZ()) continue;
            try {
                world.setBiome(biome.x, biome.y, biome.z, Biome.valueOf(biome.originalBiome));
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("Skipped invalid saved biome '" + biome.originalBiome + "'.");
            }
            iterator.remove();
            changed = true;
        }
        if (changed) saveData();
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
                String surfaceId = id(world.getName(), x, y, z);
                if (surface.getType() == Material.SNOW && changes.containsKey(surfaceId)
                        && changes.get(surfaceId).placedType.equals(Material.SNOW.name())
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

        String id = id(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        if (changes.containsKey(id)) return;

        Change change = new Change(block.getWorld().getName(), block.getX(), block.getY(),
                block.getZ(), block.getType().name(), placedType.name());
        changes.put(id, change);
        block.setType(placedType, false);
    }

    private void thawCycle() {
        if (thawingWorlds.isEmpty() || changes.isEmpty()) return;
        int budget = Math.max(1, plugin.getConfig().getInt("winter.thaw-blocks-per-cycle", 80));
        Iterator<Map.Entry<String, Change>> iterator = changes.entrySet().iterator();
        Set<String> completedWorlds = new HashSet<>();
        int processed = 0;

        while (iterator.hasNext() && processed < budget) {
            Map.Entry<String, Change> entry = iterator.next();
            Change change = entry.getValue();
            String worldKey = key(change.worldName);
            if (!thawingWorlds.contains(worldKey)) continue;

            World world = Bukkit.getWorld(change.worldName);
            if (world == null) continue;
            if (!world.isChunkLoaded(change.x >> 4, change.z >> 4)) continue;

            Block block = world.getBlockAt(change.x, change.y, change.z);
            Material placed;
            Material original;
            try {
                placed = Material.valueOf(change.placedType);
                original = Material.valueOf(change.originalType);
            } catch (IllegalArgumentException ex) {
                iterator.remove();
                processed++;
                continue;
            }

            // Restore only if the block still contains the exact block placed by this plugin.
            // Player edits made after winter activation are therefore left untouched.
            if (block.getType() == placed) {
                block.setType(original, false);
            }
            iterator.remove();
            processed++;

            if (!hasChanges(worldKey)) completedWorlds.add(worldKey);
        }

        for (String worldName : completedWorlds) {
            if (!hasChanges(worldName)) thawingWorlds.remove(worldName);
        }
        if (processed > 0 || !completedWorlds.isEmpty()) saveData();
    }

    private boolean hasChanges(String worldName) {
        for (Change change : changes.values()) {
            if (key(change.worldName).equals(key(worldName))) return true;
        }
        return false;
    }

    private void loadData() {
        if (!plugin.getDataFolder().exists()) plugin.getDataFolder().mkdirs();
        data = YamlConfiguration.loadConfiguration(dataFile);
        for (String name : data.getStringList("winter-worlds")) winterWorlds.add(key(name));
        for (String name : data.getStringList("thawing-worlds")) thawingWorlds.add(key(name));
        for (String name : data.getStringList("infinite-snowfall-worlds")) infiniteSnowfallWorlds.add(key(name));
        for (Map<?, ?> map : data.getMapList("biome-changes")) {
            try {
                BiomeChange change = new BiomeChange(String.valueOf(map.get("world")),
                        Integer.parseInt(String.valueOf(map.get("x"))),
                        Integer.parseInt(String.valueOf(map.get("y"))),
                        Integer.parseInt(String.valueOf(map.get("z"))), String.valueOf(map.get("original")));
                biomeChanges.put(biomeId(change.worldName, change.x, change.y, change.z), change);
            } catch (RuntimeException ignored) {
                plugin.getLogger().warning("Skipped one invalid saved biome-change entry.");
            }
        }

        for (Map<?, ?> map : data.getMapList("changes")) {
            try {
                Change change = new Change(
                        String.valueOf(map.get("world")),
                        Integer.parseInt(String.valueOf(map.get("x"))),
                        Integer.parseInt(String.valueOf(map.get("y"))),
                        Integer.parseInt(String.valueOf(map.get("z"))),
                        String.valueOf(map.get("original")),
                        String.valueOf(map.get("placed"))
                );
                changes.put(id(change.worldName, change.x, change.y, change.z), change);
            } catch (RuntimeException ignored) {
                plugin.getLogger().warning("Skipped one invalid saved block-change entry.");
            }
        }
    }

    /**
     * Debounce disk writes. Snapshot Bukkit-owned collections on the server thread,
     * then serialize and write a detached YamlConfiguration asynchronously.
     */
    private void saveData() {
        if (dataSaveTask != null) dataSaveTask.cancel();
        dataSaveTask = Bukkit.getScheduler().runTaskLater(plugin, this::saveDataAsync, 20L);
    }

    private void saveDataAsync() {
        final long revision = saveRevision.incrementAndGet();
        final List<String> winterSnapshot = new ArrayList<>(winterWorlds);
        final List<String> thawSnapshot = new ArrayList<>(thawingWorlds);
        final List<String> snowfallSnapshot = new ArrayList<>(infiniteSnowfallWorlds);
        final List<Map<String, Object>> biomeSnapshot = new ArrayList<>(biomeChanges.size());
        for (BiomeChange biome : biomeChanges.values()) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("world", biome.worldName);
            map.put("x", biome.x);
            map.put("y", biome.y);
            map.put("z", biome.z);
            map.put("original", biome.originalBiome);
            biomeSnapshot.add(map);
        }
        final List<Map<String, Object>> blockSnapshot = new ArrayList<>(changes.size());
        for (Change change : changes.values()) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("world", change.worldName);
            map.put("x", change.x);
            map.put("y", change.y);
            map.put("z", change.z);
            map.put("original", change.originalType);
            map.put("placed", change.placedType);
            blockSnapshot.add(map);
        }

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            if (revision != saveRevision.get()) return;
            YamlConfiguration snapshot = new YamlConfiguration();
            snapshot.set("winter-worlds", winterSnapshot);
            snapshot.set("thawing-worlds", thawSnapshot);
            snapshot.set("infinite-snowfall-worlds", snowfallSnapshot);
            snapshot.set("biome-changes", biomeSnapshot);
            snapshot.set("changes", blockSnapshot);
            try {
                snapshot.save(dataFile);
            } catch (IOException ex) {
                plugin.getLogger().severe("Could not save data.yml: " + ex.getMessage());
            }
        });
    }

    private String biomeId(String world, int x, int y, int z) {
        return key(world) + "|biome|" + x + "|" + y + "|" + z;
    }

    private String id(String world, int x, int y, int z) {
        return key(world) + "|" + x + "|" + y + "|" + z;
    }

    private String key(String value) {
        return value.toLowerCase(Locale.ROOT);
    }

    public void shutdown() {
        if (winterTask != null) winterTask.cancel();
        if (thawTask != null) thawTask.cancel();
        if (snowfallTask != null) snowfallTask.cancel();
        if (dataSaveTask != null) dataSaveTask.cancel();
        saveDataAsync();
    }

    private static final class BiomeChange {
        private final String worldName;
        private final int x, y, z;
        private final String originalBiome;
        private BiomeChange(String worldName, int x, int y, int z, String originalBiome) {
            this.worldName = worldName;
            this.x = x;
            this.y = y;
            this.z = z;
            this.originalBiome = originalBiome;
        }
    }

    private static final class Change {
        private final String worldName;
        private final int x, y, z;
        private final String originalType, placedType;

        private Change(String worldName, int x, int y, int z, String originalType, String placedType) {
            this.worldName = worldName;
            this.x = x;
            this.y = y;
            this.z = z;
            this.originalType = originalType;
            this.placedType = placedType;
        }
    }
}