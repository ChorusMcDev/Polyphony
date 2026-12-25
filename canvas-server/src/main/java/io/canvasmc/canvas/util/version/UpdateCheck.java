package io.canvasmc.canvas.util.version;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.jspecify.annotations.NullMarked;
import org.slf4j.Logger;

import static net.kyori.adventure.text.Component.text;

/** Compares this version with the releases on GitHub. Tags look like 26.3-0.1.0: the Minecraft version, then ours. */
@NullMarked
public final class UpdateCheck {
    static final int ERROR = -1;

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String REPOSITORY = "ChorusMcDev/Polyphony";
    private static final String DOWNLOAD_PAGE = "https://github.com/" + REPOSITORY + "/releases";
    private static final Duration TIMEOUT = Duration.ofSeconds(5L);

    private UpdateCheck() {
    }

    /** Asks GitHub, so never call this from a thread that ticks. The words are the ones Paper uses, because some plugins read them. */
    public static Component message(final String minecraft, final String version) {
        if (version.isEmpty()) {
            return text("You are running a development version without access to version information", NamedTextColor.YELLOW);
        }
        final int behind = ask(minecraft, version);
        return switch (behind) {
            case ERROR -> text("Error obtaining version information", NamedTextColor.YELLOW);
            case 0 -> text("You are running the latest version", NamedTextColor.GREEN);
            default -> text("You are " + behind + " version(s) behind", NamedTextColor.YELLOW)
                .append(Component.newline())
                .append(text("Download the new version at: ").append(text(DOWNLOAD_PAGE, NamedTextColor.GOLD)
                    .hoverEvent(text("Click to open", NamedTextColor.WHITE)).clickEvent(ClickEvent.openUrl(DOWNLOAD_PAGE))));
        };
    }

    private static int ask(final String minecraft, final String version) {
        try (final HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()) {
            final HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create("https://api.github.com/repos/" + REPOSITORY + "/releases?per_page=100"))
                .timeout(TIMEOUT).header("Accept", "application/vnd.github+json").header("User-Agent", "Polyphony/" + version).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                LOGGER.warn("Could not check for updates, GitHub answered with {}", response.statusCode());
                return ERROR;
            }
            return newer(JsonParser.parseString(response.body()).getAsJsonArray(), minecraft, version);
        } catch (final IOException | JsonParseException | IllegalStateException ex) {
            LOGGER.warn("Could not check for updates: {}", ex.toString());
            return ERROR;
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return ERROR;
        }
    }

    /** How many releases for this Minecraft version are newer than ours. */
    public static int newer(final JsonArray releases, final String minecraft, final String version) {
        int ret = 0;
        for (final JsonElement release : releases) {
            final JsonObject one = release.getAsJsonObject();
            final String tag = one.get("tag_name").getAsString();
            if (one.get("draft").getAsBoolean() || !tag.startsWith(minecraft + "-") || !tag.substring(minecraft.length() + 1).matches("\\d+(\\.\\d+)*")) {
                continue;
            }
            if (Arrays.compare(numbers(tag.substring(minecraft.length() + 1)), numbers(version)) > 0) {
                ret++;
            }
        }
        return ret;
    }

    private static int[] numbers(final String version) {
        return Arrays.stream(version.replaceFirst("[^0-9.].*$", "").split("\\.")).filter(part -> !part.isEmpty()).mapToInt(Integer::parseInt).toArray();
    }
}
