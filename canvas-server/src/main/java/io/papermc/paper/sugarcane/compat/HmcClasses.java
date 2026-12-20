package io.papermc.paper.sugarcane.compat;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import static org.objectweb.asm.Opcodes.*;

/** Transform only the call sites reviewed in the pinned 2.9.3 assembly. */
final class HmcClasses {
    static final String ROOT = "com/hibiscusmc/hmccosmetics/";
    static final String LISTENER = ROOT + "listener/PlayerConnectionListener";
    private static final String COMMAND = ROOT + "command/CosmeticCommand";
    private static final String MENUS = ROOT + "gui/Menus";
    private static final String PACKETS = ROOT + "packets/CosmeticPacketInterface";
    private static final String VIEWERS = ROOT + "util/packets/HMCCPacketManager";
    private static final String ACTION = "me/lojosho/hibiscuscommons/packets/PacketAction";
    private static final String SQL = ROOT + "database/types/SQLData";
    private static final String USER = ROOT + "user/CosmeticUser";
    private static final String PLUGIN = ROOT + "HMCCosmeticsPlugin";
    private static final String BRIDGE = Type.getInternalName(HmcAdapter.class);
    private static final String ROW = Type.getInternalName(HmcAdapter.Snapshot.class);
    private static final String PLAYER = "Lorg/bukkit/entity/Player;";
    private static final String API = "Lorg/bukkit/plugin/Plugin;";
    private static final String UUID = "Ljava/util/UUID;";
    private static final String FUTURE = "java/util/concurrent/CompletableFuture";
    private static final String STAGE = "L" + FUTURE + ";";

    private HmcClasses() {}

    private static MethodInsnNode plugin() {
        return new MethodInsnNode(INVOKESTATIC, PLUGIN, "getInstance", "()L" + PLUGIN + ";", false);
    }

    private static MethodInsnNode call(String name, String desc) {
        return new MethodInsnNode(INVOKESTATIC, BRIDGE, name, desc, false);
    }

    static byte[] transform(String name, byte[] bytes) {
        int expected = switch (name) {
            case LISTENER, COMMAND -> 1;
            case SQL -> 4;
            case MENUS -> 3;
            case PACKETS -> 10;
            case VIEWERS -> 1;
            default -> 0;
        };
        if (expected == 0) return bytes;
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!name.equals(node.name)) throw new IllegalStateException("Mismatched HMCCosmetics class");
        int edits = 0;
        for (var method : node.methods) {
            switch (name) {
                case LISTENER -> edits += join(method);
                case COMMAND -> {
                    if (!"onCommand".equals(method.name)) continue;
                    var guard = new InsnList();
                    var ready = new LabelNode();
                    guard.add(new VarInsnNode(ALOAD, 1));
                    guard.add(new VarInsnNode(ALOAD, 4));
                    guard.add(call("allowCommand", "(Lorg/bukkit/command/CommandSender;[Ljava/lang/String;)Z"));
                    guard.add(new JumpInsnNode(IFNE, ready));
                    // The diagnostic itself handled the command. No catalog mutation or cross-player lookup.
                    guard.add(new InsnNode(ICONST_1));
                    guard.add(new InsnNode(IRETURN));
                    guard.add(ready);
                    guard.add(new FrameNode(F_SAME, 0, null, 0, null));
                    method.instructions.insert(guard);
                    edits++;
                }
                case SQL -> edits += storage(method);
                case MENUS -> {
                    if (method.name.equals("addCooldown") || method.name.equals("getCooldown")
                            || method.name.equals("removeCooldown")) {
                        method.access |= ACC_SYNCHRONIZED;
                        edits++;
                    }
                }
                case PACKETS -> {
                    if (method.desc.startsWith("(" + PLAYER) && method.desc.endsWith(")L" + ACTION + ";")) {
                        // HC intercepts packets on Netty. Do not read or change a player's inventory there.
                        var guard = new InsnList();
                        var owned = new LabelNode();
                        guard.add(new VarInsnNode(ALOAD, 1));
                        guard.add(new MethodInsnNode(INVOKESTATIC, "org/bukkit/Bukkit", "isOwnedByCurrentRegion",
                            "(Lorg/bukkit/entity/Entity;)Z", false));
                        guard.add(new JumpInsnNode(IFNE, owned));
                        guard.add(new FieldInsnNode(GETSTATIC, ACTION, "NOTHING", "L" + ACTION + ";"));
                        guard.add(new InsnNode(ARETURN));
                        guard.add(owned);
                        guard.add(new FrameNode(F_SAME, 0, null, 0, null));
                        method.instructions.insert(guard);
                        edits++;
                    }
                }
                case VIEWERS -> {
                    if ("getViewers".equals(method.name) && "(Lorg/bukkit/Location;)Ljava/util/List;".equals(method.desc)) {
                        for (var insn : method.instructions.toArray()) {
                            if (insn.getOpcode() == ARETURN) {
                                method.instructions.insertBefore(insn, call("ownedViewers", "(Ljava/util/List;)Ljava/util/List;"));
                                edits++;
                            }
                        }
                    }
                }
            }
        }
        if (edits != expected) throw new IllegalStateException("Unexpected HMCCosmetics sites in " + name + ": " + edits);
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static int join(MethodNode method) {
        if (!"loadUserData".equals(method.name) || !("(" + PLAYER + ")V").equals(method.desc)) return 0;
        int edits = 0;
        for (var insn : method.instructions.toArray()) {
            if (!(insn instanceof MethodInsnNode then) || !FUTURE.equals(then.owner) || !"thenAccept".equals(then.name)
                    || !(then.getPrevious() instanceof InvokeDynamicInsnNode factory)
                    || !(factory.bsmArgs[1] instanceof Handle target) || !LISTENER.equals(target.getOwner())
                    || !"lambda$loadUserData$3".equals(target.getName())
                    || !("(" + UUID + "L" + ROOT + "database/UserData;)V").equals(target.getDesc())) continue;
            // Bind the inner initialization body, not the outer lambda that schedules it without an owner.
            factory.bsmArgs[1] = new Handle(H_INVOKESTATIC, LISTENER, "lambda$loadUserData$2", target.getDesc(), false);
            method.instructions.insertBefore(then, new VarInsnNode(ALOAD, 1));
            method.instructions.insertBefore(then, plugin());
            method.instructions.set(then, call("load", "(" + STAGE + "Ljava/util/function/Consumer;" + PLAYER + API + ")" + STAGE));
            edits++;
        }
        return edits;
    }

    private static int storage(MethodNode method) {
        int edits = 0;
        for (var insn : method.instructions.toArray()) {
            if ("save".equals(method.name) && insn instanceof InvokeDynamicInsnNode factory
                    && factory.bsmArgs[1] instanceof Handle save && "lambda$save$1".equals(save.getName())) {
                writeSnapshot(method, factory, save);
                return 1;
            }
            if (!(insn instanceof MethodInsnNode op)) continue;
            if ("get".equals(method.name) && FUTURE.equals(op.owner) && "supplyAsync".equals(op.name)) {
                method.instructions.insertBefore(op, new VarInsnNode(ALOAD, 1));
                method.instructions.insertBefore(op, plugin());
                method.instructions.set(op, call("read", "(Ljava/util/function/Supplier;" + UUID + API + ")" + STAGE));
                edits++;
            }
            if ("lambda$get$0".equals(method.name) && "java/sql/SQLException".equals(op.owner)
                    && "printStackTrace".equals(op.name)) {
                method.instructions.set(op, call("failedRead", "(Ljava/sql/SQLException;)V"));
                edits++;
            }
        }
        if ("lambda$save$1".equals(method.name) && ("(L" + USER + ";)V").equals(method.desc)) {
            changeWriter(method);
            edits++;
        }
        return edits;
    }

    private static void writeSnapshot(MethodNode method, InvokeDynamicInsnNode factory, Handle save) {
        // Keep the original JDBC lambda and its resource handling. Only its captured value changes.
        factory.desc = "(L" + SQL + ";L" + ROW + ";)Ljava/lang/Runnable;";
        factory.bsmArgs[1] = new Handle(save.getTag(), SQL, save.getName(), "(L" + ROW + ";)V", false);
        var code = method.instructions;
        code.clear();
        method.tryCatchBlocks.clear();
        if (method.localVariables != null) method.localVariables.clear();
        code.add(plugin());
        code.add(new VarInsnNode(ALOAD, 1));
        code.add(new MethodInsnNode(INVOKEVIRTUAL, USER, "getUniqueId", "()" + UUID, false));
        code.add(call("checkSnapshot", "(" + API + UUID + ")V"));
        code.add(plugin());
        code.add(new TypeInsnNode(NEW, ROW));
        code.add(new InsnNode(DUP));
        code.add(new VarInsnNode(ALOAD, 1));
        code.add(new MethodInsnNode(INVOKEVIRTUAL, USER, "getUniqueId", "()" + UUID, false));
        code.add(new VarInsnNode(ALOAD, 0));
        code.add(new VarInsnNode(ALOAD, 1));
        code.add(new MethodInsnNode(INVOKEVIRTUAL, SQL, "serializeData", "(L" + USER + ";)Ljava/lang/String;", false));
        code.add(new MethodInsnNode(INVOKESPECIAL, ROW, "<init>", "(" + UUID + "Ljava/lang/String;)V", false));
        code.add(new InsnNode(DUP));
        code.add(new VarInsnNode(ALOAD, 0));
        code.add(new InsnNode(SWAP));
        code.add(factory);
        code.add(call("save", "(" + API + "L" + ROW + ";Ljava/lang/Runnable;)V"));
        code.add(new InsnNode(RETURN));
    }

    static void changeWriter(MethodNode method) {
        method.desc = "(L" + ROW + ";)V";
        if (method.localVariables != null) method.localVariables.clear();
        int edits = 0;
        for (var insn : method.instructions.toArray()) {
            if (insn instanceof FrameNode frame && frame.local != null) {
                java.util.Collections.replaceAll(frame.local, USER, ROW);
            }
            if (!(insn instanceof MethodInsnNode op)) continue;
            if (USER.equals(op.owner) && "getUniqueId".equals(op.name)) {
                op.owner = ROW;
                op.name = "id";
                edits++;
            } else if (SQL.equals(op.owner) && "serializeData".equals(op.name)
                    && op.getPrevious().getPrevious() instanceof VarInsnNode receiver && receiver.var == 0) {
                method.instructions.remove(receiver);
                op.owner = ROW;
                op.name = "value";
                op.desc = "()Ljava/lang/String;";
                edits++;
            }
        }
        if (edits != 2) throw new IllegalStateException("Unexpected cosmetics writer");
    }
}
