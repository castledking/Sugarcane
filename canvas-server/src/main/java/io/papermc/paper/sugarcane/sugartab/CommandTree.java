package io.papermc.paper.sugarcane.sugartab;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.hash.Hashing;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.papermc.paper.command.brigadier.argument.SerializableArgumentMapper;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.function.UnaryOperator;
import java.util.zip.Deflater;
import net.minecraft.commands.arguments.BrigadierWrapperArgument;
import net.minecraft.commands.arguments.MessageArgument;
import net.minecraft.commands.arguments.SerializableArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.coordinates.ColumnPosArgument;
import net.minecraft.commands.arguments.coordinates.RotationArgument;
import net.minecraft.commands.arguments.coordinates.Vec2Argument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * All commands that a player may see, ready to be sent. Players with the same commands share it.
 *
 * <p>It is made from the list that the player's own client would get if it was a new one. So everything that decides about
 * that list decides about this one: permissions, plugins that hide commands, and plugins that add arguments to it.
 */
final class CommandTree {
    private static final int LITERAL = 1, ARGUMENT = 2, EXECUTABLE = 4, REDIRECT = 8, DESCRIPTION = 16, RANGE = 32;
    private static final int WORD = 0, REST = 1, QUOTABLE = 2, NESTED = 3, WORDS = 4;
    private static final int PART_BYTES = 29_000;
    /** By id. They go away with the last player who has them. */
    private static final Cache<Long, CommandTree> KNOWN = CacheBuilder.newBuilder().weakValues().build();

    /** Only the names of what can follow, to find out whether a player may know something. */
    record Names(Map<String, Names> next) {
        static final Names NONE = new Names(Map.of());
    }

    /** The same commands have the same id, on every server. Never 0. */
    final long id;
    final List<byte[]> messages;
    final Names root;

    private CommandTree(final long id, final byte[] content, final Names root) {
        this.id = id;
        this.messages = messages(id, content);
        this.root = root;
    }

    /**
     * Can be called by any thread, as long as nobody changes the nodes.
     *
     * @param descriptions from the name of a command to its description or an empty text
     */
    static CommandTree of(final RootCommandNode<?> commands, final UnaryOperator<String> descriptions) {
        final Reference2IntOpenHashMap<CommandNode<?>> ids = new Reference2IntOpenHashMap<>();
        ids.defaultReturnValue(-1);
        final List<CommandNode<?>> nodes = new ArrayList<>();
        add(commands, ids, nodes);
        for (int i = 0; i < nodes.size(); i++) {
            final CommandNode<?> node = nodes.get(i);
            node.getChildren().forEach(child -> add(child, ids, nodes));
            // A plugin can remove a root while leaving an alias pointing to it.
            // Only serialize redirect targets also reachable through visible children.
        }

        final Map<String, Integer> texts = new LinkedHashMap<>();
        final FriendlyByteBuf body = new FriendlyByteBuf(Unpooled.buffer(nodes.size() * 8));
        body.writeVarInt(nodes.size());
        for (final CommandNode<?> node : nodes) {
            write(node, node instanceof LiteralCommandNode<?> && commands.getChild(node.getName()) == node ? descriptions.apply(node.getName()) : "", ids, texts, body);
        }
        final FriendlyByteBuf whole = new FriendlyByteBuf(Unpooled.buffer(body.readableBytes() * 2));
        whole.writeVarInt(texts.size());
        texts.keySet().forEach(whole::writeUtf);
        whole.writeBytes(body);
        final byte[] content = ByteBufUtil.getBytes(whole);

        final long hash = Hashing.sha256().hashBytes(content).asLong(), id = hash == 0 ? 1 : hash;
        try {
            return KNOWN.get(id, () -> new CommandTree(id, content, names(nodes, ids)));
        } catch (final ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void add(final CommandNode<?> node, final Reference2IntOpenHashMap<CommandNode<?>> ids, final List<CommandNode<?>> nodes) {
        if (ids.putIfAbsent(node, nodes.size()) == -1) nodes.add(node);
    }

    private static void write(
        final CommandNode<?> node, final String description, final Reference2IntOpenHashMap<CommandNode<?>> ids, final Map<String, Integer> texts, final FriendlyByteBuf out
    ) {
        final ArgumentType<?> type = node instanceof final ArgumentCommandNode<?, ?> argument ? argument.getType() : null;
        final double[] range = type == null ? null : range(type);
        final boolean redirect = node.getRedirect() != null && ids.containsKey(node.getRedirect());
        out.writeVarInt((type != null ? ARGUMENT : node instanceof LiteralCommandNode<?> ? LITERAL : 0)
            | (node.getCommand() != null ? EXECUTABLE : 0) | (redirect ? REDIRECT : 0)
            | (description.isEmpty() ? 0 : DESCRIPTION) | (range != null ? RANGE : 0));
        if (!(node instanceof RootCommandNode<?>)) out.writeVarInt(index(node.getName(), texts));
        if (type != null) {
            final SerializableArgument<?> argument = argument(type);
            final Identifier name = argument == null ? null : BuiltInRegistries.COMMAND_ARGUMENT_TYPE.getKey(argument.type());
            out.writeVarInt(index(name == null ? "" : name.toString(), texts)).writeVarInt(range != null ? WORD : shape(argument));
        }
        if (range != null) out.writeDouble(range[0]).writeDouble(range[1]);
        if (!description.isEmpty()) out.writeVarInt(index(description, texts));
        out.writeVarInt(node.getChildren().size());
        node.getChildren().forEach(child -> out.writeVarInt(ids.getInt(child)));
        if (redirect) out.writeVarInt(ids.getInt(node.getRedirect()));
    }

    private static int index(final String text, final Map<String, Integer> texts) {
        final Integer known = texts.putIfAbsent(text, texts.size());
        return known == null ? texts.size() - 1 : known;
    }

    private static @Nullable SerializableArgument<?> argument(final ArgumentType<?> type) {
        try {
            final ArgumentType<?> known = SerializableArgumentMapper.serializableOrThrow(type);
            return known instanceof final SerializableArgument<?> argument ? argument : SerializableArgument.unwrapOrThrow(known);
        } catch (final IllegalArgumentException | UnsupportedOperationException e) {
            return null; // made by a plugin
        }
    }

    /** Where the argument ends. Says enough about most types, so that the mod does not have to know them. */
    private static int shape(final @Nullable SerializableArgument<?> argument) {
        return switch (argument) {
            case StringArgument.Word _ -> WORD;
            case StringArgument.Greedy _ -> REST;
            case MessageArgument _ -> REST;
            case StringArgument.Quoted _ -> QUOTABLE;
            case BlockPosArgument _ -> WORDS + 3;
            case Vec3Argument _ -> WORDS + 3;
            case ColumnPosArgument _ -> WORDS + 2;
            case RotationArgument _ -> WORDS + 2;
            case Vec2Argument _ -> WORDS + 2;
            case null, default -> NESTED;
        };
    }

    private static double @Nullable [] range(final ArgumentType<?> type) {
        final Object plain = argument(type) instanceof final BrigadierWrapperArgument<?, ?> wrapper ? wrapper.original() : type;
        return switch (plain) {
            case final IntegerArgumentType number -> new double[]{number.getMinimum(), number.getMaximum()};
            case final LongArgumentType number -> new double[]{number.getMinimum(), number.getMaximum()};
            case final FloatArgumentType number -> new double[]{number.getMinimum(), number.getMaximum()};
            case final DoubleArgumentType number -> new double[]{number.getMinimum(), number.getMaximum()};
            default -> null;
        };
    }

    private static Names names(final List<CommandNode<?>> nodes, final Reference2IntOpenHashMap<CommandNode<?>> ids) {
        final List<Names> names = new ArrayList<>(nodes.size());
        for (final CommandNode<?> node : nodes) {
            names.add(node.getChildren().isEmpty() ? Names.NONE : new Names(HashMap.newHashMap(node.getChildren().size())));
        }
        for (int i = 0; i < nodes.size(); i++) {
            for (final CommandNode<?> child : nodes.get(i).getChildren()) {
                final int next = ids.getInt(child.getRedirect() != null && ids.containsKey(child.getRedirect()) ? child.getRedirect() : child);
                names.get(i).next.put(child.getName(), names.get(next));
            }
        }
        return names.getFirst();
    }

    private static List<byte[]> messages(final long id, final byte[] content) {
        final Deflater deflater = new Deflater();
        final FriendlyByteBuf packed = new FriendlyByteBuf(Unpooled.buffer(content.length / 4 + 64));
        try {
            deflater.setInput(content);
            deflater.finish();
            final byte[] buffer = new byte[8192];
            while (!deflater.finished()) packed.writeBytes(buffer, 0, deflater.deflate(buffer));
        } finally {
            deflater.end();
        }
        final byte[] bytes = ByteBufUtil.getBytes(packed);
        final int parts = Math.max(1, Math.ceilDiv(bytes.length, PART_BYTES));
        final List<byte[]> messages = new ArrayList<>(parts);
        for (int part = 0; part < parts; part++) {
            messages.add(Messages.tree(id, part, parts, Arrays.copyOfRange(bytes, part * PART_BYTES, Math.min(bytes.length, (part + 1) * PART_BYTES))));
        }
        return List.copyOf(messages);
    }
}
