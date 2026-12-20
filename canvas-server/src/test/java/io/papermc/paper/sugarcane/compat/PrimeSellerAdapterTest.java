package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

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
}
