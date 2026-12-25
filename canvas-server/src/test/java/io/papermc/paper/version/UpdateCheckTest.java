package io.papermc.paper.version;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.canvasmc.canvas.util.version.UpdateCheck;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Normal
class UpdateCheckTest {
    private static JsonArray releases(final String... tags) {
        final JsonArray ret = new JsonArray();
        for (final String tag : tags) {
            final JsonObject one = new JsonObject();
            one.addProperty("tag_name", tag);
            one.addProperty("draft", false);
            ret.add(one);
        }
        return ret;
    }

    @Test
    void countsOnlyNewerReleasesForThisMinecraftVersion() {
        final JsonArray all = releases("26.3-0.10.0", "26.3-0.2.0", "26.3-0.1.0", "26.3.1-0.5.0", "1.21.4-0.9.0", "nightly", "26.3-test");
        assertEquals(2, UpdateCheck.newer(all, "26.3", "0.1.0"));
        assertEquals(1, UpdateCheck.newer(all, "26.3", "0.2.0"));
        assertEquals(0, UpdateCheck.newer(all, "26.3", "0.10.0"));
        assertEquals(0, UpdateCheck.newer(all, "26.3", "0.11.0"));
        assertEquals(0, UpdateCheck.newer(releases(), "26.3", "0.1.0"));
    }
}
