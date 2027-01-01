package io.papermc.paper.sugarcane;

import com.mojang.logging.LogUtils;
import io.papermc.paper.plugin.entrypoint.LaunchEntryPointHandler;
import io.papermc.paper.plugin.provider.source.PluginFlagProviderSource;
import io.papermc.paper.plugin.util.EntrypointUtil;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;

public final class SugarCarpetHooks {
    private static volatile int pushLimit = 12;
    private static volatile boolean tntDoNotUpdate;
    private static volatile boolean movableBlockEntities;

    private SugarCarpetHooks() {
    }

    public static int pushLimit() {
        return pushLimit;
    }

    public static boolean tntDoNotUpdate() {
        return tntDoNotUpdate;
    }

    public static boolean movableBlockEntities() {
        return movableBlockEntities;
    }

    public static void configure(final int limit, final boolean suppressInitialPower, final boolean movable) {
        if (limit < 1 || limit > 64) {
            throw new IllegalArgumentException("Piston push limit out of range");
        }
        pushLimit = limit;
        tntDoNotUpdate = suppressInitialPower;
        movableBlockEntities = movable;
    }

    public static void registerBundled() {
        if (Boolean.getBoolean("sugarcane.disable-sugarcarpet")) {
            return;
        }
        for (final var storage : LaunchEntryPointHandler.INSTANCE.getStorage().values()) {
            for (final var provider : storage.getRegisteredProviders()) {
                final String name = provider.getMeta().getName();
                if (name.equalsIgnoreCase("SugarCarpet") || name.equalsIgnoreCase("VeryMcProto") || name.equalsIgnoreCase("FoilCarpet")) {
                    LogUtils.getLogger().info("Skipping bundled SugarCarpet because {} is installed", name);
                    return;
                }
            }
        }
        try (var input = SugarCarpetHooks.class.getResourceAsStream("/META-INF/sugarcane/SugarCarpet.jar")) {
            if (input == null) {
                return; // Classpath-only development run
            }
            final var file = Files.createTempFile("SugarCarpet-", ".jar");
            file.toFile().deleteOnExit();
            Files.copy(input, file, StandardCopyOption.REPLACE_EXISTING);
            EntrypointUtil.registerProvidersFromSource(PluginFlagProviderSource.INSTANCE, List.of(file));
        } catch (final IOException failure) {
            LogUtils.getLogger().error("Could not load the bundled SugarCarpet plugin", failure);
        }
    }
}
