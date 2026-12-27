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
                    + ChatColor.GRAY + " | tracked blocks: " + manager.getTrackedBlockCount(world.getName())
                    + " in " + manager.getTrackedChunkCount(world.getName()) + " chunks"
                    + " | melt queue: " + manager.getMeltRemaining(world.getName()) + " chunks");
            return true;
        }

        if (action.equals("melt")) {
            return melt(sender, label, args);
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
            sender.sendMessage(ChatColor.AQUA + "Winter enabled in world " + ChatColor.WHITE + world.getName() + ChatColor.AQUA + ".");
            return true;
        }
        if (normalized.equals("off")) {
            manager.disable(world);
            if (manager.isThawing(world.getName())) {
                sender.sendMessage(ChatColor.GOLD + "Winter disabled in " + world.getName() + ". Thawing "
                        + manager.getTrackedBlockCount(world.getName()) + " tracked blocks now.");
            } else {
                sender.sendMessage(ChatColor.GRAY + "Winter disabled in " + world.getName()
                        + ". No tracked blocks left; if snow or ice remains, see /winter melt.");
            }
            return true;
        }
        sender.sendMessage(ChatColor.RED + "Choose 'on' or 'off'.");
        return true;
    }

    private boolean melt(CommandSender sender, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(ChatColor.RED + "/" + label + " melt can only be used in game.");
            return true;
        }
        int radius = 0;
        if (args.length >= 2) {
            try {
                radius = Integer.parseInt(args[1]);
            } catch (NumberFormatException ignored) {
                radius = 0;
            }
        }
        if (radius < 1 || radius > 32) {
            sender.sendMessage(ChatColor.RED + "Usage: /" + label + " melt <radius 1-32 chunks> confirm");
            return true;
        }
        World world = player.getWorld();
        if (manager.isWinter(world.getName())) {
            sender.sendMessage(ChatColor.RED + "Turn winter off in this world first.");
            return true;
        }
        if (args.length < 3 || !args[2].equalsIgnoreCase("confirm")) {
            sender.sendMessage(ChatColor.GOLD + "This removes ALL surface snow layers and ice in warm biomes within "
                    + radius + " chunks, including player-placed ones. Back up first, then run: /"
                    + label + " melt " + radius + " confirm");
            return true;
        }
        int queued = manager.queueMelt(world, player.getLocation().getChunk(), radius);
        sender.sendMessage(ChatColor.GOLD + "Melting " + queued + " chunks...");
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
        sender.sendMessage(ChatColor.WHITE + "/" + label + " melt <radius> confirm " + ChatColor.GRAY + "- remove leftover snow/ice");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return filter(Arrays.asList("on", "off", "world", "targetworld", "status", "melt"), args[0]);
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
