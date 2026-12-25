package me.eternalwinter;

import org.bukkit.plugin.java.JavaPlugin;

public final class EternalWinter extends JavaPlugin {
    private WinterManager winterManager;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        // Merge new defaults without overwriting existing user configuration values.
        org.bukkit.configuration.file.YamlConfiguration defaults =
                org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                        new java.io.InputStreamReader(getResource("config.yml"), java.nio.charset.StandardCharsets.UTF_8));
        getConfig().setDefaults(defaults);
        getConfig().options().copyDefaults(true);
        saveConfig();
        winterManager = new WinterManager(this);
        WinterCommand command = new WinterCommand(this, winterManager);
        getCommand("winter").setExecutor(command);
        getCommand("winter").setTabCompleter(command);
        getLogger().info("EternalWinter enabled.");
    }

    @Override
    public void onDisable() {
        if (winterManager != null) winterManager.shutdown();
    }
}
