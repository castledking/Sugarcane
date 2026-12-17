import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;

/** Exercise the compiled server's writer against Netty's per-long wire format. */
public final class LongArrayCheck {
    private static boolean check(String name, ByteBuf buffer) {
        try {
            long[] data = {0x0102030405060708L, 0x0123456789abcdefL};
            buffer.writeByte(42);
            FriendlyByteBuf.writeFixedSizeLongArray(buffer, data);
            boolean ok = buffer.readableBytes() == 17 && buffer.readByte() == 42;
            for (long value : data) ok &= buffer.readLong() == value;
            System.out.println(name + " " + (ok ? "PASS" : "FAIL"));
            return ok;
        } finally {
            buffer.release();
        }
    }

    public static void main(String[] args) {
        boolean ok = check("heap", Unpooled.buffer(1));
        ok &= check("direct", Unpooled.directBuffer(1));
        ok &= check("slice", Unpooled.buffer(32).slice(4, 24).clear());
        ok &= check("composite", Unpooled.compositeBuffer()
            .addComponents(false, Unpooled.buffer(8).writeZero(8), Unpooled.buffer(9).writeZero(9)));
        if (!ok) throw new AssertionError("Writer index advanced without the expected payload");
    }
}
