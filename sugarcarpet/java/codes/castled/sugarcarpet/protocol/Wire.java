package codes.castled.sugarcarpet.protocol;

import io.netty.buffer.Unpooled;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Map;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import org.joml.Vector3d;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.FriendlyByteBuf;

/** Fabric Carpet 26.4.1 and Servux 0.13.1. No Bukkit or world access in the codec. */
public final class Wire {
    public static final String CARPET = "carpet:hello";
    public static final String HUD = "servux:hud_metadata";
    public static final String STRUCTURES = "servux:structures";
    public static final String ENTITIES = "servux:entity_data";
    public static final String LITEMATICS = "servux:litematics";
    public static final String TWEAKS = "servux:tweaks";
    public static final String VERSION = "26.4.1";
    private static final int MAX_REQUEST = 4096;
    private static final int MAX_EXPANDED = 16384;

    private Wire() {}

    public record Request(int type, CompoundTag data, BlockPos block, int entity) {}

    public static Request decode(String channel, byte[] bytes) {
        if (bytes.length == 0 || bytes.length > MAX_REQUEST) return null;
        FriendlyByteBuf input = new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes));
        try {
            int type = CARPET.equals(channel) ? 0 : input.readVarInt();
            Request result = switch (channel) {
                case CARPET -> tag(type, input);
                case HUD -> switch (type) {
                    case 2 -> tag(type, input);
                    case 4, 8 -> new Request(type, readData(input), null, -1);
                    case 9 -> new Request(type, null, null, -1);
                    default -> null;
                };
                case STRUCTURES -> type == 3 || type == 4 ? tag(type, input) : null;
                case ENTITIES, LITEMATICS, TWEAKS -> switch (type) {
                    case 2 -> tag(type, input);
                    case 3 -> new Request(type, null, input.readBlockPos(), -1);
                    case 4 -> new Request(type, null, null, input.readVarInt());
                    default -> null;
                };
                default -> null;
            };
            if (HUD.equals(channel) && type == 9) return result;
            return input.isReadable() ? null : result;
        } catch (IOException | RuntimeException invalid) {
            return null;
        } finally {
            input.release();
        }
    }

    private static Request tag(int type, FriendlyByteBuf input) {
        return input.readNbt(new NbtAccounter(MAX_EXPANDED, 20)) instanceof CompoundTag body
            ? new Request(type, body, null, -1) : null;
    }

    // After metadata, Servux uses a four-byte length and a *named* NBT root.
    private static CompoundTag readData(FriendlyByteBuf input) throws IOException {
        int size = input.readInt();
        if (size < 2 || size != input.readableBytes()) throw new IOException("Invalid data length");
        byte[] payload = new byte[size];
        input.readBytes(payload);
        if (payload[0] == 0x1f && payload[1] == (byte) 0x8b) {
            try (var zip = new GZIPInputStream(new ByteArrayInputStream(payload))) {
                payload = zip.readNBytes(MAX_EXPANDED + 1);
            }
        }
        if (payload.length > MAX_EXPANDED) throw new IOException("Data limit exceeded");
        DataInputStream data = new DataInputStream(new ByteArrayInputStream(payload));
        CompoundTag tag = NbtIo.read(data, new NbtAccounter(MAX_EXPANDED, 20));
        if (data.available() != 0) throw new IOException("Trailing data");
        return tag;
    }

    static byte[] frame(Consumer<FriendlyByteBuf> writer) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            writer.accept(buffer);
            byte[] result = new byte[buffer.readableBytes()];
            buffer.readBytes(result);
            return result;
        } finally {
            buffer.release();
        }
    }

    public static byte[] hello() {
        CompoundTag tag = new CompoundTag();
        tag.putString("69", VERSION + "+v261219");
        return frame(out -> out.writeNbt(tag));
    }

    public static byte[] rules(Map<String, String> values) {
        CompoundTag tag = new CompoundTag();
        CompoundTag rules = new CompoundTag();
        values.forEach((name, value) -> {
            CompoundTag rule = new CompoundTag();
            rule.putString("Manager", "carpet");
            rule.putString("Rule", name);
            rule.putString("Value", value);
            rules.put(name, rule);
        });
        tag.put("Rules", rules);
        return frame(out -> out.writeNbt(tag));
    }

    private static ListTag point(Vector3d pos) {
        ListTag coordinates = new ListTag();
        coordinates.add(DoubleTag.valueOf(pos.x));
        coordinates.add(DoubleTag.valueOf(pos.y));
        coordinates.add(DoubleTag.valueOf(pos.z));
        return coordinates;
    }

    public static byte[] shape(String shape, String dimension, Vector3d from, Vector3d to) {
        CompoundTag item = new CompoundTag();
        item.putString("shape", shape);
        item.putString("dim", dimension);
        item.putInt("duration", 600);
        item.put("from", point(from));
        item.put("to", point(to));
        ListTag shapes = new ListTag();
        shapes.add(item);
        CompoundTag result = new CompoundTag();
        result.put("scShapes", shapes);
        return frame(out -> out.writeNbt(result));
    }

    public static byte[] metadata(String channel, CompoundTag tag) {
        String name = switch (channel) {
            case HUD -> "hud_data";
            case STRUCTURES -> "structure_bounding_boxes";
            case ENTITIES -> "entity_data";
            case TWEAKS -> "tweaks_data";
            case LITEMATICS -> "litematic_data";
            default -> throw new IllegalArgumentException(channel);
        };
        tag.putString("name", name);
        tag.putString("id", channel);
        tag.putInt("version", version(channel));
        tag.putString("servux", "servux-fabric-" + VERSION + "-SugarCarpet");
        return frame(out -> {
            out.writeVarInt(1);
            out.writeNbt(tag);
        });
    }

    public static int version(String channel) {
        return HUD.equals(channel) || STRUCTURES.equals(channel) ? 3 : 2;
    }

    public static byte[] data(int type, CompoundTag tag) {
        return data(type, tag, null);
    }

    public static byte[] data(int type, CompoundTag tag, Request request) {
        if (tag.sizeInBytes() > 1_048_576) return null;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            NbtIo.writeCompressed(tag, bytes);
        } catch (IOException invalid) {
            return null;
        }
        if (bytes.size() > 262144) return null;
        return frame(out -> {
            out.writeVarInt(type);
            // Structures go through Servux PacketSplitter, as a single bounded slice.
            if (type == 2) out.writeVarInt(bytes.size() + Integer.BYTES);
            if (request != null) {
                if (request.block() != null) out.writeBlockPos(request.block());
                else out.writeVarInt(request.entity());
            }
            out.writeInt(bytes.size());
            out.writeBytes(bytes.toByteArray());
        });
    }
}
