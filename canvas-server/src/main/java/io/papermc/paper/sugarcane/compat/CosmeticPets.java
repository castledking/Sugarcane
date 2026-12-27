package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.jar.JarFile;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.java.JavaPlugin;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * UltraCosmetics 3.17-DEV-b3 updates a pet from its owner's thread, so every update fails while they are in different
 * regions. Sending the pet after its owner is not enough: a move between regions rebuilds the mob without the
 * plugin's goals, and it no longer follows anyone. The plugin already removes the pet on its own thread and spawns a
 * new one when the owner changes worlds. The same now happens when the owner changes regions.
 */
public final class CosmeticPets {
    private static final Logger LOGGER = LoggerFactory.getLogger("SugarcaneLegacy");
    static final String PIN = "593ec7c498d203fe623fe28df524c47ca381db35ae2155fc3e4973a70e6eba76";
    private static final String ROOT = "be/isach/ultracosmetics/", SELF = Type.getInternalName(CosmeticPets.class);
    static final String PET = ROOT + "cosmetics/pets/Pet";
    static final String GOAL = ROOT + "util/PetPathfinder";
    private static final String TELEPORT = "org/bukkit/event/player/PlayerTeleportEvent";
    private static final int MARGIN = 8; // Chunks. The server moves an entity in place under the same condition.
    private static final Set<PluginMeta> ENABLED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private CosmeticPets() {}

    static void inspect(PluginMeta meta, JarFile file) {
        if (!"UltraCosmetics".equals(meta.getName())) return;
        try {
            review(meta, LegacyProfiles.fingerprint(file));
        } catch (IOException | SecurityException ex) {
            LOGGER.warn("Cannot verify {} for its pets", meta.getName(), ex);
        }
    }

    static void review(PluginMeta meta, String fingerprint) {
        if ("UltraCosmetics".equals(meta.getName()) && meta.isFoliaSupported() && PIN.equals(fingerprint)) ENABLED.add(meta);
    }

    /** A pet in another region counts as being in another world, which makes the plugin replace it. */
    public static World world(Entity pet) {
        return Bukkit.isOwnedByCurrentRegion(pet) ? pet.getWorld() : null;
    }

    /** A flying owner's pet hangs from a second mob. It goes with the replaced pet, and the plugin spawns another. */
    public static void release(Object pet, Entity lift) {
        if (lift != null) lift.getScheduler().run(JavaPlugin.getProvidingPlugin(pet.getClass()), task -> lift.remove(), null);
    }

    /** Whether a teleport from this thread keeps the same mob. */
    public static boolean keeps(Location target) {
        return Bukkit.isOwnedByCurrentRegion(target, MARGIN);
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        boolean pet = (PET + ".class").equals(path);
        if ((!pet && !(GOAL + ".class").equals(path)) || !ENABLED.contains(meta)) return bytes;
        ClassNode node = new ClassNode();
        ClassReader reader = new ClassReader(bytes);
        reader.accept(node, 0);
        int sites = 0;
        for (MethodNode method : node.methods) {
            switch (method.name + method.desc) {
                case "run()V" -> sites += pet ? replace(method) : 0;
                case "onPlayerTeleport(L" + TELEPORT + ";)V" -> sites += pet ? listen(method) : 0;
                case "tick()V" -> sites += pet ? 0 : follow(method);
                default -> {}
            }
        }
        if (!(pet ? PET : GOAL).equals(node.name) || sites != (pet ? 3 : 1)) throw new IllegalStateException("Unexpected pet code in " + path);
        ClassWriter writer = new ClassWriter(reader, 0);
        node.accept(writer);
        if (pet) LOGGER.info("Pets of {} return to owners who changed regions", meta.getDisplayName());
        return writer.toByteArray();
    }

    /** The plugin compares worlds once, and removes the pet only when they differ. */
    private static int replace(MethodNode method) {
        int sites = 0;
        for (AbstractInsnNode code : method.instructions) {
            if (!(code instanceof MethodInsnNode call)) continue;
            if ("getWorld".equals(call.name) && "org/bukkit/entity/Mob".equals(call.owner)) {
                method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, SELF, "world",
                    "(Lorg/bukkit/entity/Entity;)Lorg/bukkit/World;", false));
                sites++;
            } else if ("removeEntity".equals(call.name) && "()V".equals(call.desc)) {
                InsnList release = new InsnList();
                release.add(new VarInsnNode(Opcodes.ALOAD, 0));
                release.add(new VarInsnNode(Opcodes.ALOAD, 0));
                release.add(new FieldInsnNode(Opcodes.GETFIELD, PET, "airlift", "Lorg/bukkit/entity/Mob;"));
                release.add(new MethodInsnNode(Opcodes.INVOKESTATIC, SELF, "release", "(Ljava/lang/Object;Lorg/bukkit/entity/Entity;)V", false));
                release.add(new VarInsnNode(Opcodes.ALOAD, 0));
                release.add(new InsnNode(Opcodes.ACONST_NULL));
                release.add(new FieldInsnNode(Opcodes.PUTFIELD, PET, "airlift", "Lorg/bukkit/entity/Mob;"));
                method.instructions.insertBefore(call, release);
                method.maxStack = Math.max(method.maxStack, 3);
                sites++;
            }
        }
        return sites;
    }

    private static int listen(MethodNode method) {
        InsnList guard = new InsnList();
        guard.add(new VarInsnNode(Opcodes.ALOAD, 1));
        guard.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, TELEPORT, "getTo", "()Lorg/bukkit/Location;", false));
        method.instructions.insert(unlessKept(guard));
        return 1;
    }

    /** The goal teleports a pet that fell behind, then steers it. Both need the target in this region. */
    private static int follow(MethodNode method) {
        AbstractInsnNode start = null, last = null;
        int sites = 0;
        for (AbstractInsnNode code : method.instructions) {
            if (!(code instanceof MethodInsnNode call)) continue;
            if (call.getOpcode() == Opcodes.INVOKESTATIC && (ROOT + "UltraCosmeticsData").equals(call.owner)) last = code;
            if (!"teleportAsync".equals(call.name)) continue;
            if (!(code.getPrevious() instanceof VarInsnNode target) || target.var != 1) return 0;
            start = last;
            sites++;
        }
        if (start == null || sites != 1) return 0;
        InsnList guard = new InsnList();
        guard.add(new VarInsnNode(Opcodes.ALOAD, 1));
        method.instructions.insertBefore(start, unlessKept(guard));
        return 1;
    }

    /** Return unless {@link #keeps} accepts the location the given code leaves on the stack. */
    private static InsnList unlessKept(InsnList code) {
        LabelNode kept = new LabelNode();
        code.add(new MethodInsnNode(Opcodes.INVOKESTATIC, SELF, "keeps", "(Lorg/bukkit/Location;)Z", false));
        code.add(new JumpInsnNode(Opcodes.IFNE, kept));
        code.add(new InsnNode(Opcodes.RETURN));
        code.add(kept);
        code.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
        return code;
    }
}
