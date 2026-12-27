package io.papermc.paper.sugarcane;

import com.mojang.authlib.GameProfile;
import io.papermc.paper.util.KeepAlive;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** Answers to keep-alives that arrive after the connection moved on between configuration and play. */
@Normal
public class KeepAliveHandoffTest {
    private static final long SECOND = 1_000_000_000L;

    /** Real packet handling. Only notes a kick and gives access to what the next listener gets. */
    private static final class Listener extends ServerConfigurationPacketListenerImpl {
        private final KeepAlive state;
        private final List<DisconnectionDetails> kicks = new ArrayList<>();

        private Listener(final KeepAlive state) {
            final CommonListenerCookie first = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "RidgeTest"), false);
            super(Mockito.mock(MinecraftServer.class), Mockito.mock(Connection.class), new CommonListenerCookie(first.gameProfile(), 0,
                first.clientInformation(), false, first.debugInfo(), first.channels(), state));
            this.state = state;
        }

        private void sent(final long id, final long secondsAgo) {
            this.state.pendingKeepAlives.add(new KeepAlive.PendingKeepAlive(System.nanoTime() - secondsAgo * SECOND, id));
        }

        private boolean accepts(final long id) {
            final int before = this.kicks.size();
            this.handleKeepAlive(new ServerboundKeepAlivePacket(id));
            return this.kicks.size() == before;
        }

        private Listener next() {
            return new Listener(this.createCookie(ClientInformation.createDefault()).keepAlive());
        }

        @Override
        public void disconnectAsync(final DisconnectionDetails details) {
            this.kicks.add(details);
        }
    }

    @Test
    public void acceptsAnAnswerThatCrossedTheHandoffOnce() {
        final Listener before = new Listener(new KeepAlive());
        before.sent(1, 0);
        final Listener after = before.next();
        after.sent(2, 0);

        Assertions.assertTrue(after.accepts(1));
        Assertions.assertTrue(after.accepts(2));
        Assertions.assertFalse(after.accepts(1), "the same answer twice");
    }

    @Test
    public void doesNotWaitForAnswersThatNeverArrive() {
        // Velocity drops an answer that belongs to the phase before
        final Listener before = new Listener(new KeepAlive());
        before.sent(1, 0);
        final Listener after = before.next();
        Assertions.assertNull(after.state.pendingKeepAlives.peek());
        after.sent(2, 0);

        Assertions.assertTrue(after.accepts(2));
    }

    @Test
    public void acceptsAnAnswerThatCrossedSeveralHandoffs() {
        final Listener before = new Listener(new KeepAlive());
        before.sent(1, 0);
        final Listener between = before.next();
        between.sent(2, 0);
        final Listener after = between.next();

        Assertions.assertTrue(after.accepts(1));
        Assertions.assertTrue(after.accepts(2));
    }

    @Test
    public void forgetsWhatIsTooOld() {
        final Listener before = new Listener(new KeepAlive());
        before.sent(1, 60);
        before.sent(2, 5);
        final Listener after = before.next();

        Assertions.assertTrue(after.accepts(2));
        Assertions.assertFalse(after.accepts(1));
    }

    @Test
    public void stillRefusesUnknownAndRepeatedAnswers() {
        final Listener before = new Listener(new KeepAlive());
        before.sent(1, 0);
        Assertions.assertTrue(before.accepts(1));
        final Listener after = before.next();
        after.sent(2, 0);
        after.sent(3, 0);

        Assertions.assertFalse(after.accepts(1), "answered before the handoff");
        Assertions.assertFalse(after.accepts(4), "never sent");
        // Paper takes these in any order since PaperMC/Paper#14602, but also only once
        Assertions.assertTrue(after.accepts(3));
        Assertions.assertFalse(after.accepts(3), "the same answer twice");
        Assertions.assertTrue(after.accepts(2));
    }
}
