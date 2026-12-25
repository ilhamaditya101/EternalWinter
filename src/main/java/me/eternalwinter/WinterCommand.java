package me.eternalwinter;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

public final class WinterCommand implements CommandExecutor, TabCompleter {
    private final EternalWinter plugin;
    private final WinterManager manager;

    public WinterCommand(EternalWinter plugin, WinterManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("eternalwinter.admin")) {
            sender.sendMessage(ChatColor.RED + "You don't have permission.");
            return true;
        }

        if (args.length == 0) {
            sendHelp(sender, label);
            return true;
        }

        String action = args[0].toLowerCase(Locale.ROOT);
        if (action.equals("spread")) {
            if (args.length != 2) {
                sender.sendMessage(ChatColor.RED + "Usage: /" + label + " spread <seconds>");
                return true;
            }
            int seconds;
            try { seconds = Integer.parseInt(args[1]); }
            catch (NumberFormatException ex) {
                sender.sendMessage(ChatColor.RED + "Seconds must be a whole number.");
                return true;
            }
            if (seconds < 1 || seconds > 3600) {
                sender.sendMessage(ChatColor.RED + "Interval must be between 1 and 3600 seconds.");
                return true;
            }
            manager.setSpreadInterval(seconds);
            sender.sendMessage(ChatColor.AQUA + "Biome spread interval set to " + seconds + " second(s).");
            return true;
        }
        if (action.equals("scan")) {
            if (args.length == 1 || args[1].equalsIgnoreCase("status")) {
                sender.sendMessage(ChatColor.AQUA + "Winter scan: " + ChatColor.WHITE + manager.scanStatus());
                return true;
            }
            if (args[1].equalsIgnoreCase("radius")) {
                if (args.length != 3) {
                    sender.sendMessage(ChatColor.RED + "Usage: /" + label + " scan radius <blocks>");
                    return true;
                }
                int radius;
                try { radius = Integer.parseInt(args[2]); }
                catch (NumberFormatException ex) {
                    sender.sendMessage(ChatColor.RED + "Radius must be a whole number.");
                    return true;
                }
                if (radius < 1 || radius > 30000) {
                    sender.sendMessage(ChatColor.RED + "Radius must be between 1 and 30000 blocks.");
                    return true;
                }
                World world = getSenderWorld(sender);
                if (world == null) return true;
                manager.setScanRadius(world, radius);
                sender.sendMessage(ChatColor.AQUA + "Scan radius set to " + radius + " blocks (" + (radius * 2) + " x " + (radius * 2) + " block area).");
                return true;
            }
            if (args[1].equalsIgnoreCase("start")) {
                World world = getSenderWorld(sender);
                if (world == null) return true;
                try {
                    manager.startScan(world);
                    sender.sendMessage(ChatColor.AQUA + "Background scan started around " + world.getName() + "'s world spawn. It only visits generated chunks.");
                } catch (IllegalStateException ex) {
                    sender.sendMessage(ChatColor.RED + ex.getMessage());
                }
                return true;
            }
            if (args[1].equalsIgnoreCase("pause") || args[1].equalsIgnoreCase("stop")) {
                manager.pauseScan();
                sender.sendMessage(ChatColor.YELLOW + "Background scan paused. Progress has been saved.");
                return true;
            }
            sender.sendMessage(ChatColor.RED + "Usage: /" + label + " scan <radius|start|pause|status>");
            return true;
        }
        if (action.equals("snowfall")) {
            if (args.length != 3 || !args[1].equalsIgnoreCase("infinite")
                    || !(args[2].equalsIgnoreCase("on") || args[2].equalsIgnoreCase("off"))) {
                sender.sendMessage(ChatColor.RED + "Usage: /" + label + " snowfall infinite <on|off>");
                return true;
            }
            World world = getSenderWorld(sender);
            if (world == null) return true;
            boolean enabled = args[2].equalsIgnoreCase("on");
            manager.setInfiniteSnowfall(world, enabled);
            sender.sendMessage(enabled
                    ? ChatColor.AQUA + "Infinite snowfall enabled in " + ChatColor.WHITE + world.getName() + ChatColor.AQUA + "."
                    : ChatColor.GRAY + "Infinite snowfall disabled in " + world.getName() + ". Normal weather cycle resumed.");
            return true;
        }
        if (action.equals("targetworld")) {
            if (args.length != 3) {
                sender.sendMessage(ChatColor.RED + "Usage: /" + label + " targetworld <world> <on|off>");
                return true;
            }
            World world = Bukkit.getWorld(args[1]);
            if (world == null) {
                sender.sendMessage(ChatColor.RED + "World '" + args[1] + "' is not loaded or does not exist.");
                return true;
            }
            return setWorld(sender, world, args[2]);
        }

        if (action.equals("world")) {
            if (args.length != 2) {
                sender.sendMessage(ChatColor.RED + "Usage: /" + label + " world <on|off>");
                return true;
            }
            World world = getSenderWorld(sender);
            if (world == null) return true;
            return setWorld(sender, world, args[1]);
        }

        if (action.equals("status")) {
            World world;
            if (args.length >= 2) {
                world = Bukkit.getWorld(args[1]);
                if (world == null) {
                    sender.sendMessage(ChatColor.RED + "World '" + args[1] + "' is not loaded or does not exist.");
                    return true;
                }
            } else {
                world = getSenderWorld(sender);
                if (world == null) return true;
            }
            String state = manager.isWinter(world.getName()) ? ChatColor.AQUA + "WINTER"
                    : manager.isThawing(world.getName()) ? ChatColor.GOLD + "THAWING"
                    : ChatColor.GRAY + "OFF";
            sender.sendMessage(ChatColor.YELLOW + world.getName() + ChatColor.GRAY + ": " + state
                    + ChatColor.GRAY + " | tracked blocks: " + manager.getTrackedBlockCount(world.getName()));
            return true;
        }

        if (action.equals("on") || action.equals("off")) {
            World world = getSenderWorld(sender);
            if (world == null) return true;
            return setWorld(sender, world, action);
        }

        sendHelp(sender, label);
        return true;
    }

    private boolean setWorld(CommandSender sender, World world, String action) {
        String normalized = action.toLowerCase(Locale.ROOT);
        if (normalized.equals("on")) {
            manager.enable(world);
            sender.sendMessage(ChatColor.AQUA + "Winter enabled in " + ChatColor.WHITE + world.getName()
                    + ChatColor.AQUA + ". Loaded chunks will convert gradually as players explore.");
            return true;
        }
        if (normalized.equals("off")) {
            manager.disable(world);
            if (manager.isThawing(world.getName())) {
                sender.sendMessage(ChatColor.GOLD + "Winter disabled in " + world.getName() + ". Tracked snow and ice will thaw gradually.");
            } else {
                sender.sendMessage(ChatColor.GRAY + "Winter disabled in " + world.getName() + ".");
            }
            return true;
        }
        sender.sendMessage(ChatColor.RED + "Choose 'on' or 'off'.");
        return true;
    }

    private World getSenderWorld(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(ChatColor.RED + "Console must specify a world: /winter targetworld <world> <on|off>.");
            return null;
        }
        return player.getWorld();
    }

    private void sendHelp(CommandSender sender, String label) {
        sender.sendMessage(ChatColor.AQUA + "EternalWinter commands:");
        sender.sendMessage(ChatColor.WHITE + "/" + label + " on|off " + ChatColor.GRAY + "- current world");
        sender.sendMessage(ChatColor.WHITE + "/" + label + " world on|off " + ChatColor.GRAY + "- current world");
        sender.sendMessage(ChatColor.WHITE + "/" + label + " targetworld <world> on|off " + ChatColor.GRAY + "- named world");
        sender.sendMessage(ChatColor.WHITE + "/" + label + " status [world]");
        sender.sendMessage(ChatColor.WHITE + "/" + label + " spread <seconds> " + ChatColor.GRAY + "- biome spread interval");
        sender.sendMessage(ChatColor.WHITE + "/" + label + " scan radius <blocks> | start | pause | status");
        sender.sendMessage(ChatColor.WHITE + "/" + label + " snowfall infinite on|off " + ChatColor.GRAY + "- current world");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return filter(Arrays.asList("on", "off", "world", "targetworld", "status", "snowfall", "scan", "spread"), args[0]);
        if (args.length == 2 && args[0].equalsIgnoreCase("spread")) return filter(Arrays.asList("1", "2", "5", "10", "30"), args[1]);
        if (args.length == 2 && args[0].equalsIgnoreCase("scan")) return filter(Arrays.asList("radius", "start", "pause", "status"), args[1]);
        if (args.length == 3 && args[0].equalsIgnoreCase("scan") && args[1].equalsIgnoreCase("radius")) return filter(Arrays.asList("500", "1000", "2000", "4000"), args[2]);
        if (args.length == 2 && args[0].equalsIgnoreCase("snowfall")) return filter(Arrays.asList("infinite"), args[1]);
        if (args.length == 3 && args[0].equalsIgnoreCase("snowfall") && args[1].equalsIgnoreCase("infinite")) return filter(Arrays.asList("on", "off"), args[2]);
        if (args.length == 2 && args[0].equalsIgnoreCase("world")) return filter(Arrays.asList("on", "off"), args[1]);
        if (args.length == 2 && (args[0].equalsIgnoreCase("targetworld") || args[0].equalsIgnoreCase("status"))) {
            return filter(Bukkit.getWorlds().stream().map(World::getName).collect(Collectors.toList()), args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("targetworld")) return filter(Arrays.asList("on", "off"), args[2]);
        return new ArrayList<>();
    }

    private List<String> filter(List<String> options, String token) {
        String lower = token.toLowerCase(Locale.ROOT);
        return options.stream().filter(option -> option.toLowerCase(Locale.ROOT).startsWith(lower)).collect(Collectors.toList());
    }
}