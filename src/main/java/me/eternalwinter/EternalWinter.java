package me.eternalwinter;

import org.bukkit.plugin.java.JavaPlugin;

public final class EternalWinter extends JavaPlugin {
    private WinterManager winterManager;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        winterManager = new WinterManager(this);
        WinterCommand command = new WinterCommand(this, winterManager);
        getCommand("winter").setExecutor(command);
        getCommand("winter").setTabCompleter(command);
        getLogger().info("EternalWinter enabled for Paper 1.21.11.");
    }

    @Override
    public void onDisable() {
        if (winterManager != null) winterManager.shutdown();
    }
}
