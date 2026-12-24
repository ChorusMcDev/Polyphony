package io.canvasmc.canvas.compat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Our configuration files carry our name. A file that still has the name Canvas gives it is renamed once, settings included. */
public final class ConfigNames {

    private ConfigNames() {}

    public static Path resolve(final Path folder, final String name, final String canvasName) {
        final Path file = folder.resolve(name);
        final Path old = folder.resolve(canvasName);
        if (Files.isRegularFile(old) && Files.notExists(file)) {
            try {
                Files.move(old, file);
            } catch (final IOException e) {
                throw new UncheckedIOException("Could not rename " + old + " to " + name, e);
            }
        }
        return file;
    }

    public static Path server() {
        return resolve(Path.of("config"), "polyphony-server.yml", "canvas-server.yml");
    }

    public static Path worlds() {
        return resolve(Path.of("config"), "polyphony-worlds.yml", "canvas-worlds.yml");
    }
}
