package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Mob;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

@Normal
public class CosmeticPetsTest {
    private static final String SELF = "io/papermc/paper/sugarcane/compat/CosmeticPetsTest", MOB = "org/bukkit/entity/Mob";
    private static final String PET = CosmeticPets.PET + ".class", GOAL = CosmeticPets.GOAL + ".class";
    private static final String DATA = "be/isach/ultracosmetics/UltraCosmeticsData", EVENT = "org/bukkit/event/player/PlayerTeleportEvent";
    private static final List<String> CALLS = new ArrayList<>();
    private static World home;

    @Test
    void onlyTheReviewedBuildChanges() {
        PluginMeta meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("UltraCosmetics");
        byte[] pet = pet(CosmeticPets.PET, true), goal = goal(true);
        CosmeticPets.review(meta, CosmeticPets.PIN);
        assertSame(pet, CosmeticPets.adapt(meta, PET, pet));
        when(meta.isFoliaSupported()).thenReturn(true);
        CosmeticPets.review(meta, "0".repeat(64));
        assertSame(pet, CosmeticPets.adapt(meta, PET, pet));
        CosmeticPets.review(meta, CosmeticPets.PIN);
        assertSame(pet, CosmeticPets.adapt(meta, "other/" + PET, pet));
        assertNotSame(pet, CosmeticPets.adapt(meta, PET, pet));
        assertNotSame(goal, CosmeticPets.adapt(meta, GOAL, goal));
        assertThrows(IllegalStateException.class, () -> CosmeticPets.adapt(meta, PET, pet(CosmeticPets.PET, false)));
        assertThrows(IllegalStateException.class, () -> CosmeticPets.adapt(meta, PET, pet("Other", true)));
        assertThrows(IllegalStateException.class, () -> CosmeticPets.adapt(meta, GOAL, goal(false)));
    }

    @Test
    void aPetInAnotherRegionIsReplacedWithItsLift() throws Exception {
        Class<?> type = load(CosmeticPets.adapt(reviewed(), PET, pet(CosmeticPets.PET, true)));
        Object pet = type.getConstructor().newInstance();
        Mob mob = mock(Mob.class), lift = mock(Mob.class);
        EntityScheduler scheduler = mock(EntityScheduler.class);
        when(lift.getScheduler()).thenReturn(scheduler);
        home = mock(World.class);
        when(mob.getWorld()).thenReturn(home);
        type.getField("entity").set(pet, mob);
        type.getField("airlift").set(pet, lift);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class); MockedStatic<JavaPlugin> plugins = mockStatic(JavaPlugin.class)) {
            bukkit.when(() -> Bukkit.isOwnedByCurrentRegion(mob)).thenReturn(true);
            assertEquals(List.of("updated"), run(type, pet, "run"));
            assertSame(lift, type.getField("airlift").get(pet));
            verifyNoInteractions(scheduler);
            bukkit.when(() -> Bukkit.isOwnedByCurrentRegion(mob)).thenReturn(false);
            assertEquals(List.of("removed", "updated"), run(type, pet, "run"));
            assertNull(type.getField("airlift").get(pet));
            verify(scheduler).run(any(), any(), isNull());
            verify(lift, never()).remove();
            assertEquals(List.of("removed", "updated"), run(type, pet, "run"));
            verifyNoMoreInteractions(scheduler);
        }
    }

    @Test
    void aPetIsOnlyTeleportedWhenItStaysTheSameMob() throws Exception {
        Class<?> goal = load(CosmeticPets.adapt(reviewed(), GOAL, goal(true)));
        Class<?> type = load(CosmeticPets.adapt(reviewed(), PET, pet(CosmeticPets.PET, true)));
        Location to = new Location(null, 0, 0, 0);
        PlayerTeleportEvent event = mock(PlayerTeleportEvent.class);
        when(event.getTo()).thenReturn(to);
        for (boolean near : new boolean[] {true, false}) {
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(() -> Bukkit.isOwnedByCurrentRegion(any(Location.class), anyInt())).thenReturn(near);
                assertEquals(near ? List.of("teleported", "steered") : List.of(), run(goal, goal.getConstructor().newInstance(), "tick"));
                CALLS.clear();
                type.getMethod("onPlayerTeleport", PlayerTeleportEvent.class).invoke(type.getConstructor().newInstance(), event);
                assertEquals(near ? List.of("heard") : List.of(), CALLS);
            }
        }
    }

    public static void call(String name) {
        CALLS.add(name);
    }

    public static World home() {
        return home;
    }

    public static Location target() {
        return new Location(null, 0, 0, 0);
    }

    public static void teleportAsync(Location target) {
        CALLS.add("teleported");
    }

    private static PluginMeta reviewed() {
        PluginMeta meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("UltraCosmetics");
        when(meta.isFoliaSupported()).thenReturn(true);
        CosmeticPets.review(meta, CosmeticPets.PIN);
        return meta;
    }

    private static List<String> run(Class<?> type, Object target, String method) throws Exception {
        CALLS.clear();
        type.getMethod(method).invoke(target);
        return List.copyOf(CALLS);
    }

    private static Class<?> load(byte[] bytes) {
        return new ClassLoader(CosmeticPetsTest.class.getClassLoader()) {
            Class<?> load() {
                return defineClass(null, bytes, 0, bytes.length);
            }

            /** The goal only touches this class to reach the scheduler. */
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (!name.equals(DATA.replace('/', '.'))) throw new ClassNotFoundException(name);
                var writer = start(DATA);
                var code = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "get", "()V", null, null);
                code.visitInsn(Opcodes.RETURN);
                code.visitMaxs(0, 0);
                writer.visitEnd();
                byte[] data = writer.toByteArray();
                return defineClass(name, data, 0, data.length);
            }
        }.load();
    }

    /** Like the real class, it replaces the pet when its world differs from the owner's. */
    private static byte[] pet(String name, boolean known) {
        var writer = start(name);
        writer.visitField(Opcodes.ACC_PUBLIC, "entity", "Lorg/bukkit/entity/Entity;", null, null).visitEnd();
        writer.visitField(Opcodes.ACC_PUBLIC, "airlift", "L" + MOB + ";", null, null).visitEnd();
        var remove = writer.visitMethod(Opcodes.ACC_PUBLIC, "removeEntity", "()V", null, null);
        say(remove, "removed");
        end(remove);
        var event = writer.visitMethod(Opcodes.ACC_PUBLIC, "onPlayerTeleport", "(L" + EVENT + ";)V", null, null);
        say(event, "heard");
        end(event);
        var code = writer.visitMethod(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
        Label same = new Label();
        code.visitVarInsn(Opcodes.ALOAD, 0);
        code.visitFieldInsn(Opcodes.GETFIELD, name, "entity", "Lorg/bukkit/entity/Entity;");
        code.visitTypeInsn(Opcodes.CHECKCAST, MOB);
        code.visitMethodInsn(Opcodes.INVOKEINTERFACE, known ? MOB : "org/bukkit/entity/Entity", "getWorld", "()Lorg/bukkit/World;", true);
        code.visitMethodInsn(Opcodes.INVOKESTATIC, SELF, "home", "()Lorg/bukkit/World;", false);
        code.visitJumpInsn(Opcodes.IF_ACMPEQ, same);
        code.visitVarInsn(Opcodes.ALOAD, 0);
        code.visitMethodInsn(Opcodes.INVOKEVIRTUAL, name, "removeEntity", "()V", false);
        code.visitLabel(same);
        say(code, "updated");
        end(code);
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] goal(boolean known) {
        var writer = start(CosmeticPets.GOAL);
        var code = writer.visitMethod(Opcodes.ACC_PUBLIC, "tick", "()V", null, null);
        code.visitMethodInsn(Opcodes.INVOKESTATIC, SELF, "target", "()Lorg/bukkit/Location;", false);
        code.visitVarInsn(Opcodes.ASTORE, 1);
        Label free = new Label(), near = new Label();
        code.visitVarInsn(Opcodes.ALOAD, 1);
        code.visitJumpInsn(Opcodes.IFNONNULL, free);
        code.visitInsn(Opcodes.RETURN);
        code.visitLabel(free);
        code.visitLdcInsn(400D);
        code.visitVarInsn(Opcodes.DSTORE, 2);
        code.visitVarInsn(Opcodes.DLOAD, 2);
        code.visitLdcInsn(100D);
        code.visitInsn(Opcodes.DCMPL);
        code.visitJumpInsn(Opcodes.IFLE, near);
        code.visitMethodInsn(Opcodes.INVOKESTATIC, DATA, "get", "()V", false);
        code.visitVarInsn(Opcodes.ALOAD, 1);
        if (!known) code.visitInsn(Opcodes.NOP);
        code.visitMethodInsn(Opcodes.INVOKESTATIC, SELF, "teleportAsync", "(Lorg/bukkit/Location;)V", false);
        say(code, "steered");
        code.visitInsn(Opcodes.RETURN);
        code.visitLabel(near);
        end(code);
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void say(MethodVisitor code, String word) {
        code.visitLdcInsn(word);
        code.visitMethodInsn(Opcodes.INVOKESTATIC, SELF, "call", "(Ljava/lang/String;)V", false);
    }

    private static void end(MethodVisitor code) {
        code.visitInsn(Opcodes.RETURN);
        code.visitMaxs(0, 0);
    }

    private static ClassWriter start(String name) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        var code = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        code.visitVarInsn(Opcodes.ALOAD, 0);
        code.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        end(code);
        return writer;
    }
}
