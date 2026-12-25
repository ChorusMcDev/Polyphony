package io.papermc.paper.region;

import io.canvasmc.canvas.compat.LegacyPlugins;
import java.io.StringReader;
import java.util.List;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Plugins that support Folia, but need one that does not, have to run in the same mode as that. */
@Normal
public class NeededLegacyPluginTest {
    private static PluginDescriptionFile plugin(final String name, final boolean folia, final String more) throws Exception {
        return new PluginDescriptionFile(new StringReader("name: " + name + "\nversion: 1\nmain: test.Main\nfolia-supported: " + folia + "\n" + more));
    }

    @Test
    public void followsWhatIsNeeded() throws Exception {
        final PluginDescriptionFile addon = plugin("NeedAddon", true, "depend: [NeedGuard]");
        final PluginDescriptionFile guard = plugin("NeedGuard", true, "depend: [NeedEdit]");
        final PluginDescriptionFile soft = plugin("NeedSoft", true, "softdepend: [NeedEdit]");
        final PluginDescriptionFile shop = plugin("NeedShop", true, "depend: [Vault]");
        final PluginDescriptionFile alone = plugin("NeedAlone", true, "depend: [NeedSoft]");
        LegacyPlugins.resolve(List.of(addon, guard, soft, shop, alone, plugin("NeedFastEdit", false, "provides: [NeedEdit]"), plugin("NeedVault", false, "provides: [Vault]")));

        assertEquals("NeedFastEdit", LegacyPlugins.needed(guard));
        assertEquals("NeedGuard", LegacyPlugins.needed(addon));
        assertNull(LegacyPlugins.needed(soft));
        assertNull(LegacyPlugins.needed(shop));
        assertNull(LegacyPlugins.needed(alone));
    }
}
