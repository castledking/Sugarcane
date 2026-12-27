package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.configuration.PaperPluginMeta;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Properties;
import java.util.WeakHashMap;
import java.util.jar.JarFile;
import org.bukkit.plugin.PluginDescriptionFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Opt-in admission on the actual loader handle. Never mutate the plugin's metadata. */
public final class LegacyProfiles {
    enum Profile {
        OWNER_TIMERS, OWNER_AND_ASYNC, OWNER_AND_ASYNC_WORKER, ASYNC_ONLY, TPS_HUD, MACE, EVENT_ONLY, PACK_ONLY, GENERATOR_ONLY, ECONOMY_ONLY;

        boolean ownerAndAsync() {
            return this == OWNER_AND_ASYNC || this == OWNER_AND_ASYNC_WORKER;
        }
    }

    private record Reviewed(Profile profile, String fingerprint) {}

    private static final Map<String, Reviewed> REVIEWED = Map.of(
        // Uses nightcore's scheduler. No Bukkit timer grant, custom loader or bootstrapper.
        "CoinsEngine", new Reviewed(Profile.ECONOMY_ONLY, "4426d19c7b288945161dc5511b455324d6ed02731deada5b124fd7af57bd267c"),
        // Stateless Paper generator. No bootstrapper, plugin loader or Bukkit scheduler grants.
        "VoidWorld", new Reviewed(Profile.GENERATOR_ONLY, "8d2392d0454ff11f8a1ee57041d170d50baca4edde78022be15f7c460f44254e"),
        "tps-hud", new Reviewed(Profile.TPS_HUD, "2c6991456c4cbda89e48de40e98c88dfdd6819e27ff0450a3951a16775e7f3f6"),
        "mace-glitch-fix", new Reviewed(Profile.MACE, "3d79c5abb0fa0d6e827e1001df4d73ab0a1c02285961e497475b4ed5cc8c5c5f"),
        "ImageMOTD", new Reviewed(Profile.EVENT_ONLY, "9431252263c326e8d3348cdd7e556af588bec9dda225a59e7dc4c8133ac6bb9c"),
        "TradableClaimBlocks", new Reviewed(Profile.EVENT_ONLY, "883c8d674ed19d6e678d07b340984e1c06ecfe6719e21f45c88c89f062f2327f"),
        "GPDupeFix", new Reviewed(Profile.EVENT_ONLY, "658b836a6b69a875f86d2fd5f790b8421f74d34c51a81bf8499d978a930dcecd"),
        "WorldEditHotKey", new Reviewed(Profile.EVENT_ONLY, "1f90f72e042c23021b62f0ca5b6dde8738280f8930e4a46e5a58185c5a3c140e")
    );
    private static final Logger LOGGER = LoggerFactory.getLogger("SugarcaneLegacy");
    private static final Map<String, Reviewed> PACKS = reviewedPacks();
    private static final Path FILE = Path.of("config", "sugarcane-legacy.properties");
    private static final Properties CONFIG = readConfig();
    // Both supported descriptor types use identity equality. Failed discovery must not retain a loader.
    private static final Map<PluginMeta, Profile> ADMITTED = Collections.synchronizedMap(new WeakHashMap<>());

    // Admitted because this exact jar was reviewed or pinned, not by the drop-in default.
    private static final Map<PluginMeta, Boolean> REVIEWED_BUILDS = Collections.synchronizedMap(new WeakHashMap<>());

    static boolean reviewed(final PluginMeta meta) {
        return REVIEWED_BUILDS.containsKey(meta);
    }

    // Native plugins opt into a read-only teleport view independently of the task scheduler.
    private static final Map<PluginMeta, Boolean> TELEPORT_READERS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<PluginMeta, Boolean> WORLD_ROUTERS = Collections.synchronizedMap(new WeakHashMap<>());

    static boolean worldRouter(PluginMeta meta) {
        return WORLD_ROUTERS.containsKey(meta);
    }

    private static void checkRouterPin(JarFile file, PluginDescriptionFile meta) {
        String pin = CONFIG.getProperty("bridge.world-router", "").trim();
        String prefix = meta.getName() + ":";
        if (!pin.startsWith(prefix)) return;
        try {
            if (meta.getPaperPluginLoader() == null && meta.getLibraries().isEmpty()
                    && pin.substring(prefix.length()).matches("[0-9a-f]{64}") && pin.equals(prefix + fingerprint(file))) {
                WORLD_ROUTERS.put(meta, Boolean.TRUE);
                LOGGER.info("Authorized world router {}", meta.getDisplayName());
                return;
            }
        } catch (IOException | SecurityException ex) {
            LOGGER.warn("Cannot verify world router {}", meta.getName(), ex);
        }
        LOGGER.warn("Denied world routing for {}. Check bridge.world-router.", meta.getName());
    }

    private LegacyProfiles() {}

    static boolean hasTeleportReaders() {
        return !TELEPORT_READERS.isEmpty();
    }

    static boolean teleportReader(final PluginMeta meta) {
        return TELEPORT_READERS.containsKey(meta);
    }

    // Destination snapshots are immutable reads. When the operator enables the
    // teleport veto, every Bukkit plugin without external libraries may use them.
    private static void checkTeleportPin(final JarFile file, final PluginDescriptionFile meta) {
        if (!playerTeleportVeto() || !meta.getLibraries().isEmpty()) return;
        TELEPORT_READERS.put(meta, Boolean.TRUE);
        LOGGER.info("Enabled destination material snapshots for {}", meta.getDisplayName());
    }

    static boolean playerTeleportVeto() {
        return "true".equals(CONFIG.getProperty("bridge.player-teleport-veto", "").trim());
    }

    // These pins are bundled with Sugarcane. A local setting cannot supply a Paper bootstrapper.
    private static Map<String, Reviewed> reviewedPacks() {
        try (var input = LegacyProfiles.class.getResourceAsStream("reviewed-packs.properties")) {
            if (input == null) throw new IOException("Missing pack reviews");
            final Properties pins = new Properties();
            pins.load(input);
            final Map<String, Reviewed> result = new HashMap<>();
            for (final String name : pins.stringPropertyNames()) {
                final String pin = pins.getProperty(name);
                if (REVIEWED.containsKey(name) || !name.matches("[a-z0-9-]+") || !pin.matches("[0-9a-f]{64}")) {
                    throw new IOException("Invalid pack review for " + name);
                }
                result.put(name, new Reviewed(Profile.PACK_ONLY, pin));
            }
            return Map.copyOf(result);
        } catch (IOException | IllegalArgumentException ex) {
            LOGGER.error("Cannot read bundled datapack reviews. Legacy pack admission is disabled.", ex);
            return Map.of();
        }
    }

    private static Properties readConfig() {
        final Properties config = new Properties();
        if (Files.notExists(FILE)) return config;
        try (var reader = Files.newBufferedReader(FILE)) {
            config.load(reader);
            return config;
        } catch (IOException | IllegalArgumentException ex) {
            LOGGER.error("Cannot read {}. Legacy compatibility is disabled.", FILE, ex);
            return new Properties();
        }
    }

    // Cover every non-directory entry, including the descriptor, resources and any multi-release classes.
    // Length prefixes make the stream unambiguous. Never reopen the path after the loader inspected it.
    static String fingerprint(final JarFile file) throws IOException {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        final var seen = new HashSet<String>();
        long remaining = 128L << 20;
        try (var sink = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
            final var entries = file.entries();
            final byte[] buffer = new byte[65536];
            while (entries.hasMoreElements()) {
                final var entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                final long size = entry.getSize();
                if (size < 0 || size > remaining || !seen.add(entry.getName()) || seen.size() > 32768) {
                    throw new IOException("Unbounded or duplicate jar entry");
                }
                remaining -= size;
                final byte[] name = entry.getName().getBytes(StandardCharsets.UTF_8);
                sink.writeInt(name.length);
                sink.write(name);
                sink.writeLong(size);
                try (var input = file.getInputStream(entry)) {
                    long count = 0;
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        count += read;
                        if (count > size) throw new IOException("Entry larger than declared");
                        sink.write(buffer, 0, read);
                    }
                    if (count != size) throw new IOException("Truncated jar entry");
                }
            }
        }
        if (seen.isEmpty()) throw new IOException("Empty jar");
        return HexFormat.of().formatHex(digest.digest());
    }

    /** Native Bukkit plugins keep their normal admission, even if an optional async pin is stale. */
    public static boolean acceptsBukkit(final JarFile file, final PluginDescriptionFile meta) {
        if (!meta.isFoliaSupported()) return admit(file, meta);
        AuraSkillsFill.inspect(file, meta, CONFIG.getProperty("bridge.auraskills-fill", "").trim());
        DisguisesAdapter.inspect(file, meta);
        SpigotProxyConfig.inspect(meta, file);
        SpigotMarker.inspect(meta, file);
        HeadMenus.inspect(meta, file);
        CosmeticPets.inspect(meta, file);
        LegacyMaterials.inspectBars(meta, file);
        checkTeleportPin(file, meta);
        checkRouterPin(file, meta);
        String setting = CONFIG.getProperty(meta.getName(), "").trim();
        if (setting.startsWith("async-only:") || TeamsAdapter.requested(meta, setting)) {
            admit(file, meta);
        }
        return true;
    }

    static boolean strictDefault() {
        return "strict".equals(CONFIG.getProperty("admission.default", "").trim());
    }

    public static boolean admit(final JarFile file, final PluginMeta meta) {
        final String name = meta.getName();
        final String setting = CONFIG.getProperty(name, "").trim();
        if (setting.equals("deny")) {
            LOGGER.warn("Denied {}. Blocked by an explicit deny in {}.", name, FILE);
            CompatReport.notLoaded(name, "blocked by a deny line in " + FILE);
            return false;
        }
        // Drop-in default: an unconfigured legacy Bukkit jar is admitted under bridged
        // owner-and-async routing with a loud warning, unless admission.default=strict.
        final boolean auto = setting.isEmpty() && !strictDefault() && !meta.isFoliaSupported()
            && meta instanceof PluginDescriptionFile;
        // Bundled reviews are keyed to exact jar fingerprints, so an unconfigured
        // exact build needs no local pin to receive its reviewed profile.
        final Reviewed builtin = REVIEWED.getOrDefault(name, PACKS.get(name));
        String actual = null;
        boolean builtinAuto = false;
        if (builtin != null && setting.isEmpty() && !strictDefault()) {
            try {
                actual = fingerprint(file);
                builtinAuto = builtin.fingerprint().equals(actual);
            } catch (IOException | SecurityException ex) {
                LOGGER.warn("Denied {}. Could not verify the plugin jar.", name, ex);
                CompatReport.notLoaded(name, "its jar could not be read");
                return false;
            }
        }
        if (setting.isEmpty() && !auto && !builtinAuto && !TeamsAdapter.requested(meta, setting)) {
            if (!meta.isFoliaSupported()) CompatReport.notLoaded(name, "it does not support region threading and has no line in " + FILE);
            return false;
        }
        Reviewed rule;
        if (builtinAuto) {
            rule = builtin;
        } else if (auto) {
            rule = new Reviewed(Profile.OWNER_AND_ASYNC, "");
        } else if (TeamsAdapter.requested(meta, setting)) {
            rule = new Reviewed(Profile.ASYNC_ONLY, TeamsAdapter.PIN);
        } else if (meta.isFoliaSupported()) {
            if (!(meta instanceof PluginDescriptionFile) || !setting.matches("async-only:[0-9a-f]{64}")) {
                LOGGER.warn("Denied async bridge for {}. Expected an exact native Bukkit pin.", name);
                CompatReport.notLoaded(name, "its line in " + FILE + " needs an exact pin");
                return false;
            }
            rule = new Reviewed(Profile.ASYNC_ONLY, setting.substring("async-only:".length()));
        } else if (builtin != null && setting.equals("reviewed")) {
            rule = builtin;
        } else if (builtin == null && meta instanceof PluginDescriptionFile
            && setting.matches("owner-timers:[0-9a-f]{64}")) {
            rule = new Reviewed(Profile.OWNER_TIMERS, setting.substring("owner-timers:".length()));
        } else if (builtin == null && meta instanceof PluginDescriptionFile
            && setting.matches("owner-and-async:[0-9a-f]{64}")) {
            rule = new Reviewed(Profile.OWNER_AND_ASYNC, setting.substring("owner-and-async:".length()));
        } else if (builtin == null && meta instanceof PluginDescriptionFile
            && setting.matches("owner-and-async-worker:[0-9a-f]{64}")) {
            rule = new Reviewed(Profile.OWNER_AND_ASYNC_WORKER, setting.substring("owner-and-async-worker:".length()));
        } else {
            LOGGER.warn("Denied {}. Unknown profile in {} or no built-in review for this plugin.", name, FILE);
            CompatReport.notLoaded(name, "unknown profile in " + FILE + ", or no built-in review for this plugin");
            return false;
        }
        final boolean simplePaper = rule.profile() == Profile.GENERATOR_ONLY || rule.profile() == Profile.ECONOMY_ONLY;
        if ((meta instanceof PaperPluginMeta) != (simplePaper || rule.profile() == Profile.PACK_ONLY)
            || simplePaper && meta instanceof PaperPluginMeta paper
                && (paper.getLoader() != null || paper.getBootstrapper() != null)
            || meta instanceof PluginDescriptionFile bukkit
                && (bukkit.getPaperPluginLoader() != null || !bukkit.getLibraries().isEmpty())) {
            LOGGER.warn("Denied {}. Unsupported descriptor, loader or external libraries.", name);
            CompatReport.notLoaded(name, "it uses its own loader or downloads libraries, which is not supported for this kind of plugin");
            return false;
        }
        try {
            if (actual == null) actual = fingerprint(file);
            // The panel expects one global end-of-tick callback and walks all worlds.
            // This build throws on every region tick before it can do that work.
            if (auto && name.equals("VexBot") && "c3ca8900778c19b9f750860cd6fe57cfeeca0a98a473af8b697dbf51f9d5311c".equals(actual)) {
                LOGGER.warn("Skipped automatic admission of {}. Its control panel needs a single global tick and "
                    + "cannot run from per-region ServerTickEndEvent. Use a region-aware build.", meta.getDisplayName());
                CompatReport.notLoaded(name, "its control panel needs one tick for the whole server");
                return false;
            }
            if (!auto && !builtinAuto && !rule.fingerprint().equals(actual)) {
                LOGGER.warn("Denied {}. Jar fingerprint mismatch. Review this exact build before opting in.", name);
                CompatReport.notLoaded(name, "the jar is a different build than the one pinned in " + FILE);
                return false;
            }
            // The exact reviewed FAWE build submits edits from its own workers, so
            // drop-in admission upgrades it to the worker profile on fingerprint alone.
            if (auto && name.equals("FastAsyncWorldEdit") && FaweAdapter.PIN.equals(actual)) {
                rule = new Reviewed(Profile.OWNER_AND_ASYNC_WORKER, actual);
            }
            if (TeamsAdapter.requested(meta, setting)) {
                TeamsAdapter.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("Multiverse-Core")) {
                MultiverseSpawn.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("Multiverse-Portals")) {
                PortalsHook.review(meta, actual);
            } else if (rule.profile() == Profile.OWNER_AND_ASYNC && name.equals("DecentHolograms")) {
                DecentViewers.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && (name.equals("Essentials") || name.equals("EssentialsSpawn"))) {
                LegacyTravel.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("InvSeePlusPlus")) {
                LegacyClasses.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && (name.equals("PrimeSeller-Fork") || name.equals("PrimeSeller"))) {
                PrimeSellerAdapter.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("GriefPrevention")) {
                ClaimAccrual.review(meta, actual);
            } else if (rule.profile() == Profile.OWNER_AND_ASYNC && name.equals("LifeStealZ")) {
                LifeStealStorage.review(meta, actual);
            } else if (rule.profile() == Profile.OWNER_AND_ASYNC && name.equals("PotionStacker")) {
                PotionStackerAdapter.review(meta, actual);
            } else if (rule.profile() == Profile.OWNER_AND_ASYNC && name.equals("EasyCommandBlocker")) {
                CommandBlockerAdapter.review(meta, actual);
            } else if (rule.profile() == Profile.OWNER_AND_ASYNC && name.equals("PlayTimeManager")) {
                PlayTimeAdapter.review(meta, actual);
            } else if (rule.profile() == Profile.OWNER_AND_ASYNC && name.equals("PetTeleport_Improved")) {
                PetRecall.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("ChatColor2")) {
                ChatColorAdapter.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("ExperienceTome")) {
                LegacyMaterials.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("Skript")) {
                SkriptInventory.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && (name.equals("PlayerKits2") || name.equals("Codex"))) {
                AjnebAdapter.review(meta, actual);
            } else if (rule.profile() == Profile.OWNER_AND_ASYNC_WORKER && name.equals("FastAsyncWorldEdit")) {
                FaweAdapter.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("DeluxeMenus")) {
                DeluxeAdapter.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("DonutOrders")) {
                OrdersAdapter.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("InventoryRollbackPlus")) {
                RollbackAdapter.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("BetterRTP")) {
                BetterRtpAdapter.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("TradePro")) {
                TradeProAdapter.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("Parties")) {
                PartiesAdapter.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("ResourcePackManager")) {
                PackManagerHandoffs.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("AdvancedBan")) {
                BanHandoffs.review(meta, actual);
            } else if (rule.profile().ownerAndAsync() && name.equals("Oneblock")) {
                OneBlockAdapter.review(meta, actual);
            }
            if (auto && !builtinAuto) {
                LOGGER.warn("Auto-admitted legacy plugin {} under experimental {} compatibility"
                    + " (jar fingerprint {}). Exact reviewed builds enable their Sugarcane adapters"
                    + " automatically. Set {}=deny in {} to block it, or admission.default=strict"
                    + " to require explicit pins.", meta.getDisplayName(), rule.profile(), actual, name, FILE);
            }
        } catch (IOException | SecurityException ex) {
            LOGGER.warn("Denied {}. Could not verify the plugin jar.", name, ex);
            CompatReport.notLoaded(name, "its jar could not be read");
            return false;
        }
        if (!auto || builtinAuto) REVIEWED_BUILDS.put(meta, Boolean.TRUE);
        ADMITTED.put(meta, rule.profile());
        LOGGER.info("Admitted {} using experimental {} compatibility", meta.getDisplayName(), rule.profile());
        return true;
    }

    public static boolean admitted(final PluginDescriptionFile meta) {
        return ADMITTED.containsKey(meta);
    }

    static Profile profile(final PluginMeta meta) {
        return ADMITTED.get(meta);
    }
}
