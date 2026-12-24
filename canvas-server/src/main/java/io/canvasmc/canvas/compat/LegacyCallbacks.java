package io.canvasmc.canvas.compat;

import com.mojang.brigadier.CommandDispatcher;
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
            MainThread.run(task);
        } else {
            task.run();
        }
    }

    /** For callbacks that come without a plugin, the class loader tells who wrote them. */
    public static void runCode(final Object callback, final Runnable task) {
        if (MainThread.isActive() && LegacyPlugins.isLegacyCode(callback)) {
            MainThread.run(task);
        } else {
            task.run();
        }
    }

    /** Runs the task on the main thread, in the region of a block position. */
    public static void runAt(final org.bukkit.World world, final int blockX, final int blockZ, final Runnable task) {
        MainThread.run(() -> {
            final Object previous = MainThread.enter(world, blockX, blockZ);
            try {
                task.run();
            } finally {
                MainThread.exit(previous);
            }
        });
    }

    @SuppressWarnings("unchecked")
    public static <T, E extends Exception> T call(final boolean legacy, final ThrowingSupplier<T, E> task) throws E {
        if (!legacy) {
            return task.get();
        }
        final Object[] result = new Object[1];
        final Exception[] thrown = new Exception[1];
        MainThread.run(() -> {
            try {
                result[0] = task.get();
            } catch (final Exception ex) {
                thrown[0] = ex;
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
        return isLegacyCommand(context.getNodes().get(0).getNode(), context.getCommand());
    }

    public static boolean isLegacyCommand(final com.mojang.brigadier.tree.CommandNode<?> root, final @Nullable Object executor) {
        if (root instanceof BukkitCommandNode node) {
            final Command command = node.getBukkitCommand();
            return command instanceof PluginIdentifiableCommand owned
                ? MainThread.isLegacy(owned.getPlugin())
                : LegacyPlugins.isLegacyCode(command);
        }
        return root.apiCommandMeta != null
            ? LegacyPlugins.isLegacy(root.apiCommandMeta.pluginMeta())
            : LegacyPlugins.isLegacyCode(executor);
    }

    /** Suggestion providers of legacy commands run on the main thread, like their executors. */
    public static <S> CompletableFuture<Suggestions> suggest(final CommandDispatcher<S> dispatcher, final ParseResults<S> parse, final int cursor) {
        CommandContextBuilder<S> context = parse.getContext();
        while (context.getChild() != null) {
            context = context.getChild();
        }
        final boolean legacy = MainThread.isActive() && !context.getNodes().isEmpty()
            && isLegacyCommand(context.getNodes().get(0).getNode(), context.getCommand());
        return LegacyCallbacks.<CompletableFuture<Suggestions>, RuntimeException>call(legacy, () -> dispatcher.getCompletionSuggestions(parse, cursor));
    }

    public static <S> CompletableFuture<Suggestions> suggest(final CommandDispatcher<S> dispatcher, final ParseResults<S> parse) {
        return suggest(dispatcher, parse, parse.getReader().getTotalLength());
    }

    /** The messenger is API code and cannot do this itself. */
    public static void pluginMessage(final Messenger messenger, final PlayerConnection source, final String channel, final byte[] data) {
        final boolean legacy = MainThread.isActive()
            && messenger.getIncomingChannelRegistrations(channel).stream().anyMatch(r -> MainThread.isLegacy(r.getPlugin()));
        if (legacy) {
            MainThread.run(() -> messenger.dispatchIncomingMessage(source, channel, data));
        } else {
            messenger.dispatchIncomingMessage(source, channel, data);
        }
    }

    /**
     * Paper completes API futures on the main thread. Call this on a future before handing it out, so callbacks added by legacy code
     * run there too. Does nothing when the caller is not the main thread.
     */
    public static <T> CompletableFuture<T> completeOnMain(final CompletableFuture<T> future) {
        if (!MainThread.isActive() || !MainThread.isPrimary()) {
            return future;
        }
        final CompletableFuture<T> ret = new CompletableFuture<>();
        future.whenComplete((value, thrown) -> MainThread.run(() -> {
            if (thrown != null) {
                ret.completeExceptionally(thrown);
            } else {
                ret.complete(value);
            }
        }));
        return ret;
    }
}
