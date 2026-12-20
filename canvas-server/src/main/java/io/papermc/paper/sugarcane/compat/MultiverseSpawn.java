package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandle;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Multiverse-Core 5.8.1 and 5.9.0 check first-import terrain before Folia can run a region task. */
public final class MultiverseSpawn {
    private static final String TYPE = "org/mvplugins/multiverse/core/world/LoadedMultiverseWorld";
    private static final String READ = "(Lorg/bukkit/World;)Lorg/bukkit/Location;";
    private static final Map<PluginMeta, Boolean> ENABLED = Collections.synchronizedMap(new WeakHashMap<>());
    private static final ScopedValue<Boolean> CHECKING = ScopedValue.newInstance();

    private MultiverseSpawn() {}

    static void review(PluginMeta plugin, String fingerprint) {
        if ("07a092b12b3ddf77e34324604105692e9dfecbe878676b9860636562b044afdd".equals(fingerprint)
                || "3f99a60ce67885a2f8ff79887c3b48d5adc5599ce8fb3f984144e43738e199aa".equals(fingerprint)) {
            ENABLED.put(plugin, true);
        }
    }

    static boolean enabled(PluginMeta plugin) { return ENABLED.containsKey(plugin); }

    static boolean checking() {
        return CHECKING.isBound();
    }

    // Redirect the single initial read, retaining MV's own spawn search and existing configured spawns.
    public static byte[] adapt(PluginMeta plugin, String path, byte[] bytes) {
        if (!(TYPE + ".class").equals(path) || !ENABLED.containsKey(plugin)) return bytes;
        var reader = new ClassReader(bytes);
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                var next = super.visitMethod(access, name, desc, signature, exceptions);
                if (!name.equals("setupSpawnLocation") || !desc.equals("(Lorg/bukkit/World;)V")) return next;
                return new MethodVisitor(Opcodes.ASM9, next) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                        if (opcode == Opcodes.INVOKEVIRTUAL && TYPE.equals(owner)
                                && method.equals("readSpawnFromWorld") && READ.equals(descriptor)) {
                            super.visitLdcInsn(new Handle(Opcodes.H_INVOKEVIRTUAL, owner, method, descriptor, false));
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "io/papermc/paper/sugarcane/compat/MultiverseSpawn",
                                "schedule", "(Ljava/lang/Object;Lorg/bukkit/World;Ljava/lang/invoke/MethodHandle;)Lorg/bukkit/Location;", false);
                        } else {
                            super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                        }
                    }
                };
            }
        }, 0);
        return writer.toByteArray();
    }

    public static Location schedule(Object loaded, World world, MethodHandle read) {
        JavaPlugin plugin = JavaPlugin.getProvidingPlugin(loaded.getClass());
        Location initial = world.getSpawnLocation();
        Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
            if (!stillCurrent(loaded, world, initial, plugin)) return;
            Bukkit.getRegionScheduler().execute(plugin, initial, () -> ScopedValue.where(CHECKING, true).run(() -> {
                if (!plugin.isEnabled()) return;
                final Location checked;
                try {
                    checked = (Location) read.invoke(loaded, world);
                } catch (Throwable failure) {
                    if (failure instanceof Error error) throw error;
                    plugin.getLogger().log(Level.WARNING, "Could not check saved spawn for " + world.getName(), failure);
                    return;
                }
                if (initial.equals(checked)) return;
                Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
                    if (!stillCurrent(loaded, world, initial, plugin)) return;
                    try {
                        Object manager = worldManager(plugin);
                        Object result = loaded.getClass().getMethod("setSpawnLocation", Location.class).invoke(loaded, checked);
                        // Multiverse's initial import save already ran before the first region tick.
                        if (!succeeded(result)) {
                            plugin.getLogger().warning("Multiverse rejected adjusted spawn for " + world.getName());
                        } else if (!succeeded(manager.getClass().getMethod("saveWorldsConfig").invoke(manager))) {
                            plugin.getLogger().warning("Could not save adjusted spawn for " + world.getName());
                        } else {
                            plugin.getLogger().info("Saved region-checked spawn for " + world.getName());
                        }
                    } catch (ReflectiveOperationException failure) {
                        plugin.getLogger().log(Level.WARNING, "Could not update spawn for " + world.getName(), failure);
                    }
                });
            }));
        });
        return initial.clone();
    }

    private static boolean succeeded(Object result) throws ReflectiveOperationException {
        return Boolean.TRUE.equals(result.getClass().getMethod("isSuccess").invoke(result));
    }

    private static Object worldManager(JavaPlugin plugin) throws ReflectiveOperationException {
        Object api = plugin.getClass().getMethod("getApi").invoke(plugin);
        return api.getClass().getMethod("getWorldManager").invoke(api);
    }

    private static boolean stillCurrent(Object loaded, World world, Location initial, JavaPlugin plugin) {
        if (!plugin.isEnabled() || Bukkit.getWorld(world.getUID()) != world || !initial.equals(world.getSpawnLocation())) return false;
        try {
            Object manager = worldManager(plugin);
            Object current = manager.getClass().getMethod("getLoadedWorld", World.class).invoke(manager, world);
            if (current.getClass().getMethod("getOrNull").invoke(current) != loaded) return false;
            return initial.equals(loaded.getClass().getMethod("getSpawnLocation").invoke(loaded));
        } catch (ReflectiveOperationException failure) {
            plugin.getLogger().log(Level.WARNING, "Could not verify spawn for " + world.getName(), failure);
            return false;
        }
    }
}
