package io.papermc.paper.sugarcane.admin;

import io.canvasmc.canvas.GlobalConfiguration;
import io.canvasmc.canvas.WorldConfig;
import io.canvasmc.canvas.configuration.ConfigurationProvider;
import io.papermc.paper.sugarcane.admin.SettingsText.Option;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.stream.Stream;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;

/** The settings files that can be read and changed while the server runs. Change them on the global tick only. */
enum SettingsFile {
    SERVER("canvas-server.yml", "Region threading, networking and fixes for the whole server") {
        @Override void check(String text) {
            ConfigurationProvider.check(text, new GlobalConfiguration());
        }

        @Override void apply() {
            GlobalConfiguration.reload();
        }

        @Override boolean needsRestart(String path) {
            // The last two are kept until the next start by GlobalConfiguration itself.
            return starts(path, "region-scheduler.default-tick-rate", "region-scheduler.affinity-scheduler.",
                "logs.enable-log-cleaner", "logs.cleaner-time-span", "purpur-containers.", "networking.purpur-alternative-keepalive");
        }
    },
    WORLDS("canvas-worlds.yml", "Mobs, combat, farming and blocks in every world") {
        @Override void check(String text) {
            ConfigurationProvider.check(text, new WorldConfig());
        }

        @Override void apply() {
            WorldConfig.reload();
        }
    },
    PAPER("paper-global.yml", "Paper and Folia settings for the whole server") {
        @Override void apply() {
            MinecraftServer.getServer().server.reloadPaperConfiguration();
        }

        @Override boolean needsRestart(String path) {
            return starts(path, "threaded-regions.grid-exponent", "threaded-regions.scheduler", "misc.max-joins-per-tick",
                "misc.region-file-cache-size", "misc.enable-nether", "misc.load-permissions-yml-before-plugins",
                "misc.world-container", "misc.netty-threads", "proxies.proxy-protocol", "watchdog.timeout-seconds",
                "console.enable-brigadier", "spark.");
        }
    },
    PAPER_WORLDS("paper-world-defaults.yml", "Paper and Sugarcane settings for every world") {
        @Override void apply() {
            PAPER.apply();
        }

        @Override boolean needsRestart(String path) {
            // The anti-xray controller and the terrain generators are built with the world.
            return starts(path, "anticheat.anti-xray.", "feature-seeds.", "structure-seeds.");
        }
    };

    private final String file;
    final String about;

    SettingsFile(String file, String about) {
        this.file = file;
        this.about = about;
    }

    /** Throws if the text could not be loaded. Paper's own files are checked by loading them for real. */
    void check(String text) {
    }

    abstract void apply();

    boolean needsRestart(String path) {
        return false;
    }

    final boolean paper() {
        return this == PAPER || this == PAPER_WORLDS;
    }

    private static boolean starts(String path, String... prefixes) {
        return Stream.of(prefixes).anyMatch(prefix -> path.startsWith(prefix));
    }

    final String id() {
        return this.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    static @Nullable SettingsFile byId(String id) {
        for (SettingsFile file : values()) {
            if (file.id().equals(id)) return file;
        }
        return null;
    }

    final String fileName() {
        return this.file;
    }

    private Path path() {
        if (!this.paper()) return Path.of("config", this.file);
        return ((File) MinecraftServer.getServer().options.valueOf("paper-settings-directory")).toPath().resolve(this.file);
    }

    final String text() throws IOException {
        return Files.readString(this.path());
    }

    final SettingsText read() throws IOException {
        return SettingsText.parse(this.text());
    }

    /** What a change did: the value before, and the value the server now has on file. */
    record Change(Option before, Option after) {
    }

    /**
     * Saves one value and applies the file. If the server can't load the result, the old file comes back.
     *
     * @throws IllegalArgumentException with a message for the person who typed the value
     */
    final Change set(String path, String value) throws IOException {
        String old = this.text();
        SettingsText settings = SettingsText.parse(old);
        Option before = settings.find(path);
        if (before == null) throw new IllegalArgumentException("There is no setting " + path + " in " + this.file + ".");
        String changed = settings.with(before, value, this.paper());
        try {
            this.check(changed);
        } catch (RuntimeException ex) {
            throw this.refused(before, value, ex);
        }
        this.write(changed);
        try {
            this.apply();
        } catch (RuntimeException ex) {
            this.write(old);
            this.apply();
            throw this.refused(before, value, ex);
        }
        // Loading a file can clean it up, so report what it holds now.
        Option after = this.read().find(path);
        return new Change(before, after == null ? before : after);
    }

    private IllegalArgumentException refused(Option option, String value, RuntimeException ex) {
        String reason = reason(ex);
        // The loaders name a Java type here, which helps nobody who is typing a command.
        if (reason.startsWith("Unable to find enum value") || reason.startsWith("For input string")) {
            reason = '"' + value.strip() + "\" is not a value this setting takes. /sugarcane get " + this.id() + " " + option.path() + " explains it.";
        }
        return new IllegalArgumentException("Not saved. " + reason, ex);
    }

    private void write(String text) throws IOException {
        Path target = this.path();
        Path next = target.resolveSibling(target.getFileName() + ".new");
        Files.writeString(next, text);
        try {
            Files.move(next, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(next, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** The innermost message says which value was wrong. */
    static String reason(Throwable thrown) {
        String message = thrown.getMessage();
        for (Throwable cause = thrown.getCause(); cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null) message = cause.getMessage();
        }
        if (message == null) return thrown.getClass().getSimpleName();
        String line = message.lines().findFirst().orElse(message);
        return line.length() > 300 ? line.substring(0, 300) + "..." : line;
    }
}
