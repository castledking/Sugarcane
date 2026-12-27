package io.papermc.paper.sugarcane.sugartab;

import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import io.canvasmc.canvas.GlobalConfiguration;
import io.netty.buffer.Unpooled;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.UnaryOperator;
import net.minecraft.commands.Commands;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jspecify.annotations.Nullable;

/**
 * One player's SugarTab, a mod that brings the command completion of new versions to old ones.
 *
 * <p>Old versions get no list of commands, only the names that Tab finds. SugarTab asks for more, and only then does it get
 * something: the player's commands with all arguments, and with every answer also tooltips and what is wrong with a command.
 *
 * <p>Answers come from where new versions get theirs. The same events are called, and plugins and permissions have the
 * same say. A player has one request at a time and at most one per tick. When more come in, only the newest one counts.
 *
 * <p>Except for {@link #commandsChanged} and what is called from there, everything belongs to the thread that ticks the
 * player.
 */
public final class SugarTab {
    private static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("sugartab", "v1");
    private static final int VERSION = 1, REQUESTS_PER_SECOND = 20, LONGEST_TEXT = 256;
    /** Some requests never get an answer, for example when a plugin fails. */
    private static final long LOST_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final long GREETING_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final LongAdder ANSWERED = new LongAdder(), REPLACED = new LongAdder(), LOST = new LongAdder();

    private static final class Request {
        final int id;
        final String text;
        long started;
        /** Written before the answer comes, by whoever completes it. */
        @Nullable Reading reading;

        Request(final int id, final String text) {
            this.id = id;
            this.text = text;
        }
    }

    private final ServerGamePacketListenerImpl connection;
    private volatile boolean on;
    /** The tree that the mod has, from a greeting that waits. */
    private @Nullable Long greeting;
    private long lastGreeting = System.nanoTime() - GREETING_NANOS;
    private volatile @Nullable Request waiting;
    private final AtomicReference<@Nullable Request> running = new AtomicReference<>();
    private boolean startedInThisTick;
    private int lastRequest;

    /** Published only when this revision is still current. */
    private volatile @Nullable CommandTree tree;
    private volatile long revision = -1;
    private long clientHas;
    /** The commands changed while nobody listened. */
    private boolean outdated = true;

    private SugarTab(final ServerGamePacketListenerImpl connection) {
        this.connection = connection;
    }

    /** @return whether this message was for SugarTab. Otherwise it may be for a plugin */
    public static boolean receive(final ServerGamePacketListenerImpl connection, final CustomPacketPayload payload) {
        if (!(payload instanceof DiscardedPayload(final Identifier channel, final byte[] data)) || !channel.equals(CHANNEL)) return false;
        if (connection.sugarcane$sugarTab == null) {
            if (!GlobalConfiguration.getInstance().networking.sugarTabCompletion
                || !io.papermc.paper.configuration.GlobalConfiguration.get().commands.tabCompletion) return false;
            connection.sugarcane$sugarTab = new SugarTab(connection);
        }
        try {
            if (data.length > 30_000) return true;
            connection.sugarcane$sugarTab.receive(new FriendlyByteBuf(Unpooled.wrappedBuffer(data)));
        } catch (final RuntimeException _) {
            // It does not fit the protocol. Nobody else can do anything with it either
        }
        return true;
    }

    private void receive(final FriendlyByteBuf in) {
        switch (in.readVarInt()) {
            case Messages.HELLO -> {
                final int oldest = in.readVarInt(), newest = in.readVarInt();
                in.readUtf(256); // which SugarTab this is
                if (oldest > VERSION || newest < VERSION) return;
                this.greeting = in.readLong();
                this.greet();
            }
            case Messages.REQUEST -> {
                final Request request = new Request(in.readVarInt(), in.readUtf(LONGEST_TEXT));
                if (!this.on || request.id <= this.lastRequest || !request.text.startsWith("/")) return;
                final int space = request.text.indexOf(' ');
                if (request.text.length() > 64 && (space < 0 || space >= 64)) return;
                this.lastRequest = request.id;
                if (this.waiting != null) REPLACED.increment();
                this.waiting = request;
                this.start();
            }
            case Messages.STOP -> {
                this.on = false;
                this.greeting = null;
                this.waiting = null;
                this.running.set(null);
            }
            default -> {
            }
        }
    }

    public void tick() {
        this.startedInThisTick = false;
        this.greet();
        final Request running = this.running.get();
        if (running != null && System.nanoTime() - running.started > LOST_NANOS && this.running.compareAndSet(running, null)) LOST.increment();
        this.start();
    }

    private void greet() {
        final long now = System.nanoTime();
        if (this.greeting == null || now - this.lastGreeting < GREETING_NANOS) return;
        this.lastGreeting = now;
        final boolean outdated;
        synchronized (this) {
            this.on = true;
            this.running.set(null);
            this.waiting = null;
            this.lastRequest = 0;
            this.clientHas = this.greeting;
            this.send(Messages.welcome(VERSION, REQUESTS_PER_SECOND, LONGEST_TEXT));
            if (!this.outdated) this.sendTree();
            outdated = this.outdated;
            this.outdated = false;
        }
        this.greeting = null;
        if (outdated) this.connection.player.level().getServer().getCommands().sendCommands(this.connection.player);
    }

    private void start() {
        final Request request = this.waiting;
        final long revision = this.connection.sugarcaneCommandRevision.get();
        final CommandTree tree = this.tree;
        if (!this.on || revision != this.revision || request == null || tree == null || this.startedInThisTick || this.running.get() != null) return;
        this.waiting = null;
        this.startedInThisTick = true;

        final int end = request.text.indexOf(' ');
        if (end >= 0 && !tree.root.next().containsKey(request.text.substring(1, end))) {
            this.answer(request, Suggestions.empty().join(), Reading.unknown());
            return;
        }
        request.started = System.nanoTime();
        this.running.set(request);
        this.connection.sugarcane$complete(
            request.text, (result, override) -> {
                if (this.running.get() != request || this.connection.sugarcaneCommandRevision.get() != revision) return Suggestions.empty();
                final Reading.Result filtered = Reading.of(tree, result.parseResults(), SugarTab::isPlugins, override);
                request.reading = filtered.reading();
                return filtered.suggestions();
            }, suggestions -> {
                if (!this.running.compareAndSet(request, null)) return;
                if (!this.on || !this.connection.isAcceptingMessages() || this.waiting != null || this.connection.sugarcaneCommandRevision.get() != revision) {
                    REPLACED.increment();
                } else {
                    this.answer(request, suggestions, request.reading == null ? Reading.NOTHING : request.reading);
                }
            }
        );
    }

    private void answer(final Request request, final Suggestions suggestions, final Reading reading) {
        ANSWERED.increment();
        this.send(Messages.answer(request.id, suggestions, reading));
    }

    private static boolean isPlugins(final String command) {
        final var node = MinecraftServer.getServer().getCommands().upstreamDispatcher.getRoot().getChild(command);
        return node != null && node.wrappedCached instanceof BukkitCommandNode;
    }

    /**
     * The player has other commands than before.
     *
     * @param commands what the player may see. Belongs to this from now on
     */
    public void commandsChanged(final long revision, final RootCommandNode<?> commands) {
        synchronized (this) {
            if (!this.on) {
                this.outdated = true;
                return;
            }
            this.running.set(null);
        }
        Commands.COMMAND_SENDING_POOL.execute(() -> {
            if (revision != this.connection.sugarcaneCommandRevision.get() || !this.connection.isAcceptingMessages()) return;
            final CommandTree tree = CommandTree.of(commands, descriptions(commands));
            synchronized (this) {
                if (revision != this.connection.sugarcaneCommandRevision.get()) return;
                this.tree = tree;
                this.revision = revision;
                this.sendTree();
            }
        });
    }

    private void sendTree() {
        final CommandTree tree = this.tree;
        if (tree == null || !this.on || tree.id == this.clientHas || this.revision != this.connection.sugarcaneCommandRevision.get() || !this.connection.isAcceptingMessages()) return;
        this.clientHas = tree.id;
        tree.messages.forEach(this::send);
    }

    /** What plugins say about their commands. Everything from Minecraft has none. */
    private static UnaryOperator<String> descriptions(final RootCommandNode<?> commands) {
        // The upstream dispatcher holds converted literals. Paper keeps each original API node in wrappedCached.
        final var root = MinecraftServer.getServer().getCommands().upstreamDispatcher.getRoot();
        final Map<String, String> descriptions = new LinkedHashMap<>();
        for (final CommandNode<?> command : commands.getChildren()) {
            final var raw = root.getChild(command.getName());
            if (raw == null) continue;
            final CommandNode<?> node = raw.wrappedCached == null ? raw : raw.wrappedCached;
            String description = null;
            if (node instanceof final BukkitCommandNode bukkit) {
                description = bukkit.getBukkitCommand().getDescription();
            } else if (node.apiCommandMeta != null) {
                description = node.apiCommandMeta.description();
            }
            if (description != null) descriptions.put(command.getName(), Messages.explanation(description));
        }
        return name -> descriptions.getOrDefault(name, "");
    }

    private void send(final byte[] message) {
        this.connection.send(new ClientboundCustomPayloadPacket(new DiscardedPayload(CHANNEL, message)));
    }

    public boolean isOn() {
        return this.on;
    }

    /** What happened since the server started. */
    public static Map<String, Long> counts() {
        final Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("answered", ANSWERED.sum());
        counts.put("replaced by newer ones", REPLACED.sum());
        counts.put("without an answer", LOST.sum());
        return counts;
    }
}
