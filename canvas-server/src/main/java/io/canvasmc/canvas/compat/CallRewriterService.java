package io.canvasmc.canvas.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.entrypoint.classloader.BytecodeModifyingURLClassLoader;
import io.papermc.paper.plugin.provider.classloader.PluginCallRewriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLClassLoader;
import java.util.function.BiConsumer;

/** Lets the plugin class loaders, some of which live in the API, reach {@link CallRewriter}. */
public final class CallRewriterService implements PluginCallRewriter {
    @Override
    public byte[] rewrite(final PluginMeta meta, final byte[] bytes, final BiConsumer<String, byte[]> define) {
        // decided from the description: the Plugin does not exist yet while its main class is being loaded
        return LegacyPlugins.isLegacy(meta) ? CallRewriter.rewrite(bytes, define) : bytes;
    }

    @Override
    public URLClassLoader libraries(final PluginMeta meta, final URLClassLoader loader) {
        if (loader == null || !LegacyPlugins.isLegacy(meta)) {
            return loader;
        }
        final URLClassLoader rewriting = new BytecodeModifyingURLClassLoader(loader.getURLs(), loader.getParent(), CallRewriter::rewrite);
        try {
            loader.close(); // nothing was loaded from it yet
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return rewriting;
    }
}
