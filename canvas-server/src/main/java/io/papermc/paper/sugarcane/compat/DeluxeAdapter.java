package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandle;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.component.CustomData;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** DeluxeMenus 1.14.1-Release. Keep item construction and placeholder calls with the viewer. */
public final class DeluxeAdapter {
    private static final String BASE = "com/extendedclip/deluxemenus/";
    private static final String MENU = BASE + "menu/Menu";
    private static final String HOLDER = MENU + "Holder";
    private static final String NBT = BASE + "nbt/NbtProvider";
    private static final String MARKER = BASE + "dupe/MenuItemMarker";
    private static final String STACK = "Lorg/bukkit/inventory/ItemStack;";
    private static final String PLAYER = "Lorg/bukkit/entity/Player;";
    private static final String BRIDGE = Type.getInternalName(DeluxeAdapter.class);
    private static final Set<String> PATHS = Set.of(MENU + ".class", HOLDER + ".class", NBT + ".class");
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private DeluxeAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("DeluxeMenus".equals(meta.getName())
                && "3533de2484f77ba23db05f4ff3a53b227cc916ec8f2be36dc0045a3266d067b9".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    static boolean applies(PluginMeta meta, String path) {
        return PATHS.contains(path) && REVIEWED.contains(meta);
    }

    public static void requireViewer(Player viewer, Player placeholders) {
        if (Bukkit.isStopping() || !Bukkit.isOwnedByCurrentRegion(viewer)
                || (placeholders != null && placeholders != viewer)) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] DeluxeMenus requires the viewer's owner and own placeholders");
        }
    }

    public static BukkitTask render(BukkitScheduler scheduler, Plugin plugin, Runnable work, Player viewer) {
        var session = LegacyCompat.callerSession();
        if (session == null || !session.live() || session.plugin != plugin || !REVIEWED.contains(plugin.getPluginMeta())
                || work.getClass().getClassLoader() != plugin.getClass().getClassLoader()) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Expected the reviewed DeluxeMenus renderer");
        }
        Runnable guarded = () -> {
            if (viewer.isOnline()) work.run();
        };
        return LegacyCompat.submit(session, new Owner.Following(viewer), guarded, 1, -1);
    }

    // The bundled reflection provider predates data components. Its public setters
    // return new stacks. Preserve unrelated data and never mutate the input.
    private static ItemStack edit(ItemStack item, Consumer<CompoundTag> change) {
        if (item == null || item.isEmpty()) return item;
        var copy = CraftItemStack.asNMSCopy(item);
        CustomData.update(DataComponents.CUSTOM_DATA, copy, change);
        return CraftItemStack.asBukkitCopy(copy);
    }

    public static ItemStack setString(ItemStack item, String key, String value) {
        return edit(item, tag -> tag.putString(key, value));
    }

    public static ItemStack setInt(ItemStack item, String key, int value) {
        return edit(item, tag -> tag.putInt(key, value));
    }

    public static ItemStack setShort(ItemStack item, String key, short value) {
        return edit(item, tag -> tag.putShort(key, value));
    }

    public static ItemStack setByte(ItemStack item, String key, byte value) {
        return edit(item, tag -> tag.putByte(key, value));
    }

    public static ItemStack setBoolean(ItemStack item, String key, boolean value) {
        return edit(item, tag -> tag.putBoolean(key, value));
    }

    public static ItemStack removeKey(ItemStack item, String key) {
        return edit(item, tag -> tag.remove(key));
    }

    public static String getString(ItemStack item, String key) {
        var tag = (CompoundTag)getTag(asNMSCopy(item));
        return tag == null ? null : tag.getString(key).orElse(null);
    }

    public static boolean hasKey(ItemStack item, String key) {
        var tag = (CompoundTag)getTag(asNMSCopy(item));
        return tag != null && tag.contains(key);
    }

    public static Object asNMSCopy(ItemStack item) {
        return CraftItemStack.asNMSCopy(item);
    }

    public static ItemStack asBukkitCopy(Object item) {
        return CraftItemStack.asBukkitCopy((net.minecraft.world.item.ItemStack)item);
    }

    public static Object getTag(Object item) {
        if (!(item instanceof net.minecraft.world.item.ItemStack stack)) return null;
        var data = stack.get(DataComponents.CUSTOM_DATA);
        return data == null ? null : data.copyTag();
    }

    public static ItemStack markRefresh(ItemStack item, Object marker, MethodHandle mark) throws Throwable {
        return item == null ? null : (ItemStack)mark.invoke(marker, item);
    }

    private static void replaceProvider(MethodNode method) {
        method.instructions.clear();
        method.tryCatchBlocks.clear();
        if (method.localVariables != null) method.localVariables.clear();
        if (method.name.equals("<clinit>")) {
            method.visitInsn(Opcodes.RETURN);
            return;
        }
        if (method.name.equals("isAvailable") && method.desc.equals("()Z")) {
            method.visitInsn(Opcodes.ICONST_1);
        } else {
            int slot = 0;
            for (Type arg : Type.getArgumentTypes(method.desc)) {
                method.visitVarInsn(arg.getOpcode(Opcodes.ILOAD), slot);
                slot += arg.getSize();
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, method.name, method.desc, false);
        }
        method.visitInsn(Type.getReturnType(method.desc).getOpcode(Opcodes.IRETURN));
    }

    static byte[] adapt(String path, byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassNode node = new ClassNode();
        reader.accept(node, 0);
        if (!PATHS.contains(path) || !(node.name + ".class").equals(path)) {
            throw new IllegalStateException("Unexpected DeluxeMenus class");
        }
        int sites = 0;
        for (MethodNode method : node.methods) {
            if (node.name.equals(NBT)) {
                int api = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
                if ((method.access & api) == api || method.name.equals("<clinit>")) {
                    replaceProvider(method);
                    sites++;
                }
                continue;
            }
            boolean open = node.name.equals(MENU) && method.name.equals("openMenu")
                    && method.desc.equals("(" + PLAYER + "Ljava/util/Map;" + PLAYER + ")V");
            boolean refresh = node.name.equals(HOLDER) && method.name.equals("refreshMenu");
            if (open) {
                var guard = new InsnList();
                guard.add(new VarInsnNode(Opcodes.ALOAD, 1));
                guard.add(new VarInsnNode(Opcodes.ALOAD, 3));
                guard.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "requireViewer", "(" + PLAYER + PLAYER + ")V", false));
                method.instructions.insert(guard);
                sites++;
            }
            for (var insn : method.instructions.toArray()) {
                if (node.name.equals(MENU) && method.name.equals("<clinit>")) {
                    // Viewer additions/removals can race iteration on another owner.
                    if (insn instanceof TypeInsnNode type && type.getOpcode() == Opcodes.NEW && type.desc.equals("java/util/HashSet")) {
                        type.desc = "java/util/concurrent/CopyOnWriteArraySet";
                        sites++;
                    } else if (insn instanceof MethodInsnNode init && init.owner.equals("java/util/HashSet") && init.name.equals("<init>")) {
                        init.owner = "java/util/concurrent/CopyOnWriteArraySet";
                        sites++;
                    } else if (insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.PUTSTATIC
                            && field.name.equals("lastOpenedMenus")) {
                        // The plugin stores null if a menu was removed.
                        method.instructions.insertBefore(field, new MethodInsnNode(Opcodes.INVOKESTATIC, "java/util/Collections",
                            "synchronizedMap", "(Ljava/util/Map;)Ljava/util/Map;", false));
                        sites++;
                    }
                }
                if (!(insn instanceof MethodInsnNode call)) continue;
                if ((open || refresh) && call.owner.equals("org/bukkit/scheduler/BukkitScheduler")
                        && call.name.equals("runTaskAsynchronously")
                        && call.desc.equals("(Lorg/bukkit/plugin/Plugin;Ljava/lang/Runnable;)Lorg/bukkit/scheduler/BukkitTask;")) {
                    method.instructions.insertBefore(call, new VarInsnNode(Opcodes.ALOAD, open ? 1 : 0));
                    if (refresh) method.instructions.insertBefore(call, new FieldInsnNode(Opcodes.GETFIELD, HOLDER, "viewer", PLAYER));
                    method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "render",
                        "(Lorg/bukkit/scheduler/BukkitScheduler;Lorg/bukkit/plugin/Plugin;Ljava/lang/Runnable;" + PLAYER
                        + ")Lorg/bukkit/scheduler/BukkitTask;", false));
                    sites++;
                } else if (node.name.equals(HOLDER) && method.name.equals("lambda$refreshMenu$0")
                        && call.owner.equals(MENU + "Item") && call.name.equals("getItemStack")
                        && call.desc.equals("(L" + HOLDER + ";)" + STACK)) {
                    // An explicit refresh rebuilds stacks without the marker applied
                    // on initial open. Use the plugin's own configured marker again.
                    var tag = new InsnList();
                    tag.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    tag.add(new FieldInsnNode(Opcodes.GETFIELD, HOLDER, "plugin", "L" + BASE + "DeluxeMenus;"));
                    tag.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, BASE + "DeluxeMenus", "getMenuItemMarker", "()L" + MARKER + ";", false));
                    tag.add(new LdcInsnNode(new Handle(Opcodes.H_INVOKEVIRTUAL, MARKER, "mark", "(" + STACK + ")" + STACK, false)));
                    tag.add(new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, "markRefresh",
                        "(" + STACK + "Ljava/lang/Object;Ljava/lang/invoke/MethodHandle;)" + STACK, false));
                    method.instructions.insert(call, tag);
                    sites++;
                } else if (node.name.equals(HOLDER) && method.name.equals("startUpdatePlaceholdersTask")
                        && call.owner.equals(HOLDER + "$1") && call.name.equals("runTaskTimerAsynchronously")) {
                    // Keep BukkitRunnable's cancellation handle. The render frame owns the viewer.
                    call.name = "runTaskTimer";
                    sites++;
                }
            }
        }
        int expected = switch (node.name) {
            case MENU -> 5;
            case HOLDER -> 3;
            case NBT -> 13;
            default -> throw new IllegalStateException(node.name);
        };
        if (sites != expected) throw new IllegalStateException("Unexpected DeluxeMenus call sites in " + node.name);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }
}
