package io.canvasmc.canvas.compat;

import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.suggestion.Suggestions;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import io.papermc.paper.connection.PlayerConnection;
import java.util.concurrent.CompletableFuture;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.Messenger;
import org.jspecify.annotations.Nullable;

/** Runs calls into plugins on the main thread when the plugin is legacy. */
public final class LegacyCallbacks {
    private LegacyCallbacks() {}

    public interface ThrowingSupplier<T, E extends Exception> {
        T get() throws E;
    }

    public static void run(final @Nullable Plugin plugin, final Runnable task) {
        if (MainThread.isActive() && MainThread.isLegacy(plugin)) {
            MainThread.runSharing(task, () -> counted(plugin.getName(), task));
        } else {
            task.run();
        }
    }

    /** For {@link PauseStats}. */
    private static void counted(final @Nullable String plugin, final Runnable task) {
        final String before = PauseStats.begin(plugin);
        try {
            task.run();
        } finally {
            PauseStats.end(before);
        }
    }

    /** For callbacks that come without a plugin, the class loader tells who wrote them. */
    public static void runCode(final Object callback, final Runnable task) {
        if (MainThread.isActive() && LegacyPlugins.isLegacyCode(callback)) {
            MainThread.runSharing(callback, () -> counted(PauseStats.pluginOf(callback.getClass()), task));
        } else {
            task.run();
        }
    }

    /** Runs the task on the main thread, in the region of a block position. */
    public static void runAt(final org.bukkit.World world, final int blockX, final int blockZ, final Runnable task) {
        MainThread.runSharing("callback at a place", () -> {
            final Object previous = MainThread.enter(world, blockX, blockZ);
            try {
                task.run();
            } finally {
                MainThread.exit(previous);
            }
        });
    }

    public static <T, E extends Exception> T call(final boolean legacy, final ThrowingSupplier<T, E> task) throws E {
        return legacy ? LegacyCallbacks.<T, E>call("server command", null, task) : task.get();
    }

    /** Makes the plugin object. Its constructor runs before the plugin is known, and on Paper it runs on the main thread like all else. */
    public static <T, E extends Exception> T create(final io.papermc.paper.plugin.configuration.PluginMeta meta, final ThrowingSupplier<T, E> task) throws E {
        return LegacyPlugins.isLegacy(meta) && Thread.currentThread() instanceof ca.spottedleaf.moonrise.common.util.TickThread
            ? LegacyCallbacks.<T, E>call("plugin constructor", meta.getName(), task) : task.get();
    }

    @SuppressWarnings("unchecked")
    private static <T, E extends Exception> T call(final String source, final @Nullable String plugin, final ThrowingSupplier<T, E> task) throws E {
        final Object[] result = new Object[1];
        final Exception[] thrown = new Exception[1];
        MainThread.runSharing(source, () -> {
            final String before = PauseStats.begin(plugin);
            try {
                result[0] = task.get();
            } catch (final Exception ex) {
                thrown[0] = ex;
            } finally {
                PauseStats.end(before);
            }
        });
        if (thrown[0] != null) {
            // only E or unchecked exceptions can come out of get()
            throw (E) thrown[0];
        }
        return (T) result[0];
    }

    /** Whether the command this context runs, or completes, belongs to a legacy plugin. */
    public static boolean isLegacyCommand(final CommandContext<?> context) {
        if (!MainThread.isActive() || context.getNodes().isEmpty()) {
            return false;
        }
        return isLegacyCommand(registered(context.getNodes().get(0).getNode()), context.getCommand());
    }

    /** Commands are parsed with copies of the nodes, which don't know whose command they are. This finds the registered one. */
    static com.mojang.brigadier.tree.CommandNode<?> registered(final com.mojang.brigadier.tree.CommandNode<?> node) {
        if ((Object) node instanceof BukkitCommandNode || node.wrappedCached != null || node.apiCommandMeta != null) {
            return node;
        }
        final com.mojang.brigadier.tree.CommandNode<?> found = net.minecraft.server.MinecraftServer.getServer().getCommands().upstreamDispatcher.getRoot().getChild(node.getName());
        return found == null ? node : found;
    }

    /** The command behind a registered node, if it is not one of brigadier. */
    static @Nullable Command bukkitCommand(final com.mojang.brigadier.tree.CommandNode<?> node) {
        final Object original = (Object) node instanceof BukkitCommandNode ? node : node.wrappedCached;
        return original instanceof BukkitCommandNode bukkit ? bukkit.getBukkitCommand() : null;
    }

    private static @Nullable String commandPlugin(final com.mojang.brigadier.tree.CommandNode<?> root, final @Nullable Object executor) {
        final Command command = bukkitCommand(root);
        if (command != null) {
            return command instanceof PluginIdentifiableCommand owned ? owned.getPlugin().getName() : PauseStats.pluginOf(command.getClass());
        }
        return root.apiCommandMeta != null ? root.apiCommandMeta.pluginMeta().getName()
            : executor == null ? null : PauseStats.pluginOf(executor.getClass());
    }

    /** Runs a command, on the main thread if it belongs to a legacy plugin. */
    public static <T, E extends Exception> T command(final CommandContext<?> context, final ThrowingSupplier<T, E> task) throws E {
        if (!isLegacyCommand(context)) {
            return task.get();
        }
        final com.mojang.brigadier.tree.CommandNode<?> root = registered(context.getNodes().get(0).getNode());
        return LegacyCallbacks.<T, E>call("/" + root.getName(), commandPlugin(root, context.getCommand()), task);
    }

    public static boolean isLegacyCommand(final com.mojang.brigadier.tree.CommandNode<?> root, final @Nullable Object executor) {
        final Command command = bukkitCommand(root);
        if (command != null) {
            return command instanceof PluginIdentifiableCommand owned
                ? MainThread.isLegacy(owned.getPlugin())
                : LegacyPlugins.isLegacyCode(command);
        }
        return root.apiCommandMeta != null
            ? LegacyPlugins.isLegacy(root.apiCommandMeta.pluginMeta())
            : LegacyPlugins.isLegacyCode(executor);
    }

    /** Suggestion providers of legacy commands run on the main thread, like their executors. */
    public static CompletableFuture<Suggestions> suggest(final ParseResults<?> parse, final java.util.function.Supplier<CompletableFuture<Suggestions>> compute) {
        CommandContextBuilder<?> context = parse.getContext();
        while (context.getChild() != null) {
            context = context.getChild();
        }
        final boolean legacy = MainThread.isActive() && !context.getNodes().isEmpty()
            && isLegacyCommand(registered(context.getNodes().get(0).getNode()), registeredExecutor(context));
        return LegacyCallbacks.<CompletableFuture<Suggestions>, RuntimeException>call(legacy, compute::get);
    }

    /** The nodes for suggestions only have a placeholder as their executor. */
    private static @Nullable Object registeredExecutor(final CommandContextBuilder<?> context) {
        if (!((Object) context.getRootNode() instanceof com.mojang.brigadier.tree.RootCommandNode)) {
            return context.getCommand();
        }
        com.mojang.brigadier.tree.CommandNode<?> node = net.minecraft.server.MinecraftServer.getServer().getCommands().upstreamDispatcher.getRoot();
        for (final com.mojang.brigadier.context.ParsedCommandNode<?> parsed : context.getNodes()) {
            node = node.getChild(parsed.getNode().getName());
            if (node == null) {
                return context.getCommand();
            }
        }
        return node.getCommand();
    }

    /** The messenger is API code and cannot do this itself. */
    public static void pluginMessage(final Messenger messenger, final PlayerConnection source, final String channel, final byte[] data) {
        final boolean legacy = MainThread.isActive()
            && messenger.getIncomingChannelRegistrations(channel).stream().anyMatch(r -> MainThread.isLegacy(r.getPlugin()));
        if (legacy) {
            MainThread.runSharing("plugin message", () -> messenger.dispatchIncomingMessage(source, channel, data));
        } else {
            messenger.dispatchIncomingMessage(source, channel, data);
        }
    }
}
