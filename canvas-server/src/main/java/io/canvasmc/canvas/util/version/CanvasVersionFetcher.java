package io.canvasmc.canvas.util.version;

import com.destroystokyo.paper.util.VersionFetcher;
import io.canvasmc.amethyst.environment.HostProbe;
import io.papermc.paper.ServerBuildInfo;
import io.papermc.paper.ServerBuildInfoImpl;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import static net.kyori.adventure.text.Component.text;

/**
 * This is a replacement version fetcher that is intended to replace {@link com.destroystokyo.paper.PaperVersionFetcher}
 * for general simplicity purposes of the rebrand patch(I don't want to replace half of the paper version fetcher,
 * because I'm lazy)
 *
 * @author dueris
 */
@NullMarked
public class CanvasVersionFetcher implements VersionFetcher {


    private static final TextColor HEADER = TextColor.color(185, 138, 224);
    private static final TextColor PRIMARY = TextColor.color(143, 92, 189);
    private static final TextColor SECONDARY = TextColor.color(234, 184, 238);
    private static final TextColor INFORMATION = TextColor.color(247, 239, 196);
    private static final TextColor LIST = TextColor.color(107, 63, 151);

    private static final String CPU_NAME = HostProbe.cpuModel();

    @Override
    public long getCacheTime() {
        return 720000;
    }

    @Override
    public Component getVersionMessage() {
        // Compat start - our own releases
        final java.util.jar.Manifest manifest = io.papermc.paper.util.JarManifests.manifest(org.bukkit.craftbukkit.CraftServer.class);
        final String version = manifest == null ? null : manifest.getMainAttributes().getValue("Polyphony-Version");
        return UpdateCheck.message(ServerBuildInfo.buildInfo().minecraftVersionId(), version == null ? "" : version);
        // Compat end
    }

    @Nullable
    @Override
    public Component getFullOutMessage() {
        final TextComponent.Builder builder = text();
        final ServerBuildInfoImpl buildInfo = (ServerBuildInfoImpl) ServerBuildInfo.buildInfo();

        builder.append(text("[", LIST, TextDecoration.BOLD));

        final Component contributors =
            Arrays.stream(buildInfo.contributors()
                .replace("[", "")
                .replace("]", "")
                .split("\\s*,\\s*")
            ).map(name -> Component.text()
                .append(text(" - ", LIST))
                .append(text(name, INFORMATION))
                .build())
            .reduce((a, b) -> a.append(Component.newline()).append(b))
            .orElse(Component.empty());

        TextComponent brandHoverText = Component.textOfChildren(
            text(buildInfo.brandName(), HEADER, TextDecoration.BOLD),
            text(", built on Canvas by the Canvas Team and\n", PRIMARY),
            contributors
        );
        TextComponent brandComponent = text(buildInfo.brandName(), HEADER, TextDecoration.BOLD);
        if (buildInfo.brandWebsite().isPresent()) {
            brandHoverText = brandHoverText.append(
                text("\n"),
                text(buildInfo.brandWebsite().get(), INFORMATION, TextDecoration.UNDERLINED),
                text(" - Click to open", PRIMARY)
            );
            brandComponent = brandComponent.clickEvent(ClickEvent.openUrl(buildInfo.brandWebsite().get()));
        }
        brandComponent = brandComponent.hoverEvent(HoverEvent.showText(brandHoverText));

        builder.append(brandComponent);
        builder.append(text("] ", LIST, TextDecoration.BOLD));
        builder.append(text(buildInfo.minecraftVersionName(), HEADER));
        builder.append(text(" | ", HEADER, TextDecoration.BOLD));

        // Compat start - our own version, and the Canvas state it is built on
        final java.util.Optional<java.util.jar.Attributes> manifest = java.util.Optional.ofNullable(io.papermc.paper.util.JarManifests.manifest(org.bukkit.craftbukkit.CraftServer.class))
            .map(java.util.jar.Manifest::getMainAttributes);
        builder.append(text(manifest.map(m -> m.getValue("Polyphony-Version")).orElse("(DEV)"), SECONDARY));
        builder.append(text(" [", HEADER));
        builder.append(text(buildInfo.gitCommit().orElse("unknown commit"), INFORMATION));
        builder.append(text("]", HEADER));
        builder.append(text(" | ", HEADER, TextDecoration.BOLD));
        final String canvas = manifest.map(m -> m.getValue("Canvas-Commit")).orElse("");
        builder.append(text("based on Canvas " + (canvas.length() < 7 ? "" : canvas.substring(0, 7)), INFORMATION)
            .hoverEvent(HoverEvent.showText(text("Click to view the Canvas commit", SECONDARY)))
            .clickEvent(ClickEvent.openUrl("https://github.com/CraftCanvasMC/Canvas/commit/" + canvas)));
        // Compat end
        builder.append(text("\n"));

        builder.append(text(">> ", LIST, TextDecoration.BOLD));

        final String javaSpecVersion = System.getProperty("java.specification.version");
        final String javaVmName = System.getProperty("java.vm.name");
        final String javaVmVersion = System.getProperty("java.vm.version");
        final String javaVendor = System.getProperty("java.vendor");
        final String javaVendorVersion = System.getProperty("java.vendor.version");
        final String osName = System.getProperty("os.name");
        final String osVersion = System.getProperty("os.version");
        final String osArch = System.getProperty("os.arch");
        final List<String> inputArguments = ManagementFactory.getRuntimeMXBean().getInputArguments();

        builder.append(text("Java ", PRIMARY));
        builder.append(text(javaSpecVersion, INFORMATION));
        builder.append(text(", (", PRIMARY));
        builder.append(text(javaVendor, INFORMATION));
        builder.append(text(") ", PRIMARY));
        builder.append(text("OS ", PRIMARY));
        builder.append(text(osName + " " + osArch, SECONDARY));
        builder.append(text(" [", PRIMARY));
        builder.append(
            text("hover", SECONDARY).hoverEvent(HoverEvent.showText(
                Component.textOfChildren(
                    text("Running Java ", PRIMARY),
                    text(javaSpecVersion, SECONDARY),
                    text(" (", PRIMARY),
                    text(javaVmName + " " + javaVmVersion, INFORMATION),
                    text("; ", PRIMARY),
                    text(javaVendor + " " + javaVendorVersion, INFORMATION),
                    text(") ", PRIMARY),
                    text("on ", PRIMARY),
                    text(osName + " " + osVersion, INFORMATION),
                    text(" (", PRIMARY),
                    text(osArch, INFORMATION),
                    text(")\n", PRIMARY),
                    text("FLAGS:", PRIMARY),
                    formatList(inputArguments),
                    text("\nClick to copy flags to clipboard", PRIMARY)
                )
            )).clickEvent(ClickEvent.copyToClipboard(String.join(" ", inputArguments)))
        );
        builder.append(text("]\n", PRIMARY));

        builder.append(text(">> ", LIST, TextDecoration.BOLD));
        builder.append(text("Mem ", PRIMARY));

        final long maxMem = Runtime.getRuntime().maxMemory();
        if (maxMem == Long.MAX_VALUE) {
            builder.append(text("MAX-UNDEFINED", INFORMATION));
        }
        else {
            builder.append(text(String.format("%.1f", maxMem / (1024.0 * 1024.0 * 1024.0)), INFORMATION));
            builder.append(text("GB ", PRIMARY));
        }

        builder.append(text("CPU ", PRIMARY));
        builder.append(text(CPU_NAME, SECONDARY));
        builder.append(text(" (", PRIMARY));
        builder.append(text(Runtime.getRuntime().availableProcessors(), INFORMATION));
        builder.append(text(")\n", PRIMARY));

        // Compat start
        builder.append(text(">> ", LIST, TextDecoration.BOLD));
        builder.append(this.getVersionMessage());
        // Compat end

        return builder.build();
    }

    private static TextComponent formatList(final List<String> inputArguments) {
        final TextComponent.Builder builder = text();

        builder.append(text("[", LIST));
        for (int i = 0; i < inputArguments.size(); i++) {
            final String arg = inputArguments.get(i);
            builder.append(text(arg, INFORMATION));
            if (i != (inputArguments.size() - 1)) {
                builder.append(text(", ", SECONDARY));
            }
        }
        builder.append(text("]", LIST));

        return builder.build();
    }
}
