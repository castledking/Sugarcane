package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.configuration.GlobalConfiguration;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.jar.JarFile;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Only the reviewed reads of settings Paper 26.4 moved out of spigot.yml. Leave other plugins' modern fallbacks intact. */
public final class SpigotProxyConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("SugarcaneLegacy");
    private record Review(String pin, Map<String, String> sites, String bridge) {}
    private static final Map<String, Review> BUILDS = Map.of(
        "AuthMe", new Review("728d009a4eefaf22b1fdf4bbbdb0fd2df5504480e5003eb4a61900ac923682e1", Map.of(
            "fr/xephi/authme/platform/AbstractSpigotPlatformAdapter.class", "isProxyForwardingEnabled()Z",
            "fr/xephi/authme/service/BukkitService.class", "isBungeeCordConfiguredForSpigot()Ljava/util/Optional;"), "spigot"),
        "WorldGuard", new Review("1da46267e5abcf9f02b34c78777fc45b08c9e27e0956478dbf1793fcb170526a", Map.of(
            "com/sk89q/worldguard/bukkit/util/report/ServerReport.class", "<init>()V"), "spigot"),
        "NotBounties", new Review("f93ae1c2802470d741277581c116fbc03b820f068a6a41c2a5cadf9e95e27759", Map.of(
            "me/jadenp/notbounties/features/ConfigOptions.class", "reloadOptions(Lorg/bukkit/plugin/Plugin;)V"), "tracking")
    );
    private static final Map<PluginMeta, Review> ENABLED = Collections.synchronizedMap(new WeakHashMap<>());

    private SpigotProxyConfig() {}

    static void inspect(PluginMeta meta, JarFile file) {
        if (!BUILDS.containsKey(meta.getName())) return;
        try {
            review(meta, LegacyProfiles.fingerprint(file));
        } catch (IOException | SecurityException ex) {
            LOGGER.warn("Cannot verify {} for legacy Spigot configuration reads", meta.getName(), ex);
        }
    }

    static void review(PluginMeta meta, String fingerprint) {
        Review review = BUILDS.get(meta.getName());
        if (review != null && meta.isFoliaSupported() && review.pin.equals(fingerprint)) {
            ENABLED.put(meta, review);
        }
    }

    static boolean reviewedAuthMe(PluginMeta meta) {
        return ENABLED.get(meta) == BUILDS.get("AuthMe");
    }

    public static YamlConfiguration spigot(Server.Spigot receiver) {
        Objects.requireNonNull(receiver);
        // Velocity has its own test in both plugins. Never substitute isProxyEnabled().
        return snapshot("settings.bungeecord", GlobalConfiguration.get().proxies.bungeeCord.enabled);
    }

    public static YamlConfiguration paper(Server.Spigot receiver) {
        Objects.requireNonNull(receiver);
        return snapshot("proxies.velocity.enabled", GlobalConfiguration.get().proxies.velocity.enabled);
    }

    /** The overworld's value. Paper no longer keeps the shared world defaults in memory. */
    public static YamlConfiguration tracking(Server.Spigot receiver) {
        Objects.requireNonNull(receiver);
        var world = Objects.requireNonNull(MinecraftServer.getServer().overworld(), "Worlds are not loaded yet");
        return snapshot("world-settings.default.entity-tracking-range.players", world.paperConfig().entities.trackingRange.player);
    }

    static YamlConfiguration snapshot(String key, Object value) {
        YamlConfiguration view = new YamlConfiguration();
        view.set(key, value);
        return view;
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!BUILDS.containsKey(meta.getName())) return bytes;
        Review review = ENABLED.get(meta);
        if (review == null || !review.sites.containsKey(path)) return bytes;
        String target = review.sites.get(path);
        boolean includesPaper = "WorldGuard".equals(meta.getName());
        ClassReader reader = new ClassReader(bytes);
        if (!(reader.getClassName() + ".class").equals(path)) throw new IllegalStateException("Wrong Spigot config reader class");
        ClassWriter writer = new ClassWriter(reader, 0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            private int spigotCalls;
            private int paperCalls;

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                MethodVisitor next = super.visitMethod(access, name, desc, signature, exceptions);
                if (!target.equals(name + desc)) return next;
                return new MethodVisitor(Opcodes.ASM9, next) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                        if (opcode == Opcodes.INVOKEVIRTUAL && owner.equals("org/bukkit/Server$Spigot")
                                && (method.equals("getConfig") || includesPaper && method.equals("getPaperConfig"))
                                && descriptor.equals("()Lorg/bukkit/configuration/file/YamlConfiguration;")) {
                            boolean paper = method.equals("getPaperConfig");
                            mv.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(SpigotProxyConfig.class),
                                paper ? "paper" : review.bridge,
                                "(Lorg/bukkit/Server$Spigot;)Lorg/bukkit/configuration/file/YamlConfiguration;", false);
                            if (paper) paperCalls++;
                            else spigotCalls++;
                        } else {
                            super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                        }
                    }
                };
            }
            @Override
            public void visitEnd() {
                if (spigotCalls != 1 || paperCalls != (includesPaper ? 1 : 0)) {
                    throw new IllegalStateException("Unexpected Spigot config reader " + path);
                }
                super.visitEnd();
            }
        }, 0);
        LOGGER.info("Mapped {} {} to current settings", meta.getDisplayName(), target);
        return writer.toByteArray();
    }
}
