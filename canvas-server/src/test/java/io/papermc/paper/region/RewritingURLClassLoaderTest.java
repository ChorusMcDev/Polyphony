package io.papermc.paper.region;

import io.canvasmc.canvas.compat.RewritingURLClassLoader;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Normal
class RewritingURLClassLoaderTest {

    @TempDir
    Path folder;

    private URL jar(final String file, final String name) throws IOException {
        final ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        writer.visitEnd();
        final Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_TITLE, file);
        final Path path = this.folder.resolve(file);
        try (OutputStream out = Files.newOutputStream(path); JarOutputStream jar = new JarOutputStream(out, manifest)) {
            jar.putNextEntry(new JarEntry(name + ".class"));
            jar.write(writer.toByteArray());
        }
        return path.toUri().toURL();
    }

    /** AxGraves and others delete the jars of their libraries while they still use them. */
    @Test
    void loadsFromDeletedJars() throws Exception {
        final URL[] urls = {this.jar("first one+.jar", "one/First"), this.jar("second.jar", "two/Second")};
        try (RewritingURLClassLoader loader = new RewritingURLClassLoader(urls, this.getClass().getClassLoader())) {
            loader.loadClass("two.Second");
            Files.delete(this.folder.resolve("first one+.jar"));
            Files.delete(this.folder.resolve("second.jar"));
            assertEquals("first one+.jar", loader.loadClass("one.First").getPackage().getImplementationTitle());
        }
    }

    @Test
    void usesTheNewJarAfterClosing() throws Exception {
        final URL[] urls = {this.jar("addon.jar", "one/First")};
        final RewritingURLClassLoader old = new RewritingURLClassLoader(urls, this.getClass().getClassLoader());
        old.loadClass("one.First");
        old.close();
        assertThrows(ClassNotFoundException.class, () -> old.loadClass("two.Second"));
        this.jar("addon.jar", "two/Second");
        try (RewritingURLClassLoader loader = new RewritingURLClassLoader(urls, this.getClass().getClassLoader())) {
            loader.loadClass("two.Second");
            assertThrows(ClassNotFoundException.class, () -> loader.loadClass("one.First"));
        }
    }
}
