package io.canvasmc.canvas.status;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The look of Polyphony's own commands: the colours of the logo, and how numbers are written. */
public final class Theme {
    public static final TextColor TITLE = TextColor.color(0xF7EFC4);
    public static final TextColor VALUE = TextColor.color(0xF7EFC4);
    public static final TextColor LABEL = TextColor.color(0xB98AE0);
    public static final TextColor TEXT = TextColor.color(0xEAB8EE);
    public static final TextColor MUTED = TextColor.color(0x9C6BC9);
    // only for how good a number is, and never without the number
    public static final TextColor GOOD = TextColor.color(0x7BD88F);
    public static final TextColor WARN = TextColor.color(0xFFC940);
    public static final TextColor BAD = TextColor.color(0xFF6B6B);

    private static final Logger LOGGER = LoggerFactory.getLogger("Polyphony");

    /** Collecting the numbers of many regions takes some milliseconds, which no tick should pay. */
    private static final ExecutorService WORKER = worker();

    private Theme() {}

    private static ExecutorService worker() {
        final ThreadPoolExecutor ret = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(64),
            task -> Thread.ofPlatform().daemon().name("Polyphony status").unstarted(task), new ThreadPoolExecutor.DiscardPolicy());
        ret.allowCoreThreadTimeOut(true);
        return ret;
    }

    /**
     * Players and the console get their answer from another thread. Everyone else, such as RCON or a plugin that collects the output, only
     * listens until the command returns.
     */
    static void answer(final CommandSender sender, final Supplier<List<Component>> lines) {
        if (!isPerson(sender)) {
            send(sender, lines.get());
            return;
        }
        WORKER.execute(() -> {
            try {
                send(sender, lines.get());
            } catch (final Throwable thrown) {
                LOGGER.error("Could not collect the numbers for {}", sender.getName(), thrown);
                sender.sendMessage(Component.text("Something went wrong, the log has the details.", BAD));
            }
        });
    }

    static boolean isPerson(final CommandSender sender) {
        return sender instanceof Player || sender instanceof ConsoleCommandSender;
    }

    private static void send(final CommandSender sender, final List<Component> lines) {
        if (sender instanceof Player) {
            sender.sendMessage(Component.join(JoinConfiguration.newlines(), lines)); // nothing gets in between
        } else {
            lines.forEach(sender::sendMessage);
        }
    }

    public static Component title(final String text) {
        return Component.text(text, TITLE, TextDecoration.BOLD);
    }

    public static Component label(final String text) {
        return Component.text(text, LABEL);
    }

    public static Component value(final Object value) {
        return Component.text(String.valueOf(value), VALUE);
    }

    public static Component text(final String text) {
        return Component.text(text, TEXT);
    }

    public static Component muted(final String text) {
        return Component.text(text, MUTED);
    }

    public static Component line(final Component... parts) {
        final TextComponent.Builder builder = Component.text();
        for (final Component part : parts) {
            builder.append(part);
        }
        return builder.build();
    }

    /** "1 region", "2 regions" */
    public static Component count(final long count, final String one) {
        return line(value(String.format(Locale.ROOT, "%,d", count)), text(" " + one + (count == 1 ? "" : "s")));
    }

    /** @param target how many ticks per second it should be */
    static Component perSecond(final double tps, final double target) {
        final double part = tps / target;
        return Component.text(decimal(tps), part >= 0.9 ? GOOD : part >= 0.8 ? WARN : BAD);
    }

    /** What the colour of a TPS says, in words. Empty if all is well. */
    static Component verdict(final double tps, final double target) {
        final double part = tps / target;
        return part >= 0.9 ? Component.empty() : part >= 0.8 ? Component.text(" (a bit slow)", WARN) : Component.text(" (too slow)", BAD);
    }

    /** @param budget how many milliseconds a tick may take */
    static Component tickTime(final double millis, final double budget) {
        return Component.text(decimal(millis), millis < budget * 0.8 ? GOOD : millis < budget ? WARN : BAD);
    }

    static Component percent(final double part, final double warn, final double bad) {
        return Component.text(percent(part), part < warn ? GOOD : part < bad ? WARN : BAD);
    }

    static String percent(final double part) {
        return part > 0 && part < 0.001 ? "under 0.1%" : decimal(part * 100.0) + "%";
    }

    public static String duration(final long nanos) {
        final double millis = nanos / 1.0E6;
        return millis >= 1000.0 ? decimal(millis / 1000.0) + " s" : millis >= 0.05 || nanos == 0L ? decimal(millis) + " ms" : "under 0.1 ms";
    }

    static String decimal(final double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
