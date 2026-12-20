package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.plugin.Plugin;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class HmcAdapterTest {
    @Test
    void onlyTheExactBuildGetsAContinuation() {
        var meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("HMCCosmetics");
        when(meta.getVersion()).thenReturn("2.9.3");
        HmcAdapter.review(meta, "f".repeat(64));
        assertFalse(HmcAdapter.reviewed(meta));
        when(meta.isFoliaSupported()).thenReturn(true);
        HmcAdapter.review(meta, HmcAdapter.PIN);
        assertFalse(HmcAdapter.reviewed(meta));
        when(meta.isFoliaSupported()).thenReturn(false);
        HmcAdapter.review(meta, HmcAdapter.PIN);
        assertTrue(HmcAdapter.reviewed(meta));
        byte[] untouched = {1};
        assertSame(untouched, HmcAdapter.adapt(meta, HmcClasses.ROOT + "other.class", untouched));
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, HmcClasses.LISTENER, null, "java/lang/Object", null);
        writer.visitEnd();
        assertThrows(IllegalStateException.class,
            () -> HmcAdapter.adapt(meta, HmcClasses.LISTENER + ".class", writer.toByteArray()));
    }

    @Test
    void aDetachedWorkerCannotBorrowAPlayerContext() {
        var plugin = mock(Plugin.class);
        when(plugin.getName()).thenReturn("Detached");
        assertThrows(UnsupportedOperationException.class, () -> LegacyCompat.playerSession(plugin, UUID.randomUUID()));
    }

    @Test
    void sqlExceptionFramesUseTheImmutableRow() {
        String sql = HmcClasses.ROOT + "database/types/SQLData";
        String user = HmcClasses.ROOT + "user/CosmeticUser";
        String row = Type.getInternalName(HmcAdapter.Snapshot.class);
        var save = new MethodNode(Opcodes.ACC_PRIVATE, "lambda$save$1", "(L" + user + ";)V", null, null);
        var id = new MethodInsnNode(Opcodes.INVOKEVIRTUAL, user, "getUniqueId", "()Ljava/util/UUID;", false);
        var value = new MethodInsnNode(Opcodes.INVOKEVIRTUAL, sql, "serializeData", "(L" + user + ";)Ljava/lang/String;", false);
        var handler = new FrameNode(Opcodes.F_FULL, 2, new Object[]{sql, user}, 1, new Object[]{"java/sql/SQLException"});
        save.instructions.add(new VarInsnNode(Opcodes.ALOAD, 1));
        save.instructions.add(id);
        save.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        save.instructions.add(new VarInsnNode(Opcodes.ALOAD, 1));
        save.instructions.add(value);
        save.instructions.add(handler);

        HmcClasses.changeWriter(save);
        assertEquals("(L" + row + ";)V", save.desc);
        assertEquals(row, handler.local.get(1));
        assertEquals(row, id.owner);
        assertEquals(row, value.owner);
        assertEquals("()Ljava/lang/String;", value.desc);
        assertSame(id, value.getPrevious().getPrevious());
    }

    @Test
    void rejoinReadsAfterThePendingSaveOnTheSameWorker() throws Exception {
        HmcStorage db = new HmcStorage(Logger.getAnonymousLogger());
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var saved = new AtomicReference<Thread>();
        UUID id = UUID.randomUUID();
        try {
            db.write(id, () -> {
                started.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test timed out");
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                saved.set(Thread.currentThread());
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var rejoin = db.read(id, Thread::currentThread);
            assertFalse(rejoin.isDone());
            release.countDown();
            assertSame(rejoin.get(5, TimeUnit.SECONDS), saved.get());
            assertNotSame(Thread.currentThread(), saved.get());
        } finally {
            release.countDown();
            db.shutdown(true);
        }
        assertThrows(RejectedExecutionException.class, () -> db.read(id, () -> "late"));
    }

    @Test
    void crossPlayerAndSharedStateCommandsCannotRunOnOneRegion() {
        assertTrue(HmcAdapter.selfService(new String[]{}));
        assertTrue(HmcAdapter.selfService(new String[]{"menu", "hats"}));
        assertTrue(HmcAdapter.selfService(new String[]{"apply", "frog_hat"}));
        for (String args : new String[]{"menu hats Other", "apply frog_hat Other", "reload", "dataclear Other",
                "disableall true", "-s reload", "hide Other", "wardrobes spawn"}) {
            assertFalse(HmcAdapter.selfService(args.split(" ")), args);
        }
    }

    @Test
    void sqlFailuresDoNotLoadAnEmptyPlayer() throws Exception {
        SQLException error = new SQLException("read");
        assertSame(error, assertThrows(CompletionException.class, () -> HmcAdapter.failedRead(error)).getCause());
        var logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        HmcStorage db = new HmcStorage(logger);
        UUID id = UUID.randomUUID();
        try {
            db.write(id, () -> { throw new IllegalStateException("failed commit"); });
            var next = db.read(id, () -> "stale");
            assertInstanceOf(IllegalStateException.class,
                assertThrows(ExecutionException.class, () -> next.get(5, TimeUnit.SECONDS)).getCause());
            assertEquals("other", db.read(UUID.randomUUID(), () -> "other").get(5, TimeUnit.SECONDS));
        } finally {
            db.shutdown(true);
        }
    }
}
