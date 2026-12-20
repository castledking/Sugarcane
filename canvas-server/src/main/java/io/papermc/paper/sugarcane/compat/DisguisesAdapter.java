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
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.LoggerFactory;

/**
 * LibsDisguises 26.12.15 ships no v26_R4_Folia reflection manager, so its Folia
 * lookup fails and disguise values never load. Load the reviewed v26_R4 manager
 * instead and give its entity tracker the Folia lookup the missing class provided.
 */
public final class DisguisesAdapter {
    private static final Set<String> PINS = Set.of(
        "945e69c2a34763ad89f67a69440dc067d539f0e1ff95818c25234c651268e5d2", // free 26.12.15-SNAPSHOT b1860-rc
        "af746cfaf52ae5f0077adb949fe3d292970ce06d5c8a2699e2c38d8333a6b946"); // premium 26.12.15
    static final String BASE = "me/libraryaddict/disguise/utilities/reflection/ReflectionManager";
    static final String R4 = "me/libraryaddict/disguise/utilities/reflection/v26_R4/ReflectionManager";
    private static final String UTILITIES = "me/libraryaddict/disguise/utilities/DisguiseUtilities";
    private static final String MANAGER = "(Lme/libraryaddict/disguise/utilities/reflection/NmsVersion;)"
        + "Lme/libraryaddict/disguise/utilities/reflection/ReflectionManagerAbstract;";
    private static final String TRACKER = "(Lorg/bukkit/entity/Entity;)Lnet/minecraft/server/level/ChunkMap$TrackedEntity;";
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private DisguisesAdapter() {}

    static void inspect(JarFile file, PluginDescriptionFile meta) {
        if (!"LibsDisguises".equals(meta.getName())) return;
        try {
            if (meta.isFoliaSupported() && meta.getVersion().startsWith("26.12.15")
                    && PINS.contains(LegacyProfiles.fingerprint(file))) {
                REVIEWED.add(meta);
                return;
            }
            LoggerFactory.getLogger("SugarcaneLegacy")
                .warn("Skipped LibsDisguises Folia tracker adapter. Check version and jar build.");
        } catch (IOException | SecurityException ex) {
            LoggerFactory.getLogger("SugarcaneLegacy").warn("Could not verify LibsDisguises build", ex);
        }
    }

    public static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        boolean base = (BASE + ".class").equals(path);
        boolean r4 = (R4 + ".class").equals(path);
        if ((!base && !r4) || !REVIEWED.contains(meta)) return bytes;
        return base ? baseName(bytes) : tracker(bytes);
    }

    // Never append the "_Folia" suffix the reviewed builds do not ship.
    static byte[] baseName(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!BASE.equals(node.name)) throw new IllegalStateException("Unexpected LibsDisguises reflection class");
        int sites = 0;
        for (var method : node.methods) {
            if (!method.name.equals("getReflectionManager") || !method.desc.equals(MANAGER)) continue;
            for (var insn : method.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                        && call.owner.equals(UTILITIES) && call.name.equals("isRunningFolia") && call.desc.equals("()Z")) {
                    method.instructions.set(call, new InsnNode(Opcodes.ICONST_0));
                    sites++;
                }
            }
        }
        if (sites != 1) throw new IllegalStateException("Unexpected LibsDisguises Folia lookup shape");
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    // The Paper tracker reads the chunk map's entity map directly. Use the
    // ownership-checked moonrise lookup instead, as the Folia variant does.
    static byte[] tracker(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!R4.equals(node.name)) throw new IllegalStateException("Unexpected LibsDisguises v26_R4 class");
        int sites = 0;
        for (var method : node.methods) {
            if (!method.name.equals("getEntityTracker") || !method.desc.equals(TRACKER)) continue;
            var body = new InsnList();
            body.add(new VarInsnNode(Opcodes.ALOAD, 1));
            body.add(new TypeInsnNode(Opcodes.CHECKCAST, "org/bukkit/craftbukkit/entity/CraftEntity"));
            body.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "org/bukkit/craftbukkit/entity/CraftEntity",
                "getHandle", "()Lnet/minecraft/world/entity/Entity;", false));
            body.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "net/minecraft/world/entity/Entity",
                "moonrise$getTrackedEntity", "()Lnet/minecraft/server/level/ChunkMap$TrackedEntity;", false));
            body.add(new InsnNode(Opcodes.ARETURN));
            method.instructions.clear();
            method.instructions.add(body);
            method.tryCatchBlocks.clear();
            method.maxStack = 1;
            sites++;
        }
        if (sites != 1) throw new IllegalStateException("Unexpected LibsDisguises tracker shape");
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }
}
