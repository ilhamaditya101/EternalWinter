package me.eternalwinter;

import org.bukkit.ChatColor;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

final class BackgroundChunkScanner {
    private final JavaPlugin plugin;
    private final WinterManager manager;
    private BukkitTask task;
    private int intervalSeconds;
    private boolean active;
    private String worldName;
    private int radiusBlocks;
    private int cursor;
    private int centerChunkX;
    private int centerChunkZ;
    private int currentX;
    private int currentZ;
    private boolean currentWasLoaded;
    private boolean waitingForChunk;
    private int unsavedSteps;

    BackgroundChunkScanner(JavaPlugin plugin, WinterManager manager) {
        this.plugin = plugin;
        this.manager = manager;
        this.radiusBlocks = Math.max(0, plugin.getConfig().getInt("scan.radius-blocks", 2000));
        this.active = plugin.getConfig().getBoolean("scan.active", false);
        this.worldName = plugin.getConfig().getString("scan.world", "");
        this.cursor = Math.max(0, plugin.getConfig().getInt("scan.cursor", 0));
        this.centerChunkX = plugin.getConfig().getInt("scan.center-chunk-x", 0);
        this.centerChunkZ = plugin.getConfig().getInt("scan.center-chunk-z", 0);
        this.intervalSeconds = Math.max(1, Math.min(3600, plugin.getConfig().getInt("biome.spread.interval-seconds", 1)));
        scheduleTask();
    }

    private void scheduleTask() {
        if (task != null) task.cancel();
        long ticks = intervalSeconds * 20L;
        task = org.bukkit.Bukkit.getScheduler().runTaskTimer(plugin, this::tick, ticks, ticks);
    }

    void setIntervalSeconds(int seconds) {
        intervalSeconds = Math.max(1, Math.min(3600, seconds));
        plugin.getConfig().set("biome.spread.interval-seconds", intervalSeconds);
        plugin.saveConfig();
        scheduleTask();
    }

    int getIntervalSeconds() { return intervalSeconds; }

    void setRadius(World world, int radius) {
        this.radiusBlocks = Math.max(0, Math.min(radius, 30000));
        plugin.getConfig().set("scan.radius-blocks", radiusBlocks);
        plugin.saveConfig();
    }

    void start(World world) {
        if (!manager.isWinter(world.getName())) {
            throw new IllegalStateException("Enable winter in this world first with /winter on.");
        }
        this.worldName = world.getName();
        this.radiusBlocks = Math.max(0, plugin.getConfig().getInt("scan.radius-blocks", 2000));
        this.centerChunkX = world.getSpawnLocation().getChunk().getX();
        this.centerChunkZ = world.getSpawnLocation().getChunk().getZ();
        this.cursor = 0;
        this.waitingForChunk = false;
        this.active = true;
        saveState();
    }

    void pause() {
        active = false;
        waitingForChunk = false;
        saveState();
    }

    String status() {
        int radiusChunks = (int) Math.ceil(radiusBlocks / 16.0);
        long total = (long) (radiusChunks * 2 + 1) * (radiusChunks * 2 + 1);
        long percent = total == 0 ? 100 : Math.min(100, cursor * 100L / total);
        return (active ? "RUNNING" : "PAUSED/IDLE") + " | world=" + worldName
                + " | radius=" + radiusBlocks + " blocks | progress=" + cursor + "/" + total
                + " (" + percent + "%)";
    }

    private void tick() {
        if (!active || worldName == null || worldName.isBlank()) return;
        World world = org.bukkit.Bukkit.getWorld(worldName);
        if (world == null || !manager.isWinter(worldName)) return;

        if (waitingForChunk) {
            if (manager.isChunkBusy(worldName, currentX, currentZ)) return;
            if (!currentWasLoaded && world.isChunkLoaded(currentX, currentZ)) {
                world.unloadChunk(currentX, currentZ, true);
            }
            waitingForChunk = false;
            cursor++;
            unsavedSteps++;
            if (unsavedSteps >= 256) saveState();
            return;
        }

        int radiusChunks = (int) Math.ceil(radiusBlocks / 16.0);
        int width = radiusChunks * 2 + 1;
        long total = (long) width * width;

        // Skip large runs of ungenerated coordinates cheaply, but load at most one generated chunk per interval.
        for (int checked = 0; checked < 512 && cursor < total; checked++) {
            int offsetX = cursor % width - radiusChunks;
            int offsetZ = cursor / width - radiusChunks;
            int chunkX = centerChunkX + offsetX;
            int chunkZ = centerChunkZ + offsetZ;

            if (!world.isChunkGenerated(chunkX, chunkZ)) {
                cursor++;
                unsavedSteps++;
                if (unsavedSteps >= 256) saveState();
                continue;
            }

            currentX = chunkX;
            currentZ = chunkZ;
            currentWasLoaded = world.isChunkLoaded(chunkX, chunkZ);
            Chunk chunk = world.getChunkAt(chunkX, chunkZ);
            manager.enqueueForScan(chunk);
            waitingForChunk = true;
            return;
        }

        if (cursor >= total) {
            active = false;
            saveState();
            plugin.getLogger().info("Background winter scan completed for " + worldName + ".");
        } else if (unsavedSteps > 0) {
            saveState();
        }
    }

    private void saveState() {
        plugin.getConfig().set("scan.active", active);
        plugin.getConfig().set("scan.world", worldName == null ? "" : worldName);
        plugin.getConfig().set("scan.radius-blocks", radiusBlocks);
        plugin.getConfig().set("scan.cursor", cursor);
        plugin.getConfig().set("scan.center-chunk-x", centerChunkX);
        plugin.getConfig().set("scan.center-chunk-z", centerChunkZ);
        plugin.saveConfig();
        unsavedSteps = 0;
    }

    void shutdown() {
        // Preserve the active flag so an in-progress scan resumes after the next server startup.
        saveState();
        if (task != null) task.cancel();
    }
}
