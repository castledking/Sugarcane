package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.jar.JarFile;
import org.bukkit.plugin.PluginDescriptionFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Give each AuraSkills menu its own filler before Slate applies viewer-specific metadata. */
public final class AuraSkillsFill {
    static final String PIN = "c1fb8cd4c5bb74d10a856493abeb1f0b5f7877cccb845081f2f8c1aabadb7148";
    private static final String SLATE = "dev/aurelium/auraskills/slate/";
    static final String TARGET = SLATE + "fill/FillData";
    static final String ITEM = SLATE + "fill/FillItem";
    static final String PLACE = "(L" + SLATE + "Slate;Lorg/bukkit/entity/Player;L" + SLATE + "menu/MenuInventory;)V";
    private static final String STACK = "org/bukkit/inventory/ItemStack";
    private static final String GET = "()L" + STACK + ";";
    private static final Logger LOGGER = LoggerFactory.getLogger("SugarcaneLegacy");
    private static final Set<PluginMeta> ENABLED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private AuraSkillsFill() {}

    static void inspect(JarFile file, PluginDescriptionFile meta, String setting) {
        if (setting.isEmpty() || !"AuraSkills".equals(meta.getName())) return;
        try {
            if (PIN.equals(setting) && meta.isFoliaSupported() && "2.4.2".equals(meta.getVersion())
                    && PIN.equals(LegacyProfiles.fingerprint(file))) {
                ENABLED.add(meta);
                return;
            }
            LOGGER.warn("Skipped AuraSkills menu isolation. Check version and bridge.auraskills-fill fingerprint.");
        } catch (IOException | SecurityException ex) {
            LOGGER.warn("Could not verify AuraSkills menu build", ex);
        }
    }

    public static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!(TARGET + ".class").equals(path) || !ENABLED.contains(meta)) return bytes;
        byte[] patched = isolate(bytes);
        LOGGER.info("Isolated AuraSkills 2.4.2 menu fillers per viewer");
        return patched;
    }

    static byte[] isolate(byte[] bytes) {
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!TARGET.equals(node.name)) throw new IllegalStateException("Unexpected AuraSkills filler class");
        int sites = 0;
        for (var method : node.methods) {
            if (!"placeInMenu".equals(method.name) || !PLACE.equals(method.desc)) continue;
            for (var insn : method.instructions.toArray()) {
                if (!(insn instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKEVIRTUAL
                        || !ITEM.equals(call.owner) || !"getBaseItem".equals(call.name) || !GET.equals(call.desc)) continue;
                // The first read escapes to a modifier. The second can reuse the original
                // template or an item returned by that modifier. Neither may be edited in place.
                method.instructions.insert(call, new MethodInsnNode(Opcodes.INVOKEVIRTUAL, STACK, "clone", GET, false));
                sites++;
            }
        }
        if (sites != 2) throw new IllegalStateException("Unexpected AuraSkills menu filler reads: " + sites);
        var writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }
}
