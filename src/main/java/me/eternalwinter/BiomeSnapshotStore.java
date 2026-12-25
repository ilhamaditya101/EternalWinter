package me.eternalwinter;

import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class BiomeSnapshotStore {
    private final JavaPlugin plugin;
    private final File file;
    private final ExecutorService executor;
    private Connection connection;
    private final CompletableFuture<Void> ready;

    BiomeSnapshotStore(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "biomes.db");
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "EternalWinter-SQLite");
            thread.setDaemon(true);
            return thread;
        });
        this.ready = CompletableFuture.runAsync(() -> {
            try {
                File parent = file.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    throw new SQLException("Could not create plugin data folder.");
                }
                connection = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
                try (Statement statement = connection.createStatement()) {
                    statement.execute("PRAGMA journal_mode=WAL");
                    statement.execute("PRAGMA synchronous=NORMAL");
                    statement.execute("CREATE TABLE IF NOT EXISTS biome_snapshots (" +
                            "world TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, " +
                            "biome TEXT NOT NULL, PRIMARY KEY(world,x,y,z))");
                    statement.execute("CREATE INDEX IF NOT EXISTS idx_biome_chunk " +
                            "ON biome_snapshots(world, x, z)");
                    statement.execute("CREATE TABLE IF NOT EXISTS world_state (" +
                            "world TEXT PRIMARY KEY, enabled INTEGER NOT NULL)");
                    statement.execute("CREATE TABLE IF NOT EXISTS storm_state (" +
                            "world TEXT PRIMARY KEY, enabled INTEGER NOT NULL)");
                }
            } catch (SQLException exception) {
                throw new IllegalStateException("Could not initialize biome database", exception);
            }
        }, executor);
    }

    CompletableFuture<Void> ready() {
        return ready;
    }

    CompletableFuture<Void> saveSnapshots(List<Snapshot> snapshots) {
        List<Snapshot> copy = new ArrayList<>(snapshots);
        return ready.thenRunAsync(() -> {
            String sql = "INSERT OR IGNORE INTO biome_snapshots(world,x,y,z,biome) VALUES(?,?,?,?,?)";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (Snapshot snapshot : copy) {
                    statement.setString(1, snapshot.world);
                    statement.setInt(2, snapshot.x);
                    statement.setInt(3, snapshot.y);
                    statement.setInt(4, snapshot.z);
                    statement.setString(5, snapshot.biome);
                    statement.addBatch();
                }
                statement.executeBatch();
            } catch (SQLException exception) {
                throw new IllegalStateException("Could not save biome snapshots", exception);
            }
        }, executor);
    }

    CompletableFuture<List<Snapshot>> loadChunk(String world, int chunkX, int chunkZ) {
        return ready.thenApplyAsync(ignored -> {
            List<Snapshot> result = new ArrayList<>();
            String sql = "SELECT x,y,z,biome FROM biome_snapshots WHERE world=? AND (x >> 4)=? AND (z >> 4)=?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, world.toLowerCase(java.util.Locale.ROOT));
                statement.setInt(2, chunkX);
                statement.setInt(3, chunkZ);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) {
                        result.add(new Snapshot(world, rows.getInt("x"), rows.getInt("y"),
                                rows.getInt("z"), rows.getString("biome")));
                    }
                }
            } catch (SQLException exception) {
                throw new IllegalStateException("Could not read biome snapshots", exception);
            }
            return result;
        }, executor);
    }

    CompletableFuture<Void> deleteChunk(String world, int chunkX, int chunkZ) {
        return ready.thenRunAsync(() -> {
            String sql = "DELETE FROM biome_snapshots WHERE world=? AND (x >> 4)=? AND (z >> 4)=?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, world.toLowerCase(java.util.Locale.ROOT));
                statement.setInt(2, chunkX);
                statement.setInt(3, chunkZ);
                statement.executeUpdate();
            } catch (SQLException exception) {
                throw new IllegalStateException("Could not delete restored biome snapshots", exception);
            }
        }, executor);
    }

    CompletableFuture<Void> setWorldEnabled(String world, boolean enabled) {
        return ready.thenRunAsync(() -> {
            String sql = "INSERT INTO world_state(world,enabled) VALUES(?,?) " +
                    "ON CONFLICT(world) DO UPDATE SET enabled=excluded.enabled";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, world.toLowerCase(java.util.Locale.ROOT));
                statement.setInt(2, enabled ? 1 : 0);
                statement.executeUpdate();
            } catch (SQLException exception) {
                throw new IllegalStateException("Could not save world state", exception);
            }
        }, executor);
    }

    CompletableFuture<List<String>> loadEnabledWorlds() {
        return ready.thenApplyAsync(ignored -> {
            List<String> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT world FROM world_state WHERE enabled=1");
                 ResultSet rows = statement.executeQuery()) {
                while (rows.next()) result.add(rows.getString(1));
            } catch (SQLException exception) {
                throw new IllegalStateException("Could not load world states", exception);
            }
            return result;
        }, executor);
    }


    CompletableFuture<Void> setStormEnabled(String world, boolean enabled) {
        return ready.thenRunAsync(() -> {
            String sql = "INSERT INTO storm_state(world,enabled) VALUES(?,?) " +
                    "ON CONFLICT(world) DO UPDATE SET enabled=excluded.enabled";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, world.toLowerCase(java.util.Locale.ROOT));
                statement.setInt(2, enabled ? 1 : 0);
                statement.executeUpdate();
            } catch (SQLException exception) {
                throw new IllegalStateException("Could not save snowstorm state", exception);
            }
        }, executor);
    }

    CompletableFuture<List<String>> loadStormWorlds() {
        return ready.thenApplyAsync(ignored -> {
            List<String> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT world FROM storm_state WHERE enabled=1");
                 ResultSet rows = statement.executeQuery()) {
                while (rows.next()) result.add(rows.getString(1));
            } catch (SQLException exception) {
                throw new IllegalStateException("Could not load snowstorm states", exception);
            }
            return result;
        }, executor);
    }

    CompletableFuture<Integer> countWorld(String world) {
        return ready.thenApplyAsync(ignored -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM biome_snapshots WHERE world=?")) {
                statement.setString(1, world.toLowerCase(java.util.Locale.ROOT));
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? rows.getInt(1) : 0;
                }
            } catch (SQLException exception) {
                throw new IllegalStateException("Could not count biome snapshots", exception);
            }
        }, executor);
    }

    void close() {
        ready.whenComplete((ignored, failure) -> executor.execute(() -> {
            try {
                if (connection != null && !connection.isClosed()) connection.close();
            } catch (SQLException exception) {
                plugin.getLogger().warning("Could not close biome database: " + exception.getMessage());
            } finally {
                executor.shutdown();
            }
        }));
    }

    static final class Snapshot {
        final String world;
        final int x;
        final int y;
        final int z;
        final String biome;

        Snapshot(String world, int x, int y, int z, String biome) {
            this.world = world.toLowerCase(java.util.Locale.ROOT);
            this.x = x;
            this.y = y;
            this.z = z;
            this.biome = biome;
        }
    }
}
