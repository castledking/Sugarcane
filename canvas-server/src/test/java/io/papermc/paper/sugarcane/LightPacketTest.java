package io.papermc.paper.sugarcane;

import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import ca.spottedleaf.moonrise.patches.starlight.light.StarLightInterface;
import io.netty.buffer.Unpooled;
import java.util.BitSet;
import net.minecraft.core.SectionPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

@Normal
public class LightPacketTest {

    @Test
    public void sparsePacketOwnsItsBytes() {
        final LevelLightEngine engine = Mockito.mock(LevelLightEngine.class);
        final StarLightInterface.SnapshotReader sky = Mockito.mock(StarLightInterface.SnapshotReader.class);
        final LayerLightEventListener block = Mockito.mock(LayerLightEventListener.class);
        Mockito.when(engine.getLayerListener(LightLayer.SKY)).thenReturn(sky);
        Mockito.when(engine.getLayerListener(LightLayer.BLOCK)).thenReturn(block);
        Mockito.when(engine.getMinLightSection()).thenReturn(-5);
        Mockito.when(engine.getLightSectionCount()).thenReturn(258);

        final ChunkPos chunk = new ChunkPos(3, -2);
        final SWMRNibbleArray nibbles = new SWMRNibbleArray(new byte[2048]);
        nibbles.set(0, 7);
        nibbles.updateVisible();
        final DataLayer snapshot = nibbles.toVanillaNibble();
        final DataLayer live = new DataLayer(new byte[2048]);
        live.set(0, 0, 0, 9);
        Mockito.when(sky.getDataLayerData(SectionPos.of(chunk, -5))).thenReturn(snapshot);
        Mockito.when(sky.getDataLayerData(SectionPos.of(chunk, -4))).thenReturn(new DataLayer());
        Mockito.when(block.getDataLayerData(SectionPos.of(chunk, -5))).thenReturn(live);
        Mockito.when(block.getDataLayerData(SectionPos.of(chunk, 252))).thenReturn(new DataLayer(15));
        final BitSet selected = new BitSet();
        selected.set(0);
        selected.set(1);
        selected.set(257);
        final ClientboundLightUpdatePacketData packet = new ClientboundLightUpdatePacketData(chunk, engine, null, selected);
        Mockito.verify(block, Mockito.never()).getDataLayerData(SectionPos.of(chunk, 0));
        Assertions.assertSame(snapshot.getData(), packet.skyUpdates().getFirst());

        // Change both live sources before the network thread serializes the packet.
        nibbles.set(0, 3);
        nibbles.updateVisible();
        live.set(0, 0, 0, 1);
        final FriendlyByteBuf actual = new FriendlyByteBuf(Unpooled.buffer());
        final FriendlyByteBuf expected = new FriendlyByteBuf(Unpooled.buffer());
        try {
            ClientboundLightUpdatePacketData.STREAM_CODEC.encode(actual, packet);
            final BitSet blocks = new BitSet();
            blocks.set(0);
            blocks.set(257);
            for (final BitSet mask : new BitSet[] {BitSet.valueOf(new long[] {1}), blocks, BitSet.valueOf(new long[] {2}), new BitSet()}) {
                expected.writeByteArray(mask.toByteArray());
            }
            final byte[] skyBytes = new byte[2048];
            skyBytes[0] = 7;
            final byte[] blockBytes = new byte[2048];
            blockBytes[0] = 9;
            expected.writeVarInt(1);
            expected.writeByteArray(skyBytes);
            expected.writeVarInt(2);
            expected.writeByteArray(blockBytes);
            expected.writeByteArray(new DataLayer(15).getData());
            Assertions.assertEquals(expected, actual);
        } finally {
            actual.release();
            expected.release();
        }
    }
}
