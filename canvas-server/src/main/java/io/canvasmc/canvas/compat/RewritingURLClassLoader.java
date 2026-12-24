package io.canvasmc.canvas.compat;

import io.papermc.paper.plugin.entrypoint.classloader.BytecodeModifyingURLClassLoader;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLStreamHandlerFactory;

/**
 * What a legacy plugin gets where it asks for a {@link URLClassLoader}, to load addons for example. {@link CallRewriter} puts it in, also
 * as the superclass of the plugin's own class loaders.
 */
public class RewritingURLClassLoader extends BytecodeModifyingURLClassLoader {
    static {
        ClassLoader.registerAsParallelCapable();
    }

    public RewritingURLClassLoader(final URL[] urls) {
        this(urls, ClassLoader.getSystemClassLoader());
    }

    public RewritingURLClassLoader(final URL[] urls, final ClassLoader parent) {
        this(null, urls, parent, null);
    }

    public RewritingURLClassLoader(final URL[] urls, final ClassLoader parent, final URLStreamHandlerFactory factory) {
        this(null, urls, parent, factory);
    }

    public RewritingURLClassLoader(final String name, final URL[] urls, final ClassLoader parent) {
        this(name, urls, parent, null);
    }

    public RewritingURLClassLoader(final String name, final URL[] urls, final ClassLoader parent, final URLStreamHandlerFactory factory) {
        super(name, urls, parent, factory, CallRewriter.canCallUs(parent) ? CallRewriter::rewrite : (bytes, _) -> bytes);
    }

    public static URLClassLoader newInstance(final URL[] urls) {
        return new RewritingURLClassLoader(urls);
    }

    public static URLClassLoader newInstance(final URL[] urls, final ClassLoader parent) {
        return new RewritingURLClassLoader(urls, parent);
    }
}
