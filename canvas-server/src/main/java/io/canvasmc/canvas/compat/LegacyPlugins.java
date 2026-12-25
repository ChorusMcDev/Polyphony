package io.canvasmc.canvas.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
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
            final File file = ConfigNames.server().toFile();
            return !file.isFile() || YamlConfiguration.loadConfiguration(file).getBoolean("compatibility.enabled", true);
        }
    }

    public static boolean enabled() {
        return Enabled.VALUE;
    }

    /** The switches for finding out where a problem comes from, for {@code /polyphony status}. */
    public static java.util.Map<String, Boolean> switches() {
        final java.util.Map<String, Boolean> ret = new java.util.LinkedHashMap<>();
        ret.put("Events stop only their own region (polyphony.ownRegionEvents)", MainThread.OWN_REGION_EVENTS);
        ret.put("Plugin timers stop only regions they touch (polyphony.singleRegionPauses)", MainThread.SINGLE_REGIONS);
        ret.put("Statistics file pauses.tsv (polyphony.pauseStats)", PauseStats.ENABLED);
        return ret;
    }

    public static boolean isLegacy(final @Nullable PluginMeta meta) {
        return meta != null && (!meta.isFoliaSupported() || needed(meta) != null) && enabled();
    }

    /** Names of the plugins that are legacy, also under the names of other plugins that they stand in for, each with its own name. */
    private static final Map<String, String> LEGACY_NAMES = new ConcurrentHashMap<>();
    /** Plugins that support Folia, but need a legacy one, with the name of that. */
    private static final Map<String, String> NEEDING = new ConcurrentHashMap<>();
    /** Only hands the calls on to another plugin, so it does not matter in which mode it runs. */
    private static final Set<String> GO_BETWEENS = Set.of("Vault");

    /**
     * Looks through plugins before any of them is made. One that cannot run without a legacy plugin becomes legacy too: it calls that plugin's
     * code directly, and may find out from it whether this is Folia. WorldGuard does so with FastAsyncWorldEdit, and then uses the scheduler
     * of Paper.
     */
    public static void resolve(final Collection<? extends PluginMeta> metas) {
        final List<PluginMeta> open = new ArrayList<>();
        for (final PluginMeta meta : metas) {
            if (meta.isFoliaSupported()) {
                open.add(meta);
            } else {
                addLegacy(meta);
            }
        }
        // until nothing changes, as the plugin that is needed may itself need a legacy one
        while (open.removeIf(meta -> {
            for (final String name : meta.getPluginDependencies()) {
                final String legacy = LEGACY_NAMES.get(name);
                if (legacy != null && !GO_BETWEENS.contains(name)) {
                    NEEDING.put(meta.getName(), legacy);
                    addLegacy(meta);
                    return true;
                }
            }
            return false;
        }));
    }

    private static void addLegacy(final PluginMeta meta) {
        meta.getProvidedPlugins().forEach(name -> LEGACY_NAMES.put(name, meta.getName()));
        LEGACY_NAMES.put(meta.getName(), meta.getName());
    }

    /** The legacy plugin because of which this one is legacy, although it supports Folia. */
    public static @Nullable String needed(final PluginMeta meta) {
        return NEEDING.isEmpty() ? null : NEEDING.get(meta.getName());
    }

    /** Whether a callback object was written by a legacy plugin, for places that are not told which plugin gave it. */
    public static boolean isLegacyCode(final @Nullable Object callback) {
        if (callback == null) {
            return false;
        }
        // a plugin may load addons with class loaders of its own, below the one it has from us
        for (ClassLoader loader = callback.getClass().getClassLoader(); loader != null; loader = loader.getParent()) {
            if (loader instanceof ConfiguredPluginClassLoader plugin) {
                return isLegacy(plugin.getConfiguration());
            }
            if (loader instanceof RewritingURLClassLoader) {
                return enabled(); // only legacy plugins get one
            }
        }
        return false;
    }

    /**
     * Whether a legacy plugin asked for something that calls back later. With a future the callback is one of the API itself, then only the
     * stack tells who asked.
     */
    public static boolean isLegacyCaller(final @Nullable Object callback) {
        if (isLegacyCode(callback)) {
            return true;
        }
        if (callback != null && callback.getClass().getClassLoader() instanceof ConfiguredPluginClassLoader) {
            return false;
        }
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
            .map(frame -> frame.getDeclaringClass().getClassLoader())
            .filter(loader -> loader instanceof ConfiguredPluginClassLoader || loader instanceof RewritingURLClassLoader)
            .findFirst()
            .map(loader -> !(loader instanceof ConfiguredPluginClassLoader plugin) || isLegacy(plugin.getConfiguration()))
            .orElse(false));
    }

    public static void register(final Plugin plugin) {
        if (isLegacy(plugin.getPluginMeta())) {
            if (PLUGINS.isEmpty()) {
                CallSites.warmUp();
            }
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
