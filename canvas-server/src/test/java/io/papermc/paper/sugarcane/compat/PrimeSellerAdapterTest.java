package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class PrimeSellerAdapterTest {
    @Test
    void sharedStockAndChangingPriceModesFailClosed() {
        PrimeSellerAdapter.requireUnlimited(false, false, true);
        for (Object unsafe : new Object[]{true, "false", null}) {
            assertThrows(UnsupportedOperationException.class, () -> PrimeSellerAdapter.requireUnlimited(unsafe, false, true));
            assertThrows(UnsupportedOperationException.class, () -> PrimeSellerAdapter.requireUnlimited(false, unsafe, true));
        }
        assertThrows(UnsupportedOperationException.class, () -> PrimeSellerAdapter.requireUnlimited(false, false, null));
        assertThrows(UnsupportedOperationException.class, () -> PrimeSellerAdapter.requireUnlimited(false, false, false));
    }

    @Test
    void unreviewedBuildsDoNotReachTheTransformer() {
        String path = "me/byteswing/primeseller/managers/AutoSellerManager.class";
        var meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("PrimeSeller-Fork");
        when(meta.getVersion()).thenReturn("2.1.2");
        byte[] sentinel = {1};
        PrimeSellerAdapter.review(meta, "f".repeat(64));
        assertSame(sentinel, PrimeSellerAdapter.adapt(meta, path, sentinel));
        when(meta.isFoliaSupported()).thenReturn(true);
        PrimeSellerAdapter.review(meta, "e90b54f3b50336e48f687865e378ed22336eb6dd57a5bdd233e70c267d7bc8ff");
        assertSame(sentinel, PrimeSellerAdapter.adapt(meta, path, sentinel));
    }

    @Test
    void originalBuildRequiresTheMatchingPinAndDescriptor() {
        var meta = mock(PluginMeta.class);
        when(meta.getName()).thenReturn("PrimeSeller");
        when(meta.getVersion()).thenReturn("3.0.1");
        String path = "me/byteswing/primeseller/tasks/AutoSellTask.class";
        byte[] sentinel = {1};
        PrimeSellerAdapter.review(meta, "e90b54f3b50336e48f687865e378ed22336eb6dd57a5bdd233e70c267d7bc8ff");
        assertSame(sentinel, PrimeSellerAdapter.adapt(meta, path, sentinel));
        when(meta.isFoliaSupported()).thenReturn(true);
        PrimeSellerAdapter.review(meta, "77584874de0261771f27befeb1fffd584312a07165be7c1c410cfe6fab560b1e");
        assertSame(sentinel, PrimeSellerAdapter.adapt(meta, path, sentinel));
    }

    @Test
    void concretePluginIndexesDoNotChangeBukkitReturnTypes() {
        ClassNode node = new ClassNode();
        node.name = "me/byteswing/primeseller/util/Util";
        var index = new FieldNode(Opcodes.ACC_STATIC, "playerSellItems", "Ljava/util/HashMap;", null, null);
        node.fields.add(index);
        var init = new MethodNode(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        var allocated = new TypeInsnNode(Opcodes.NEW, "java/util/HashMap");
        var construct = new MethodInsnNode(Opcodes.INVOKESPECIAL, allocated.desc, "<init>", "()V", false);
        var write = new FieldInsnNode(Opcodes.PUTSTATIC, node.name, index.name, index.desc);
        init.instructions.add(allocated);
        init.instructions.add(construct);
        init.instructions.add(write);
        node.methods.add(init);
        var action = new MethodNode(0, "sell", "()V", null, null);
        String desc = "([Lorg/bukkit/inventory/ItemStack;)Ljava/util/HashMap;";
        var remove = new MethodInsnNode(Opcodes.INVOKEINTERFACE, "org/bukkit/inventory/PlayerInventory",
            "removeItem", desc, true);
        var read = new FieldInsnNode(Opcodes.GETSTATIC, node.name, index.name, index.desc);
        var lookup = new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/util/HashMap", "get",
            "(Ljava/lang/Object;)Ljava/lang/Object;", false);
        action.instructions.add(remove);
        action.instructions.add(read);
        action.instructions.add(lookup);
        node.methods.add(action);

        PrimeSellerAdapter.adaptIndexes(node);
        assertEquals("java/util/concurrent/ConcurrentHashMap", allocated.desc);
        assertEquals(allocated.desc, construct.owner);
        assertEquals("Ljava/util/Map;", index.desc);
        assertEquals(index.desc, write.desc);
        assertEquals(index.desc, read.desc);
        assertEquals(Opcodes.INVOKEINTERFACE, lookup.getOpcode());
        assertEquals("java/util/Map", lookup.owner);
        assertTrue(lookup.itf);
        assertEquals(desc, remove.desc);
    }
}
