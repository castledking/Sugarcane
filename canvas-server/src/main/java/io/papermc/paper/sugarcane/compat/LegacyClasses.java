package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.craftbukkit.inventory.CraftInventory;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Transform only the reviewed class from an already admitted loader. */
public final class LegacyClasses {
    private static final String COMPLETER = "com/janboerman/invsee/paper/AsyncTabCompleter";
    private static final Set<PluginMeta> INVSEE = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private LegacyClasses() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("InvSeePlusPlus".equals(meta.getName())
                && "e4295be5fe6cc4a8b0f56507d0bc485d027b3d3fea61e27d51fdf3db114fb079".equals(fingerprint)) {
            INVSEE.add(meta);
        }
    }

    private static final String IMPL = "com/janboerman/invsee/paper/impl_26_4/InvseeImpl";
    private static final String RESPONSE = "com/janboerman/invsee/spigot/api/response/SaveResponse";
    private static final String SPECTATOR = "com/janboerman/invsee/spigot/api/SpectatorInventory";

    // Keep the plugin's cancellable save event. Its final supplier normally reloads
    // player data into an unowned fake player, even when editing a live inventory.
    private static MethodVisitor saveVisitor(MethodVisitor next) {
        return new MethodVisitor(Opcodes.ASM9, next) {
            private int sites;

            @Override
            public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                if (opcode == Opcodes.INVOKESTATIC && owner.equals("java/util/concurrent/CompletableFuture")
                        && method.equals("supplyAsync") && descriptor.equals(
                            "(Ljava/util/function/Supplier;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;")) {
                    mv.visitInsn(Opcodes.POP2); // fake-player supplier and executor
                    mv.visitVarInsn(Opcodes.ALOAD, 1); // spectator inventory
                    mv.visitVarInsn(Opcodes.ALOAD, 7); // spectated UUID
                    mv.visitLdcInsn(new Handle(Opcodes.H_INVOKESTATIC, RESPONSE, "saved", "(L" + SPECTATOR + ";)L" + RESPONSE + ";", true));
                    mv.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(LegacyClasses.class), "saveLive",
                        "(Lorg/bukkit/inventory/Inventory;Ljava/util/UUID;Ljava/lang/invoke/MethodHandle;)Ljava/util/concurrent/CompletableFuture;", false);
                    sites++;
                } else {
                    super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                }
            }

            @Override
            public void visitEnd() {
                if (sites != 1) throw new IllegalStateException("Unexpected InvSee++ save call count: " + sites);
                super.visitEnd();
            }
        };
    }

    public static CompletableFuture<Object> saveLive(Inventory view, UUID id, MethodHandle saved) {
        Player target = Bukkit.getPlayer(id);
        if (target == null) return CompletableFuture.failedFuture(unsupported(id));
        var plugin = JavaPlugin.getProvidingPlugin(view.getClass());
        var result = new CompletableFuture<Object>();
        Runnable retired = () -> result.completeExceptionally(unsupported(id));
        Runnable persist = () -> {
            try {
                if (!plugin.isEnabled() || Bukkit.getPlayer(id) != target || !Bukkit.isOwnedByCurrentRegion(target)
                        || !backsLiveInventory(view, (CraftPlayer) target)) {
                    retired.run();
                    return;
                }
                target.saveData();
                result.complete(saved.invoke(view));
            } catch (Throwable error) {
                result.completeExceptionally(error);
                if (error instanceof Error fatal) throw fatal;
            }
        };
        if (Bukkit.isOwnedByCurrentRegion(target)) persist.run();
        else if (!target.getScheduler().execute(plugin, persist, retired, 1L)) retired.run();
        return result;
    }

    private static UnsupportedOperationException unsupported(UUID id) {
        return new UnsupportedOperationException("[SugarcaneLegacy] InvSee++ cannot save an offline or detached inventory for " + id);
    }

    private static boolean backsLiveInventory(Inventory view, CraftPlayer target) throws Throwable {
        if (!(view instanceof CraftInventory inventory)) return false;
        Object mirror = inventory.getInventory();
        Class<?> type = mirror.getClass();
        var lookup = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
        return switch (type.getName()) {
            case "com.janboerman.invsee.paper.impl_26_4.MainNmsInventory" ->
                lookup.findGetter(type, "nmsPlayerInventory", net.minecraft.world.entity.player.Inventory.class).invoke(mirror)
                    == target.getHandle().getInventory();
            case "com.janboerman.invsee.paper.impl_26_4.EnderNmsInventory" ->
                lookup.findGetter(type, "storageContents", java.util.List.class).invoke(mirror)
                    == target.getHandle().getEnderChestInventory().getContents();
            default -> false;
        };
    }

    public static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        return LegacyFutures.adapt(meta, path, adaptReviewed(meta, path, bytes));
    }

    private static byte[] adaptReviewed(PluginMeta meta, String path, byte[] bytes) {
        bytes = AuraSkillsFill.adapt(meta, path, bytes);
        bytes = DisguisesAdapter.adapt(meta, path, bytes);
        bytes = PortalsHook.adapt(meta, path, bytes);
        bytes = DecentViewers.adapt(meta, path, bytes);
        bytes = SpigotProxyConfig.adapt(meta, path, bytes);
        bytes = SpigotMarker.adapt(meta, path, bytes);
        bytes = HeadMenus.adapt(meta, path, bytes);
        bytes = CosmeticPets.adapt(meta, path, bytes);
        bytes = AuthRegistration.adapt(meta, path, bytes);
        bytes = LegacyMaterials.adapt(meta, path, bytes);
        bytes = TeamsAdapter.adapt(meta, path, bytes);
        bytes = PrimeSellerAdapter.adapt(meta, path, bytes);
        bytes = LifeStealStorage.adapt(meta, path, bytes);
        bytes = PotionStackerAdapter.adapt(meta, path, bytes);
        bytes = CommandBlockerAdapter.adapt(meta, path, bytes);
        bytes = PlayTimeAdapter.adapt(meta, path, bytes);
        bytes = PetRecall.adapt(meta, path, bytes);
        bytes = ChatColorAdapter.adapt(meta, path, bytes);
        if (DeluxeAdapter.applies(meta, path)) return DeluxeAdapter.adapt(path, bytes);
        if (FaweAdapter.applies(meta, path)) return FaweAdapter.adapt(path, bytes);
        if (OrdersAdapter.applies(meta, path)) return OrdersAdapter.adapt(path, bytes);
        if (RollbackAdapter.applies(meta, path)) return RollbackAdapter.adapt(path, bytes);
        if (AjnebAdapter.applies(meta, path)) return AjnebAdapter.adapt(path, bytes);
        if (BetterRtpAdapter.applies(meta, path)) return BetterRtpAdapter.adapt(path, bytes);
        if (PartiesAdapter.applies(meta, path)) return PartiesAdapter.adapt(bytes);
        if (TradeProAdapter.applies(meta, path)) return TradeProAdapter.adapt(path, bytes);
        if (OneBlockAdapter.applies(meta, path)) return OneBlockAdapter.adapt(path, bytes);
        if (SkriptInventory.applies(meta, path)) return SkriptInventory.adapt(bytes);
        boolean impl = (IMPL + ".class").equals(path);
        if ((!impl && !(COMPLETER + ".class").equals(path)) || !INVSEE.contains(meta)) {
            return LegacyTravel.adapt(meta, path, bytes);
        }
        // InvSee++ 0.31.25 requests its initial permission-cache refresh at delay 0,
        // which its own Folia backend forwards verbatim. Folia requires at least one tick.
        ClassReader reader = new ClassReader(bytes);
        if (!(impl ? IMPL : COMPLETER).equals(reader.getClassName())) throw new IllegalStateException("Unexpected InvSee++ class");
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            private int sites;

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                MethodVisitor next = super.visitMethod(access, name, desc, signature, exceptions);
                if (impl) {
                    if (!name.equals("save") || !desc.startsWith("(L" + SPECTATOR + ";")) return next;
                    sites++;
                    return saveVisitor(next);
                }
                if (!name.equals("<init>")) return next;
                return new MethodVisitor(Opcodes.ASM9, next) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                        if (opcode == Opcodes.INVOKEINTERFACE && owner.equals("com/janboerman/invsee/spigot/api/Scheduler")
                                && method.equals("executeSyncGlobalRepeatedly") && descriptor.equals("(Ljava/lang/Runnable;JJ)V")) {
                            // Stack: scheduler, callback, delay, period. The pinned constructor
                            // supplies the constants 0L and 1200L. Keep its period and callback.
                            mv.visitInsn(Opcodes.POP2);
                            mv.visitInsn(Opcodes.POP2);
                            mv.visitInsn(Opcodes.LCONST_1);
                            mv.visitLdcInsn(1200L);
                            sites++;
                        }
                        super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                    }
                };
            }

            @Override
            public void visitEnd() {
                if (sites != 1) throw new IllegalStateException("Unexpected InvSee++ adapter site count: " + sites);
                super.visitEnd();
            }
        }, 0);
        return writer.toByteArray();
    }
}
