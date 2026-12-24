package io.canvasmc.canvas.compat;

import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import java.util.Set;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import org.bukkit.command.PluginIdentifiableCommand;

/** Server commands that only work like on Paper when they run on the main thread. */
public final class VanillaCommands {
    /** Commands that are only registered for legacy plugins. */
    private static final Set<String> LEGACY_ONLY = Set.of("compute", "function", "item", "reload", "return", "schedule", "tick");
    /** Commands that touch entities, blocks or global state. The others, chat for example, never pause the regions. */
    private static final Set<String> PAUSING = Set.of(
        "advancement", "attribute", "ban", "ban-ip", "banlist", "bossbar", "clear", "clone", "compute", "damage", "data", "datapack",
        "defaultgamemode", "deop", "dialog", "difficulty", "effect", "enchant", "execute", "experience", "fill", "fillbiome", "forceload",
        "function", "gamemode", "gamerule", "give", "item", "kick", "kill", "loot", "op", "paper", "pardon", "pardon-ip", "particle",
        "place", "playsound", "posteffect", "recipe", "reload", "restart", "return", "ride", "rl", "rotate", "save-all", "save-off", "save-on",
        "schedule", "scoreboard", "setblock", "setspawn", "setworldspawn", "spectate", "spigot", "spreadplayers", "stopsound", "summon",
        "swing", "tag", "team", "teleport", "tellraw", "tick", "time", "title", "tp", "transfer", "waypoint", "weather", "whitelist",
        "worldborder", "xp");

    private VanillaCommands() {}

    /** @return whether the command was handled here: refused, or run on the main thread */
    public static boolean intercept(final ParseResults<CommandSourceStack> command, final Runnable perform) {
        if (command.getContext().getNodes().isEmpty()) {
            return false;
        }
        final CommandNode<CommandSourceStack> node = command.getContext().getNodes().get(0).getNode();
        if ((Object) node instanceof BukkitCommandNode bukkit && bukkit.getBukkitCommand() instanceof PluginIdentifiableCommand) {
            return false;
        }
        if (node.apiCommandMeta != null && !node.getName().endsWith("paper")) {
            return false; // a plugin's own command, those are handled by their executor
        }
        final String name = node.getName().substring(node.getName().indexOf(':') + 1);
        if (!MainThread.isActive()) {
            if (!LEGACY_ONLY.contains(name)) {
                return false;
            }
            command.getContext().getSource().sendFailure(Component.literal("/" + name + " only works while a plugin without Folia support is loaded"));
            return true;
        }
        if (!PAUSING.contains(name)) {
            return false;
        }
        MainThread.run(perform);
        return true;
    }
}
