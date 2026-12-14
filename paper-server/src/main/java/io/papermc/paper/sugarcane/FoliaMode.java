package io.papermc.paper.sugarcane;

import com.mojang.logging.LogUtils;
import io.papermc.paper.configuration.PaperConfigurationsInitializer;
import io.papermc.paper.plugin.configuration.PluginMeta;
import org.slf4j.Logger;

/**
 * Sugarcane's Folia emulation mode.
 * <p>
 * When {@code sugarcane.folia.force-folia} is enabled, Sugarcane refuses to load plugins that do not
 * declare {@code folia-supported: true}, exactly like a real Folia build does. This lets plugin authors
 * develop against the Folia scheduler API on top of Sugarcane's vanilla patches, without needing to run
 * Folia itself and without Paper's main-thread scheduler silently propping up non-Folia code.
 * <p>
 * Paper loads these flags during its early configuration pass, before plugin providers are built.
 * The values are read once at startup and never change afterwards, so a plugin cannot observe the
 * scheduler changing behaviour underneath it after a {@code /paper reload}.
 */
public final class FoliaMode {

    private static final Logger LOGGER = LogUtils.getClassLogger();

    private static boolean forceFolia = false;
    private static boolean strictScheduler = true;
    private static boolean loaded = false;

    private FoliaMode() {
    }

    /**
     * Captures the startup settings before any plugin provider is built.
     * Subsequent calls leave the scheduler contract unchanged.
     */
    public static void loadEarly() {
        if (loaded) {
            return;
        }
        final var settings = PaperConfigurationsInitializer.earlyGlobalConfig().sugarcane.folia;
        forceFolia = settings.forceFolia;
        strictScheduler = settings.strictScheduler;
        loaded = true;

        if (forceFolia) {
            LOGGER.info("Sugarcane is running in forced Folia mode: plugins must declare 'folia-supported: true' to load.");
            if (!strictScheduler) {
                LOGGER.info("The legacy BukkitScheduler remains usable because sugarcane.folia.strict-scheduler is disabled.");
            }
        }
    }

    /**
     * Whether plugins are required to declare {@code folia-supported: true}.
     *
     * @return {@code true} in forced Folia mode
     */
    public static boolean forceFolia() {
        return forceFolia;
    }

    /**
     * Whether the legacy {@link org.bukkit.scheduler.BukkitScheduler} should throw
     * {@link UnsupportedOperationException}, as it does on Folia.
     *
     * @return {@code true} in forced Folia mode with the strict scheduler on
     */
    public static boolean strictScheduler() {
        return forceFolia && strictScheduler;
    }

    /**
     * Rejects a plugin that has not opted in to Folia support. Mirrors Folia's own message so build
     * scripts and users see the same text they would on a real Folia server.
     *
     * @param meta the plugin being loaded
     * @throws RuntimeException if forced Folia mode is on and the plugin does not declare support
     */
    public static void checkSupported(final PluginMeta meta) {
        if (forceFolia && !meta.isFoliaSupported()) {
            throw new RuntimeException("Could not load plugin '" + meta.getDisplayName() + "' as it is not marked as supporting Folia!");
        }
    }
}
