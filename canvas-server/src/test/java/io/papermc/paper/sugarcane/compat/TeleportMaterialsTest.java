package io.papermc.paper.sugarcane.compat;

import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.minecraft.world.level.ChunkPos;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
public class TeleportMaterialsTest {
    private final ChunkHolderManager manager = mock(ChunkHolderManager.class);
    private final ChunkPos chunk = new ChunkPos(512, -1);
    private final CompletableFuture<Void> copy = new CompletableFuture<>();

    private void retain() {
        when(manager.removeTicketAtLevel(ChunkTaskScheduler.CHUNK_LOAD, chunk, 33, 17L)).thenReturn(true);
        TeleportMaterials.retainUntilCaptured(copy, manager, chunk, 33, 17L);
        verify(manager).addTicketAtLevel(ChunkTaskScheduler.CHUNK_LOAD, chunk, 33, 17L);
    }

    private void released() {
        verify(manager).removeTicketAtLevel(ChunkTaskScheduler.CHUNK_LOAD, chunk, 33, 17L);
        verifyNoMoreInteractions(manager);
    }

    @Test
    void successfulCopyReleasesOnce() {
        retain();
        verify(manager, never()).removeTicketAtLevel(ChunkTaskScheduler.CHUNK_LOAD, chunk, 33, 17L);
        assertTrue(copy.complete(null));
        assertFalse(copy.cancel(false));
        released();
    }

    @Test
    void failedCopyReleasesOnce() {
        retain();
        assertTrue(copy.completeExceptionally(new IllegalStateException("capture failed")));
        released();
    }

    @Test
    void timeoutReleasesAndLateCompletionCannotRepeat() {
        retain();
        copy.orTimeout(1, TimeUnit.MILLISECONDS);
        verify(manager, timeout(5000)).removeTicketAtLevel(ChunkTaskScheduler.CHUNK_LOAD, chunk, 33, 17L);
        assertInstanceOf(TimeoutException.class, copy.exceptionNow());
        assertFalse(copy.complete(null));
        released();
    }

    @Test
    void alreadyTimedOutWhenTicketWasAdded() {
        assertTrue(copy.completeExceptionally(new TimeoutException()));
        retain();
        released();
    }
}
