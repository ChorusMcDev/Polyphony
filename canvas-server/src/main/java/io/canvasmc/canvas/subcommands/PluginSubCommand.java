package io.canvasmc.canvas.subcommands;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import io.canvasmc.canvas.commands.SubCommand;
import io.canvasmc.canvas.status.StatusView;
import java.util.Arrays;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.network.chat.Component;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import static net.minecraft.commands.Commands.argument;

public class PluginSubCommand implements SubCommand {

    @Override
    public String getDescription() {
        return "Shows how a plugin runs and how long it made regions wait: /polyphony plugin <name>";
    }

    @Override
    public LiteralArgumentBuilder<CommandSourceStack> construct(final LiteralArgumentBuilder<CommandSourceStack> base, final CommandBuildContext buildContext) {
        return base.executes(context -> {
            context.getSource().sendFailure(Component.literal("Which one? /polyphony plugin <name>"));
            return 0;
        }).then(argument("name", net.minecraft.commands.arguments.StringArgument.greedyString())
            .suggests((context, builder) -> SuggestionContext.suggest(
                Arrays.stream(Bukkit.getPluginManager().getPlugins()).map(Plugin::getName), builder))
            .executes(context -> {
                StatusView.plugin(context.getSource().getBukkitSender(), StringArgumentType.getString(context, "name"));
                return Command.SINGLE_SUCCESS;
            }));
    }

    @Override
    public boolean isAllowedSelfCommand() {
        return false; // such a plain name belongs to plugins
    }

    @Override
    public String getName() {
        return "plugin";
    }
}
