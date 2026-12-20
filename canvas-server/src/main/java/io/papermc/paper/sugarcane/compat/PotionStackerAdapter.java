package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import org.bukkit.inventory.meta.ItemMeta;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

/** PotionStacker 1.0.0 sets a cooldown during PlayerInteractEvent, blocking the use that triggered it. */
public final class PotionStackerAdapter {
    private static final String TARGET = "com/secret/potionstacker/PotionStacker";
    private static final String META = "org/bukkit/inventory/meta/ItemMeta";
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private PotionStackerAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("PotionStacker".equals(meta.getName()) && "1.0.0".equals(meta.getVersion()) && !meta.isFoliaSupported()
                && TARGET.replace('/', '.').equals(meta.getMainClass())
                && "ec52147b84b958cb07b59566721d60b48824628629f41a803b777cf9cea23d7e".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    public static void normalize(ItemMeta meta, Integer size) {
        meta.setMaxStackSize(size);
        // Vanilla applies this on successful use in either hand, or at the end of a drink.
        // Keep any explicit duration or group on a custom potion intact.
        if (!meta.hasUseCooldown()) {
            var cooldown = meta.getUseCooldown();
            cooldown.setCooldownSeconds(1.0F);
            meta.setUseCooldown(cooldown);
        }
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!(TARGET + ".class").equals(path) || !REVIEWED.contains(meta)) return bytes;
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!TARGET.equals(node.name)) throw new IllegalStateException("Unexpected PotionStacker class");

        int interact = 0, inventory = 0, cooldown = 0;
        for (var method : node.methods) {
            boolean onInteract = method.name.equals("onPlayerInteract")
                && method.desc.equals("(Lorg/bukkit/event/player/PlayerInteractEvent;)V");
            boolean lambda = method.name.equals("lambda$onPlayerInteract$0") || method.name.equals("lambda$normalize$0");
            if (!onInteract && !(lambda && method.desc.equals("(L" + META + ";)V"))) continue;
            for (var insn : method.instructions.toArray()) {
                if (!(insn instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKEINTERFACE) continue;
                if (onInteract && call.owner.equals("org/bukkit/entity/Player") && call.name.equals("setCooldown")
                        && call.desc.equals("(Lorg/bukkit/Material;I)V")
                        && call.getPrevious() instanceof IntInsnNode ticks && ticks.operand == 20) {
                    // Drop only this eager write. Keep the existing hasCooldown cancellation branch.
                    method.instructions.insertBefore(call, new InsnNode(Opcodes.POP2));
                    method.instructions.set(call, new InsnNode(Opcodes.POP));
                    cooldown++;
                } else if (lambda && call.owner.equals(META) && call.name.equals("setMaxStackSize")
                        && call.desc.equals("(Ljava/lang/Integer;)V")) {
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC,
                        Type.getInternalName(PotionStackerAdapter.class), "normalize", "(L" + META + ";Ljava/lang/Integer;)V", false));
                    if (method.name.equals("lambda$normalize$0")) inventory++;
                    else interact++;
                }
            }
        }
        if (inventory != 1 || interact != 1 || cooldown != 1) {
            throw new IllegalStateException("Missing or ambiguous PotionStacker hooks");
        }
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }
}
