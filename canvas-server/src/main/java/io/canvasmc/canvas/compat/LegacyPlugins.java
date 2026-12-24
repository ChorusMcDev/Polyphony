package io.canvasmc.canvas.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import java.io.File;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;

/** Which plugins run in compatibility mode. */
public final class LegacyPlugins {
    private static final Set<Plugin> PLUGINS = ConcurrentHashMap.newKeySet();

    private LegacyPlugins() {}

    /**
     * Read straight from the file: plugin jars are checked before GlobalConfiguration may be loaded safely. The option is declared
     * there, and a change needs a restart.
     */
    private static final class Enabled {
        private static final boolean VALUE = read();

        private static boolean read() {
            final File file = new File("config/canvas-server.yml");
            return !file.isFile() || YamlConfiguration.loadConfiguration(file).getBoolean("compatibility.enabled", true);
        }
    }

    public static boolean enabled() {
        return Enabled.VALUE;
    }

    public static boolean isLegacy(final @Nullable PluginMeta meta) {
        return meta != null && !meta.isFoliaSupported() && enabled();
    }

    /** Whether a callback object was written by a legacy plugin, for places that are not told which plugin gave it. */
    public static boolean isLegacyCode(final @Nullable Object callback) {
        return callback != null
            && callback.getClass().getClassLoader() instanceof ConfiguredPluginClassLoader loader
            && isLegacy(loader.getConfiguration());
    }

    public static void register(final Plugin plugin) {
        if (isLegacy(plugin.getPluginMeta())) {
            PLUGINS.add(plugin);
        }
    }

    public static void unregister(final Plugin plugin) {
        PLUGINS.remove(plugin);
    }

    public static boolean any() {
        return !PLUGINS.isEmpty();
    }
}
