package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandle;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** InventoryRollbackPlus 1.8.6. Keep storage work async and resume on the original live entity. */
public final class RollbackAdapter {
    private static final String BASE = "me/danjono/inventoryrollback/";
    private static final String MC_VERSION = "com/nuclyon/technicallycoded/inventoryrollback/bukkitversion/MCVersion";
    private static final String COMMANDS = BASE + "commands/Commands";
    private static final String SAVE = BASE + "inventory/SaveInventory";
    private static final String LISTENER = BASE + "listeners/ClickGUI";
    private static final String CLICK = LISTENER + "$";
    private static final String MENU = BASE + "gui/menu/";
    private static final String PREVIEW = MENU + "MainInventoryBackupMenu";
    private static final String PLAYER = "Lorg/bukkit/entity/Player;";
    private static final String SENDER = "Lorg/bukkit/command/CommandSender;";
    private static final String INVENTORY = "Lorg/bukkit/inventory/Inventory;";
    private static final String ITEM = "Lorg/bukkit/inventory/ItemStack;";
    private static final String HANDLE = "Ljava/lang/invoke/MethodHandle;";
    private static final String BRIDGE = Type.getInternalName(RollbackAdapter.class);
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<String> CLASSES = Set.of(MC_VERSION, COMMANDS, SAVE, PREVIEW, MENU + "PlayerMenu", MENU + "RollbackListMenu",
        MENU + "MainMenu", CLICK + "1", CLICK + "2", CLICK + "3", CLICK + "4", CLICK + "5", CLICK + "6", LISTENER);

    private RollbackAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("InventoryRollbackPlus".equals(meta.getName())
                && "58dbab0962c48730241fe7bd2d235a296cc41fa0fdb99f0249cb1fe1d0f7bc85".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    static boolean applies(PluginMeta meta, String path) {
        return path.endsWith(".class") && CLASSES.contains(path.substring(0, path.length() - 6))
            && REVIEWED.contains(meta);
    }

    private static LegacyCompat.Session session() {
        LegacyCompat.Session session = LegacyCompat.callerSession();
        if (session == null || !session.live() || !REVIEWED.contains(session.plugin.getPluginMeta())) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Expected the reviewed InventoryRollbackPlus session");
        }
        return session;
    }

    private static void follow(LegacyCompat.Session session, Player player, Runnable action) {
        Runnable online = () -> {
            if (player.isOnline()) action.run();
        };
        LegacyCompat.submit(session, new Owner.Following(player), online, 1, -1);
    }

    public static void backup(Object commands, CommandSender sender, Player player, MethodHandle snapshot) {
        LegacyCompat.Session session = session();
        // The original permission/argument checks have already run. Force-all uses
        // the same per-player snapshot and acknowledgement, never a premature batch success.
        if (player == null) {
            for (Player online : Bukkit.getOnlinePlayers()) backupOne(session, commands, sender, online, snapshot);
        } else {
            backupOne(session, commands, sender, player, snapshot);
        }
    }

    private static void backupOne(LegacyCompat.Session session, Object commands, CommandSender sender, Player player,
                                  MethodHandle snapshot) {
        follow(session, player, () -> {
            try {
                snapshot.invoke(commands, sender, (String[]) null, player, player);
            } catch (Throwable failure) {
                throw new IllegalStateException("Failed to take inventory snapshot", failure);
            }
        });
    }

    public static void resume(Object request, Object data, Player player, MethodHandle apply) {
        follow(session(), player, () -> {
            try {
                apply.invoke(request, data);
            } catch (Throwable failure) {
                throw new IllegalStateException("Could not apply inventory backup", failure);
            }
        });
    }

    // Only the reviewed calls in the owner continuation reach this method. If an
    // operation fails, stop before the plugin's unconditional success messages.
    public static Future<?> local(BukkitScheduler scheduler, Plugin plugin, Callable<?> action, Player player) throws Exception {
        if (session().plugin != plugin || !Bukkit.isOwnedByCurrentRegion(player) || !player.isOnline()) {
            throw new IllegalStateException("Inventory rollback requires the online player's owner");
        }
        return CompletableFuture.completedFuture(action.call());
    }

    public static void menuSlot(Inventory menu, int slot, ItemStack item, Player viewer) {
        follow(session(), viewer, () -> {
            if (menu.getViewers().contains(viewer)) menu.setItem(slot, item);
        });
    }

    public static void preview(Player viewer, Inventory menu, ItemStack[] contents, ItemStack[] armor) {
        if (!Bukkit.isOwnedByCurrentRegion(viewer)) throw new IllegalStateException("Preview off viewer owner");
        if (!menu.getViewers().contains(viewer)) return;
        // Publish the complete preview in one owner tick. Keep hotbar and equipment
        // in the plugin's display slots, leaving the bottom row of controls alone.
        if (contents != null) {
            for (int i = 0; i < Math.min(contents.length, 36); i++) {
                if (contents[i] != null) menu.setItem(i < 9 ? 27 + i : i - 9, contents[i]);
            }
        }
        boolean separate = armor != null && armor.length > 0;
        ItemStack[] equipment = separate ? armor : contents;
        int slot = 44;
        if (equipment != null) {
            for (int i = separate ? 0 : 36; i < equipment.length && slot >= 36; i++) {
                if (equipment[i] != null) menu.setItem(slot--, equipment[i]);
            }
        }
    }

    static byte[] adapt(String path, byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        String type = reader.getClassName();
        if (!(type + ".class").equals(path) || !CLASSES.contains(type)) throw new IllegalStateException("Unexpected rollback class");
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        if (type.equals(SAVE)) {
            // The rate limiter table is the only HashMap in this class. Its entries
            // are still used exclusively on each corresponding player's owner.
            reader.accept(new ClassRemapper(writer, new SimpleRemapper("java/util/HashMap", "java/util/concurrent/ConcurrentHashMap")), 0);
        } else {
            ClassNode node = new ClassNode();
            reader.accept(node, ClassReader.EXPAND_FRAMES | ClassReader.SKIP_DEBUG);
            if (type.equals(MC_VERSION)) versionParser(node);
            else if (type.equals(COMMANDS)) commands(node);
            else if (type.equals(PREVIEW)) preview(node);
            else if (type.equals(LISTENER)) chestFeedback(node);
            else if (type.startsWith(CLICK)) worker(node);
            else menu(node);
            node.accept(writer);
        }
        return writer.toByteArray();
    }

    // 1.8.6 uses v26_R6 for 26.4 but lacks the 26.4.1 enum constant. Keep the
    // alias inside its version lookup, never change what Bukkit reports to plugins.
    public static String lookupVersion(String version) {
        return "26.4.1".equals(version) ? "26.4" : version;
    }

    private static void versionParser(ClassNode node) {
        MethodNode parser = method(node, "fromMcVersion");
        if ((parser.access & Opcodes.ACC_STATIC) == 0 || !parser.desc.equals("(Ljava/lang/String;)L" + MC_VERSION + ";")) {
            throw new IllegalStateException("Unexpected InventoryRollbackPlus version parser");
        }
        parser.instructions.insert(new VarInsnNode(Opcodes.ASTORE, 0));
        parser.instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "lookupVersion", "(Ljava/lang/String;)Ljava/lang/String;", false));
        parser.instructions.insert(new VarInsnNode(Opcodes.ALOAD, 0));
    }

    private static MethodNode method(ClassNode node, String name) {
        return node.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow();
    }

    private static MethodNode split(ClassNode node, MethodNode source, AbstractInsnNode first, String descriptor) {
        MethodNode part = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC, "sugarcane$apply", descriptor, null, null);
        while (first != null) {
            AbstractInsnNode next = first.getNext();
            source.instructions.remove(first);
            part.instructions.add(first);
            first = next;
        }
        source.tryCatchBlocks.removeIf(block -> {
            if (!part.instructions.contains(block.start)) return false;
            part.tryCatchBlocks.add(block);
            return true;
        });
        node.methods.add(part);
        return part;
    }

    private static void commands(ClassNode node) {
        MethodNode one = method(node, "forceBackupPlayer");
        AbstractInsnNode first = one.instructions.getFirst();
        while (!(first instanceof TypeInsnNode allocation && allocation.desc.equals(SAVE))) first = first.getNext();
        // Preserve the original local indices for sender, args, OfflinePlayer and Player.
        MethodNode save = split(node, one, first, "(" + SENDER + "[Ljava/lang/String;Lorg/bukkit/OfflinePlayer;" + PLAYER + ")V");
        MethodNode all = method(node, "forceBackupAll");
        all.instructions.clear();
        all.tryCatchBlocks.clear();
        for (MethodNode target : new MethodNode[] {one, all}) {
            target.visitVarInsn(Opcodes.ALOAD, 0);
            target.visitVarInsn(Opcodes.ALOAD, 1);
            if (target == one) target.visitVarInsn(Opcodes.ALOAD, 4);
            else target.visitInsn(Opcodes.ACONST_NULL);
            target.visitLdcInsn(new Handle(Opcodes.H_INVOKESPECIAL, node.name, save.name, save.desc, false));
            target.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "backup", "(Ljava/lang/Object;" + SENDER + PLAYER + HANDLE + ")V", false);
            target.visitInsn(Opcodes.RETURN);
        }
    }

    // The stock click handler plays the sound and reports success *before* the
    // worker has even loaded the chest. Capture staff on the request and move the
    // original, localized feedback to the end of the target's continuation.
    private static void chestFeedback(ClassNode node) {
        MethodNode handler = method(node, "enderChestBackupMenu");
        MethodInsnNode schedule = null;
        for (AbstractInsnNode insn : handler.instructions) {
            if (insn instanceof MethodInsnNode call && call.owner.equals(CLICK + "6")
                    && call.name.equals("runTaskAsynchronously")) schedule = call;
        }
        if (schedule == null || schedule.getNext().getOpcode() != Opcodes.POP) {
            throw new IllegalStateException("Unexpected Ender Chest scheduler call");
        }
        AbstractInsnNode loadPlugin = schedule.getPrevious().getPrevious();
        handler.instructions.insertBefore(loadPlugin, new InsnNode(Opcodes.DUP));
        handler.instructions.insertBefore(loadPlugin, new VarInsnNode(Opcodes.ALOAD, 2));
        handler.instructions.insertBefore(loadPlugin, new FieldInsnNode(Opcodes.PUTFIELD, CLICK + "6", "sugarcane$staff", PLAYER));

        MethodNode feedback = new MethodNode(Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, "sugarcane$feedback",
            "(" + PLAYER + PLAYER + ")V", null, null);
        AbstractInsnNode cursor = schedule.getNext().getNext();
        int frames = 0;
        while (cursor.getOpcode() != Opcodes.GOTO) {
            AbstractInsnNode next = cursor.getNext();
            if (cursor instanceof VarInsnNode load) {
                load.var = switch (load.var) {
                    case 2 -> 0;    // staff
                    case 5, 8 -> 1; // offlinePlayer and its cast to Player
                    default -> throw new IllegalStateException("Unexpected Ender Chest local");
                };
            } else if (cursor instanceof FrameNode frame) {
                frame.local = java.util.List.of("org/bukkit/entity/Player", "org/bukkit/entity/Player");
                frames++;
            }
            handler.instructions.remove(cursor);
            feedback.instructions.add(cursor);
            cursor = next;
        }
        if (frames != 2) throw new IllegalStateException("Unexpected Ender Chest feedback");
        feedback.visitInsn(Opcodes.RETURN);
        node.methods.add(feedback);
    }

    private static void completeChest(ClassNode node, MethodNode apply) {
        node.fields.add(new FieldNode(Opcodes.ACC_SYNTHETIC, "sugarcane$staff", PLAYER, null, null));
        // A failed decode can produce null. Never replace the live chest with
        // an empty array in this case. Valid empty inventories are arrays.
        MethodNode replace = method(node, "lambda$run$0");
        MethodInsnNode read = (MethodInsnNode) replace.instructions.getFirst().getNext();
        if (!read.name.equals("getEnderChest")) throw new IllegalStateException("Unexpected Ender Chest read");
        replace.instructions.insert(read, new InsnNode(Opcodes.POP));
        replace.instructions.insert(read, new MethodInsnNode(Opcodes.INVOKESTATIC, "java/util/Objects", "requireNonNull",
            "(Ljava/lang/Object;)Ljava/lang/Object;", false));
        replace.instructions.insert(read, new InsnNode(Opcodes.DUP));

        AbstractInsnNode end = apply.instructions.getLast();
        if (end.getOpcode() != Opcodes.RETURN) throw new IllegalStateException("Unexpected Ender Chest return");
        apply.instructions.remove(end);
        for (String field : new String[] {"sugarcane$staff", "val$player"}) {
            apply.visitVarInsn(Opcodes.ALOAD, 0);
            apply.visitFieldInsn(Opcodes.GETFIELD, node.name, field, PLAYER);
        }
        apply.visitMethodInsn(Opcodes.INVOKESTATIC, LISTENER, "sugarcane$feedback", "(" + PLAYER + PLAYER + ")V", false);
        apply.visitInsn(Opcodes.RETURN);
    }

    private static void worker(ClassNode node) {
        MethodNode run = method(node, "run");
        // Both storage branches converge with only this and the loaded PlayerData
        // live. Preserve those slots and all handlers belonging to the continuation.
        AbstractInsnNode cursor = run.instructions.getFirst();
        while (cursor.getOpcode() != Opcodes.IF_ACMPNE) cursor = cursor.getNext();
        AbstractInsnNode boundary = ((JumpInsnNode) cursor).label.getNext();
        if (!(boundary instanceof FrameNode frame) || frame.local.size() != 2 || !frame.stack.isEmpty()
                || !(BASE + "data/PlayerData").equals(frame.local.get(1))) {
            throw new IllegalStateException("Unexpected rollback worker boundary");
        }
        MethodNode apply = split(node, run, boundary.getNext(), "(L" + BASE + "data/PlayerData;)V");
        boolean restoring = (CLICK + "2").equals(node.name);
        boolean chest = (CLICK + "6").equals(node.name);
        if (chest) completeChest(node, apply);
        // A failed storage read used to fall through into the success path.
        for (AbstractInsnNode insn : run.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call && call.name.equals("printStackTrace")) {
                run.instructions.insert(call, new InsnNode(Opcodes.RETURN));
            }
        }
        String field = restoring || chest ? "val$player" : "val$staff";
        run.visitVarInsn(Opcodes.ALOAD, 0);
        run.visitVarInsn(Opcodes.ALOAD, 1);
        run.visitVarInsn(Opcodes.ALOAD, 0);
        run.visitFieldInsn(Opcodes.GETFIELD, node.name, field, PLAYER);
        run.visitLdcInsn(new Handle(Opcodes.H_INVOKESPECIAL, node.name, apply.name, apply.desc, false));
        run.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "resume", "(Ljava/lang/Object;Ljava/lang/Object;" + PLAYER + HANDLE + ")V", false);
        run.visitInsn(Opcodes.RETURN);
        int sites = 0;
        for (AbstractInsnNode insn : apply.instructions.toArray()) {
            if (insn instanceof MethodInsnNode call && call.owner.equals("org/bukkit/scheduler/BukkitScheduler")
                    && call.name.equals("callSyncMethod")) {
                apply.instructions.insertBefore(call, new VarInsnNode(Opcodes.ALOAD, 0));
                apply.instructions.insertBefore(call, new FieldInsnNode(Opcodes.GETFIELD, node.name, field, PLAYER));
                apply.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "local",
                    "(Lorg/bukkit/scheduler/BukkitScheduler;Lorg/bukkit/plugin/Plugin;Ljava/util/concurrent/Callable;"
                        + PLAYER + ")Ljava/util/concurrent/Future;", false));
                sites++;
            }
        }
        if (sites != (restoring ? 3 : 1)) throw new IllegalStateException("Unexpected rollback worker calls");
    }

    private static void menu(ClassNode node) {
        int sites = 0;
        for (MethodNode method : node.methods) {
            if (method.name.equals("createInventory")) continue;
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call && call.owner.equals("org/bukkit/inventory/Inventory")
                        && call.name.equals("setItem")) {
                    method.instructions.insertBefore(call, new VarInsnNode(Opcodes.ALOAD, 0));
                    method.instructions.insertBefore(call, new FieldInsnNode(Opcodes.GETFIELD, node.name, "staff", PLAYER));
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "menuSlot",
                        "(" + INVENTORY + "I" + ITEM + PLAYER + ")V", false));
                    sites++;
                }
            }
        }
        if (sites != (node.name.equals(MENU + "PlayerMenu") ? 6 : 2)) throw new IllegalStateException("Unexpected rollback menu writes");
    }

    private static void preview(ClassNode node) {
        MethodNode render = method(node, "showBackupItems");
        render.instructions.clear();
        render.tryCatchBlocks.clear();
        for (String field : new String[] {"staff", "inventory", "mainInventory", "armor"}) {
            render.visitVarInsn(Opcodes.ALOAD, 0);
            render.visitFieldInsn(Opcodes.GETFIELD, node.name, field,
                field.equals("staff") ? PLAYER : field.equals("inventory") ? INVENTORY : "[" + ITEM);
        }
        render.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "preview",
            "(" + PLAYER + INVENTORY + "[" + ITEM + "[" + ITEM + ")V", false);
        render.visitInsn(Opcodes.RETURN);
    }
}
