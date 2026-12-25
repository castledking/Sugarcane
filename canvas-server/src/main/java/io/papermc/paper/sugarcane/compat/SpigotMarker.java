package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Paper 26.4 removed org.spigotmc.SpigotConfig, which some plugins look up only to tell Spigot from plain Bukkit.
 * Point that lookup at the Spigot API the server still has. Never add the class back: plugins that read its fields
 * need their own modern path.
 */
public final class SpigotMarker {
    private static final Logger LOGGER = LoggerFactory.getLogger("SugarcaneLegacy");
    static final String PIN = "b91547ee939712da64ad946fe9eba356b53ed1e65d5e6829647ce07e8f5bfa59";
    static final String OWNER = "org/kingdoms/server/platform/CrossPlatformManager";
    static final String METHOD = "isRunningSpigot";
    static final String REMOVED = "org.spigotmc.SpigotConfig";
    static final String PRESENT = "org.bukkit.Server$Spigot";
    private static final Set<PluginMeta> ENABLED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private SpigotMarker() {}

    static void inspect(PluginMeta meta, JarFile file) {
        if (!"Kingdoms".equals(meta.getName())) return;
        try {
            review(meta, LegacyProfiles.fingerprint(file));
        } catch (IOException | SecurityException ex) {
            LOGGER.warn("Cannot verify {} for its Spigot check", meta.getName(), ex);
        }
    }

    static void review(PluginMeta meta, String fingerprint) {
        if ("Kingdoms".equals(meta.getName()) && meta.isFoliaSupported() && PIN.equals(fingerprint)) ENABLED.add(meta);
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!(OWNER + ".class").equals(path) || !ENABLED.contains(meta)) return bytes;
        ClassNode node = new ClassNode();
        ClassReader reader = new ClassReader(bytes);
        reader.accept(node, 0);
        int sites = 0;
        for (var method : node.methods) {
            for (var code : method.instructions) {
                if (!(code instanceof LdcInsnNode constant) || !REMOVED.equals(constant.cst)) continue;
                if (!METHOD.equals(method.name) || !"()Z".equals(method.desc)) throw new IllegalStateException("Unexpected Spigot check");
                constant.cst = PRESENT;
                sites++;
            }
        }
        if (!OWNER.equals(node.name) || sites != 1) throw new IllegalStateException("Unexpected Spigot check in " + path);
        ClassWriter writer = new ClassWriter(reader, 0);
        node.accept(writer);
        LOGGER.info("Pointed the Spigot check in {} at the current server API", meta.getDisplayName());
        return writer.toByteArray();
    }
}
