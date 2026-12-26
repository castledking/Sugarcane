package io.papermc.paper.sugarcane.sugartab;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.tree.RootCommandNode;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.zip.InflaterInputStream;
import net.minecraft.network.FriendlyByteBuf;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.mojang.brigadier.builder.LiteralArgumentBuilder.literal;
import static com.mojang.brigadier.builder.RequiredArgumentBuilder.argument;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Everything that a player gets to know, and that a hidden command looks exactly like one that does not exist. */
@Normal
public class SugarTabTest {
    private static CommandDispatcher<Object> commands(final boolean secret) {
        final CommandDispatcher<Object> commands = new CommandDispatcher<>();
        commands.register(literal("give").then(argument("name", StringArgumentType.word()).executes(_ -> 1)
            .then(argument("count", IntegerArgumentType.integer(1, 99)).executes(_ -> 1))));
        commands.register(literal("say").then(argument("text", StringArgumentType.greedyString()).executes(_ -> 1)));
        if (secret) {
            commands.register(literal("secret").executes(_ -> 1).then(literal("door").then(argument("count", IntegerArgumentType.integer(1, 5)))));
        }
        commands.register(literal("run").redirect(commands.getRoot()));
        return commands;
    }

    private static byte[] answer(final CommandDispatcher<Object> all, final CommandTree seen, final String text) {
        final com.mojang.brigadier.StringReader reader = new com.mojang.brigadier.StringReader(text);
        reader.skip();
        final ParseResults<Object> results = all.parse(reader, new Object());
        final Reading.Result filtered = Reading.of(seen, results, "home"::equals, null);
        return Messages.answer(1, filtered.suggestions().join(), filtered.reading());
    }

    /** The other direction. Written down once more, so that it does not only agree with itself. */
    private static String read(final byte[] answer) {
        final FriendlyByteBuf in = new FriendlyByteBuf(Unpooled.wrappedBuffer(answer));
        assertEquals(3, in.readVarInt());
        in.readVarInt();
        final StringBuilder text = new StringBuilder().append(in.readVarInt()).append('-').append(in.readVarInt());
        for (int left = in.readVarInt(); left > 0; left--) {
            text.append(' ').append(in.readUtf());
            final String tooltip = in.readUtf();
            if (!tooltip.isEmpty()) text.append('(').append(tooltip).append(')');
        }
        text.append(" |");
        for (int left = in.readVarInt(); left > 0; left--) {
            text.append(' ').append(in.readVarInt()).append('+').append(in.readVarInt()).append(in.readVarInt() == 1 ? "a" : "l");
        }
        final int errorAt = in.readVarInt();
        final String error = in.readUtf();
        if (errorAt > 0) text.append(" | ").append(errorAt - 1).append(' ').append(error);
        assertEquals(0, in.readableBytes());
        return text.toString();
    }

    private static List<String> read(final CommandTree tree) throws IOException {
        final ByteArrayOutputStream packed = new ByteArrayOutputStream();
        for (int part = 0; part < tree.messages.size(); part++) {
            final FriendlyByteBuf in = new FriendlyByteBuf(Unpooled.wrappedBuffer(tree.messages.get(part)));
            assertEquals(List.of(2, tree.id, part, tree.messages.size()), List.of(in.readVarInt(), in.readLong(), in.readVarInt(), in.readVarInt()));
            in.readBytes(packed, in.readableBytes());
        }
        final byte[] content = new InflaterInputStream(new java.io.ByteArrayInputStream(packed.toByteArray())).readAllBytes();
        final FriendlyByteBuf in = new FriendlyByteBuf(Unpooled.wrappedBuffer(content));
        final List<String> texts = new ArrayList<>(), nodes = new ArrayList<>();
        for (int left = in.readVarInt(); left > 0; left--) texts.add(in.readUtf());
        for (int left = in.readVarInt(); left > 0; left--) {
            final int flags = in.readVarInt();
            final StringBuilder node = new StringBuilder(switch (flags & 3) {
                case 0 -> "root";
                case 1 -> texts.get(in.readVarInt());
                default -> "<" + texts.get(in.readVarInt()) + "> " + texts.get(in.readVarInt()) + " " + in.readVarInt();
            });
            if ((flags & 32) != 0) node.append(" ").append(in.readDouble()).append("..").append(in.readDouble());
            if ((flags & 16) != 0) node.append(" '").append(texts.get(in.readVarInt())).append('\'');
            if ((flags & 4) != 0) node.append(" !");
            node.append(" ").append(java.util.Arrays.toString(in.readVarIntArray()));
            if ((flags & 8) != 0) node.append(" -> ").append(in.readVarInt());
            nodes.add(node.toString());
        }
        assertEquals(0, in.readableBytes());
        return nodes;
    }

    private static CommandTree tree(final CommandDispatcher<Object> commands) {
        return CommandTree.of(commands.getRoot(), name -> name.equals("give") ? "Gives things" : "");
    }

    @Test
    public void theTreeHasEverything() throws IOException {
        assertEquals(List.of(
            "root [1, 2, 3]", "give 'Gives things' [4]", "say [5]", "run [] -> 0",
            "<name> minecraft:word 0 ! [6]", "<text> minecraft:greedy_string 1 ! []", "<count> minecraft:integer 0 1.0..99.0 ! []"
        ), read(tree(commands(false))));
    }

    @Test
    public void playersWithTheSameCommandsShareThem() {
        assertSame(tree(commands(false)), tree(commands(false)));
        assertNotEquals(tree(commands(false)).id, tree(commands(true)).id);
        assertEquals(tree(new CommandDispatcher<>(new RootCommandNode<>())).messages.size(), 1);
    }

    @Test
    public void saysHowItUnderstoodACommand() {
        final CommandDispatcher<Object> commands = commands(false);
        final CommandTree tree = tree(commands);
        assertEquals("1-2 give | | 1 Unknown or incomplete command. See below for error", read(answer(commands, tree, "/g")));
        assertEquals("0-0 | 1+4l 6+1a", read(answer(commands, tree, "/give a")));
        assertEquals("0-0 | 1+4l", read(answer(commands, tree, "/give ")));
        assertEquals("0-0 | 1+4l 6+1a 8+2a", read(answer(commands, tree, "/give a 12")));
        assertEquals("0-0 | 1+4l 6+1a | 8 Integer must not be more than 99: found 100", read(answer(commands, tree, "/give a 100")));
        assertEquals("5-6 give | 1+3l | 5 Incorrect argument for command", read(answer(commands, tree, "/run g")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/s", "/sec", "/secret", "/secret ", "/secret d", "/secret door", "/secret door ", "/secret door 9", "/secret x",
        "/run ", "/run s", "/run secret", "/run secret ", "/run secret door 9", "/run run secret", "/say secret", "/give secret 1"})
    public void aHiddenCommandDoesNotExist(final String text) {
        final CommandDispatcher<Object> without = commands(false), with = commands(true);
        final CommandTree seen = tree(without);
        assertEquals(read(answer(without, seen, text)), read(answer(with, seen, text)));
        assertArrayEquals(answer(without, seen, text), answer(with, seen, text));
    }

    /** Plugins may add arguments to the player's list. The server still has one for all of them, and asks the plugin. */
    @Test
    public void pluginsDecideAboutTheirOwnCommands() {
        final CommandDispatcher<Object> server = commands(false), client = commands(false);
        for (final String name : List.of("home", "other")) {
            server.register(literal(name).then(argument("args", StringArgumentType.greedyString()).suggests((_, builder) -> builder.suggest("set").buildFuture())));
            client.register(literal(name).then(literal("set")));
        }
        assertEquals("6-7 set | 1+4l 6+1a", read(answer(server, tree(client), "/home s")));
        assertEquals("6-6 set | 1+4l", read(answer(server, tree(client), "/home ")));
        assertEquals("0-0 | 1+5l | 7 Incorrect argument for command", read(answer(server, tree(client), "/other s")), "a hidden argument provider must not contribute");
    }

    @Test
    public void removedRedirectTargetsStayPrivate() throws IOException {
        final CommandDispatcher<Object> server = commands(true);
        server.register(literal("alias").redirect(server.getRoot().getChild("secret")));
        server.getRoot().removeCommand("secret");
        final CommandTree filtered = tree(server);
        assertEquals(false, read(filtered).stream().anyMatch(line -> line.contains("door") || line.contains("secret")));
        assertEquals("0-0 | 1+5l", read(answer(server, filtered, "/alias ")));
    }

    @Test
    public void pluginOverridesCannotRestoreHiddenRoots() {
        final CommandDispatcher<Object> server = commands(true);
        final var reader = new com.mojang.brigadier.StringReader("/s");
        reader.skip();
        final var parsed = server.parse(reader, new Object());
        final StringRange range = StringRange.between(1, 2);
        final Suggestions override = new Suggestions(range, List.of(new Suggestion(range, "say"), new Suggestion(range, "secret")));
        final Reading.Result result = Reading.of(tree(commands(false)), parsed, _ -> false, override);
        assertEquals("1-2 say | | 1 Unknown or incomplete command. See below for error", read(Messages.answer(2, override, result.reading())));
    }

    @Test
    public void hiddenArgumentProvidersAreNotInvoked() {
        final CommandDispatcher<Object> server = commands(false);
        server.register(literal("warp").then(argument("private", StringArgumentType.word())
            .suggests((_, builder) -> { throw new AssertionError("hidden provider ran"); })));
        final CommandDispatcher<Object> client = commands(false);
        client.register(literal("warp"));
        assertEquals("0-0 | 1+4l", read(answer(server, tree(client), "/warp ")));
    }

    @Test
    public void longAnswersEndEarly() {
        final List<Suggestion> many = new ArrayList<>();
        for (int i = 0; i < 1000; i++) many.add(new Suggestion(StringRange.between(1, 2), "ä".repeat(40) + i, new LiteralMessage("§cRed\nand more")));
        final byte[] answer = Messages.answer(1, new Suggestions(StringRange.between(1, 2), many), new Reading(List.of(), -1, null, _ -> true));
        assertEquals(true, answer.length <= 30_000 && answer.length > 29_000);
        assertEquals("ä".repeat(40) + "0(Red)", read(answer).split(" ")[1]);
    }

    /** The same file as in SugarTab. */
    @Test
    public void theExamplesOfTheProtocolAreRight() throws IOException {
        final Properties examples = new Properties();
        try (final InputStream file = this.getClass().getResourceAsStream("/sugartab/protocol-examples.txt")) {
            examples.load(new java.io.InputStreamReader(file, StandardCharsets.UTF_8));
        }
        final Reading spans = new Reading(List.of(new Reading.Span(1, 4, false), new Reading.Span(6, 2, true)), -1, null, _ -> true);
        final Reading error = new Reading(List.of(), 6, new SimpleCommandExceptionType(new LiteralMessage("No player was found")).create().getRawMessage(), _ -> false);
        final StringRange range = StringRange.between(6, 8);
        final java.util.Map<String, byte[]> own = java.util.Map.of(
            "welcome", Messages.welcome(1, 20, 256),
            "answer", Messages.answer(300, new Suggestions(range, List.of(new Suggestion(range, "Zoë"), new Suggestion(range, "Zorro", new LiteralMessage("A fox")))), spans),
            "error", Messages.answer(301, new Suggestions(StringRange.at(9), List.of()), error),
            "tree", Messages.tree(7, 1, 2, new byte[]{3})
        );
        own.forEach((name, message) -> assertEquals(examples.getProperty(name), HexFormat.of().formatHex(message), name));
    }
}
