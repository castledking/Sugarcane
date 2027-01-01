package io.papermc.paper.sugarcane;

import com.mojang.datafixers.util.Pair;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityEvent;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.phys.Vec3;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/** Lets the shield control a pretended connection of a known speed. */
@Normal
public class LagShieldTest {
    private static final long TICK = 50_000_000L;

    /** A player who loads chunks and sees other players move. Data leaves in order at the speed of the connection. */
    private static final class Player {
        private final LagShield shield = new LagShield(null, false);
        /** Sizes of what waits. -1 is a probe, and anything else below zero tells that chunks up to this one have left. */
        private final ArrayDeque<Double> queue = new ArrayDeque<>();
        private double speed, unsent, probeAhead, chunksToSend;
        private long now = 1_000 * TICK, probeSent = -1;
        private int ticks, chunksSent, movers;
        private long longestWait;
        private boolean roomUsed, roomWasUsed;
        private int chunkBytes = 20_000;

        private Player(final double megabit, final int chunks, final int movers) {
            this.speed = megabit * 125_000;
            this.chunksToSend = chunks;
            this.movers = movers;
        }

        private void send(final double bytes) {
            this.queue.add(bytes);
            this.unsent += bytes;
        }

        private void run(final double seconds) {
            this.longestWait = 0;
            for (int i = 0; i < seconds * 20; i++) this.tick();
        }

        private void tick() {
            double room = this.speed * TICK / 1e9;
            while (!this.queue.isEmpty()) {
                final double first = this.queue.poll();
                if (first < -1) {
                    this.shield.left((long) -first);
                } else if (first < 0) {
                    this.shield.arrived((long) (this.now + (1 - room / (this.speed * TICK / 1e9)) * TICK) - this.probeSent, (long) this.probeAhead, this.roomWasUsed);
                    this.probeSent = -1;
                } else if (first <= room) {
                    room -= first;
                    this.unsent -= first;
                } else {
                    this.queue.addFirst(first - room);
                    this.unsent -= room;
                    break;
                }
            }

            this.now += TICK;
            this.ticks++;
            this.shield.tick(this.now, (long) this.unsent, this.probeSent < 0 ? 0 : this.now - this.probeSent, (long) this.probeAhead, 0);
            this.roomUsed |= this.shield.takeRoomUsed();
            if (this.probeSent < 0 && (this.unsent > 0 || this.roomUsed || this.ticks % 5 == 0)) {
                this.roomWasUsed = this.roomUsed;
                this.roomUsed = false;
                this.probeSent = this.now;
                this.probeAhead = this.unsent;
                this.queue.add(-1.0);
            }
            this.longestWait = Math.max(this.longestWait, (long) (this.unsent / this.speed * 1e9));

            // 75 chunks per second is the server's default limit
            for (int i = 0; i < (this.ticks % 4 == 0 ? 3 : 4) && this.chunksToSend > 0 && this.shield.chunkRoom() > 0; i++) {
                this.shield.chunkSent(this.chunkBytes);
                this.chunksToSend--;
                this.chunksSent++;
                this.send(this.chunkBytes);
                this.queue.add((double) -this.shield.allChunks());
            }
            if (this.movers > 0) {
                this.send(this.shield.pace() == 1 ? 30 * this.movers : 66.0 * this.movers / this.shield.pace());
            }
        }
    }

    @Test
    public void goodConnectionsAreLeftAlone() {
        for (final double megabit : new double[] {30, 100, 1_000}) {
            final Player player = new Player(megabit, 441, 100);
            for (int i = 0; i < 20 * 30; i++) {
                player.tick();
                Assertions.assertEquals(1, player.shield.pace(), megabit + " Mbit/s, tick " + i);
                if (i == 20 * 441 / 75 + 1) Assertions.assertEquals(441, player.chunksSent, megabit + " Mbit/s");
            }
        }
    }

    @Test
    public void chunksWaitForSlowConnections() {
        for (final double megabit : new double[] {0.5, 1, 2, 5, 10}) {
            final Player player = new Player(megabit, 441, 0);
            player.run(5);
            player.run(441 * 20_000 / player.speed * 1.4);
            Assertions.assertEquals(441, player.chunksSent, megabit + " Mbit/s");
            // One chunk alone takes a third of a second at half a megabit
            Assertions.assertTrue(player.longestWait < (megabit < 1 ? 700_000_000L : 450_000_000L), megabit + " Mbit/s waited " + player.longestWait);
        }
    }

    @Test
    public void largeChunksDoNotPileUp() {
        final Player player = new Player(10, 100, 0);
        player.chunkBytes = 150_000; // without compression
        player.run(2);
        player.run(100 * 150_000 / player.speed * 1.2);
        Assertions.assertEquals(100, player.chunksSent);
        Assertions.assertTrue(player.longestWait < 400_000_000L, "waited " + player.longestWait);
    }

    @Test
    public void movesGetFewerAndComeBack() {
        final Player player = new Player(0.4, 0, 250); // needs 1.2 Mbit/s
        player.run(20);
        Assertions.assertTrue(player.shield.pace() > 1);
        player.run(60);
        Assertions.assertTrue(player.longestWait < 1_500_000_000L, "waited " + player.longestWait);
        player.speed = 10 * 125_000;
        player.run(45);
        Assertions.assertEquals(1, player.shield.pace());
        player.run(20);
        Assertions.assertEquals(1, player.shield.pace());
    }

    @Test
    public void noticesWhenAGoodConnectionBreaksDown() {
        final Player player = new Player(100, 2_000, 100);
        player.run(2);
        Assertions.assertTrue(player.chunksSent > 100);
        player.speed = 0.5 * 125_000;
        player.run(30);
        Assertions.assertTrue(player.longestWait < 2_500_000_000L, "waited " + player.longestWait); // 1.3 s of it are the first four chunks
    }

    @Test
    public void chunksAreFastAgainWhenTheConnectionRecovers() {
        for (final int bytes : new int[] {500, 5_000, 20_000}) {
            final Player player = new Player(0.2, 20_000 / bytes, 100);
            player.chunkBytes = bytes;
            player.run(20);
            player.speed = 50 * 125_000;
            player.run(5);
            player.chunksToSend = 441;
            player.chunksSent = 0;
            player.run(9);
            Assertions.assertEquals(441, player.chunksSent, bytes + " bytes per chunk");
        }
    }

    @Test
    public void busyNetworkThreadsCount() {
        final LagShield shield = new LagShield(null, false);
        long now = 1_000 * TICK;
        for (int i = 0; i < 60; i++) {
            shield.tick(now += TICK, 0, 0, 0, 0); // nothing waits behind the connection
            shield.arrived(400_000_000L, 0, false);
        }
        Assertions.assertTrue(shield.pace() > 1);
    }

    /** Chunks may wait for a worker or for a busy network thread, where the connection does not show them. */
    @Test
    public void chunksThatHaveNotLeftCount() {
        final LagShield shield = new LagShield(null, false);
        long now = 1_000 * TICK;
        int sent = 0;
        for (int i = 0; i < 100; i++) {
            shield.tick(now += TICK, 0, 0, 0, 0);
            for (; shield.chunkRoom() > 0; sent++) shield.chunkSent(20_000);
        }
        Assertions.assertTrue(sent * 20_000 >= LagShield.FIRST_ROOM && sent * 20_000 < LagShield.FIRST_ROOM + 20_000, sent + " chunks");
        shield.left(shield.allChunks() - 40_000);
        for (sent = 0; shield.chunkRoom() > 0; sent++) shield.chunkSent(20_000);
        Assertions.assertTrue(sent > 3, sent + " chunks");
        shield.left(1); // an old message changes nothing
        Assertions.assertEquals(0, shield.chunkRoom());
        shield.left(shield.allChunks());
        shield.tick(now + TICK, 0, 0, 0, 0);
        Assertions.assertTrue(shield.chunkRoom() > 3);
    }

    @Test
    public void lateAnswersCountBehindAProxy() {
        final LagShield shield = new LagShield(null, false);
        long now = 1_000 * TICK;
        shield.tick(now += TICK, 0, 0, 0, 1_000_000_000L);
        Assertions.assertEquals(1, shield.pace());
        Assertions.assertTrue(shield.chunkRoom() > 1);
        for (int i = 32; i < 100; i++) shield.tick(now += TICK, 0, 0, 0, i * TICK);
        Assertions.assertTrue(shield.pace() > LagShield.SLOWEST_PACE); // no moves at all until there is an answer
        Assertions.assertEquals(1, shield.chunkRoom());
        shield.tick(now += TICK, 0, 0, 0, 6_000_000_000L);
        Assertions.assertEquals(0, shield.chunkRoom());
        for (int i = 0; i < 20 * 12; i++) {
            shield.tick(now += TICK, 0, 0, 0, 0);
            shield.arrived(1_000_000L, 0, false);
        }
        Assertions.assertEquals(1, shield.pace());
        Assertions.assertTrue(shield.chunkRoom() > 1);
    }

    @Test
    public void skipsOnlyWhatCanBeMadeUpFor() {
        final Packet<?> move = new ClientboundMoveEntityPacket.Rot(1, (byte) 2, (byte) 3, true);
        final Packet<?> motion = new ClientboundSetEntityMotionPacket(1, Vec3.ZERO);
        final Packet<?> swing = new ClientboundSwingAnimationPacket(1, InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
        final Packet<?> helmet = new ClientboundSetEquipmentPacket(1, List.of(Pair.of(EquipmentSlot.HEAD, ItemStack.EMPTY)));
        final Packet<?> other = new ClientboundLevelEventPacket(1, BlockPos.ZERO, 2, false);
        final SharedPackets all = SharedPackets.of(List.of(move, other, motion, swing, helmet));
        Assertions.assertEquals(List.of(other), packets(all.unskippable()));
        Assertions.assertSame(all.unskippable(), all.unskippable());
        Assertions.assertEquals(LagShield.MISSED_MOVE | LagShield.MISSED_SWING | 1 << EquipmentSlot.HEAD.ordinal(), all.skipped());
        final SharedPackets still = SharedPackets.of(other);
        Assertions.assertSame(still, still.unskippable());
        Assertions.assertEquals(0, still.skipped());
        Assertions.assertEquals(0, SharedPackets.of(move).unskippable().size());
    }

    @Test
    public void swappingHandsCountsAsBothItems() {
        final int hands = 1 << EquipmentSlot.MAINHAND.ordinal() | 1 << EquipmentSlot.OFFHAND.ordinal();
        final Zombie zombie = Mockito.mock(Zombie.class);
        Assertions.assertEquals(hands, LagShield.skippable(new ClientboundEntityEventPacket(zombie, EntityEvent.SWAP_HANDS)));
        Assertions.assertEquals(0, LagShield.skippable(new ClientboundEntityEventPacket(zombie, EntityEvent.DEATH)));
    }

    @Test
    public void musicAndMessagesAreNeverLeftOut() {
        for (final SoundSource source : SoundSource.values()) {
            final boolean wanted = Set.of(SoundSource.MASTER, SoundSource.MUSIC, SoundSource.RECORDS, SoundSource.VOICE, SoundSource.UI).contains(source);
            Assertions.assertEquals(!wanted, LagShield.isShortSound(new ClientboundSoundPacket(SoundEvents.NOTE_BLOCK_BELL, source, 0, 0, 0, 1, 1, 0)), source.getName());
        }
        Assertions.assertFalse(LagShield.isShortSound(new ClientboundLevelEventPacket(1, BlockPos.ZERO, 2, false)));
    }

    private static List<Packet<?>> packets(final SharedPackets shared) {
        final List<Packet<?>> found = new ArrayList<>();
        shared.forEach(found::add);
        return found;
    }
}
