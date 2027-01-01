package io.papermc.paper.sugarcane;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import net.minecraft.network.protocol.Packet;
import org.bukkit.plugin.java.JavaPlugin;
import org.jspecify.annotations.Nullable;

/**
 * Optional packet plugins, loaded by their own class loaders. Cache the lookups, never the decision:
 * listeners can be installed or removed while a connection stays open. An unfamiliar layout keeps the
 * ordinary packet path. Only the server's allowlisted PLAY broadcasts are eligible.
 */
public final class PacketHooks {
    private static final String PROTOCOL = "com.comphenix.protocol.injector.netty.channel.";
    private static final String PROXY = PROTOCOL + "NettyChannelProxy";
    static final String WIRE = PROTOCOL + "WirePacketEncoder";
    static final String EVENTS = "io.github.retrooper.packetevents.injector.handlers.PacketEventsEncoder";
    private static final String API = "com.github.retrooper.packetevents.";

    private PacketHooks() {
    }

    /**
     * Only for a server batch on its channel's network thread. ProtocolLib 5.5 marks the first write of
     * every scheduled task as filtered, even tasks without a packet field (including flushes and probes).
     * None of this batch's packets have been inspected. Consume the stale marker here, before the first
     * write, even if a different handler later rules out sharing. Leave individual send tasks alone.
     */
    public static void beginBatch(final Channel channel) {
        if (!channel.getClass().getName().equals(PROXY)) {
            return;
        }
        final ProxyFields fields = PROXIES.get(channel.getClass());
        if (fields != null) {
            try {
                final Object injector = fields.injector.get(channel);
                ((ThreadLocal<?>)fields.processed.get(injector)).remove();
            } catch (final ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                // Leave an unknown implementation to its usual channel proxy.
            }
        }
    }

    private static Field field(final Class<?> type, final String name) throws ReflectiveOperationException {
        final Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    // ClassValue lets a disabled plugin and its loader be collected. Do not retry an unsupported layout on every write.
    private abstract static class Lookup<T> extends ClassValue<@Nullable T> {
        abstract T resolve(Class<?> type) throws ReflectiveOperationException;

        @Override
        protected @Nullable T computeValue(final Class<?> type) {
            try {
                return this.resolve(type);
            } catch (final ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                return null;
            }
        }
    }

    private static void requirePlugin(final Class<?> type, final String name, final String version) {
        final JavaPlugin plugin = JavaPlugin.getProvidingPlugin(type);
        final String actual = plugin.getPluginMeta().getVersion();
        if (!plugin.getName().equals(name) || !(actual.equals(version) || actual.startsWith(version + "+") || actual.startsWith(version + "-"))) {
            throw new IllegalArgumentException("Unsupported " + name + " layout");
        }
    }

    private record ProxyFields(Field delegate, Field injector, Field manager, Field markers, Field skipped, Field processed, MethodHandle listens) {
    }

    private static final Lookup<ProxyFields> PROXIES = new Lookup<>() {
        @Override
        ProxyFields resolve(final Class<?> type) throws ReflectiveOperationException {
            requirePlugin(type, "ProtocolLib", "5.5.0");
            final Field injector = field(type, "injector");
            final Field manager = field(injector.getType(), "listenerManager");
            final MethodHandle listens = MethodHandles.publicLookup().findVirtual(manager.getType(), "mayHaveOutboundListener",
                MethodType.methodType(boolean.class, Class.class)).asType(MethodType.methodType(boolean.class, Object.class, Class.class));
            return new ProxyFields(field(type, "delegate"), injector, manager, field(injector.getType(), "savedMarkers"),
                field(injector.getType(), "skippedPackets"), field(injector.getType(), "processedPackets"), listens);
        }
    };

    record Protocol(Object manager, Map<?, ?> markers, Set<?> skipped, MethodHandle listens) {
        boolean observes(final Packet<?>[] packets) {
            for (final Packet<?> packet : packets) {
                if (this.observes(packet)) return true;
            }
            return false;
        }

        boolean observes(final Packet<?> packet) {
            if (!this.markers.isEmpty() || !this.skipped.isEmpty()) {
                return true;
            }
            try {
                return (boolean) this.listens.invokeExact(this.manager, packet.getClass());
            } catch (final VirtualMachineError fatal) {
                throw fatal;
            } catch (final Throwable unavailable) {
                return true;
            }
        }
    }

    static @Nullable Protocol protocol(final Channel proxy, final ChannelHandler wire) {
        if (!proxy.getClass().getName().equals(PROXY) || proxy.getClass().getClassLoader() != wire.getClass().getClassLoader()) {
            return null;
        }
        final ProxyFields fields = PROXIES.get(proxy.getClass());
        try {
            if (fields == null || fields.delegate.get(proxy) != proxy.pipeline().channel()) {
                return null;
            }
            final Object injector = fields.injector.get(proxy);
            return new Protocol(fields.manager.get(injector), (Map<?, ?>)fields.markers.get(injector),
                (Set<?>)fields.skipped.get(injector), fields.listens);
        } catch (final ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    // PacketEvents has no per-type subscription list. Its own Bukkit listener tracks login, configuration,
    // respawns and dimension changes, none of which are shared. Any other listener must receive a writable
    // copy of each packet body before compression, including listeners on the client-version side.
    private static final Lookup<Events> ENCODERS = new Lookup<>() {
        @Override
        Events resolve(final Class<?> type) throws ReflectiveOperationException {
            requirePlugin(type, "packetevents", "2.15.2");
            final ClassLoader loader = type.getClassLoader();
            final Class<?> api = loader.loadClass(API + "PacketEvents");
            final Class<?> manager = loader.loadClass(API + "event.EventManager");
            final Class<?> container = loader.loadClass(API + "event.EventContainer");
            final Class<?> internal = loader.loadClass("io.github.retrooper.packetevents.manager.InternalBukkitPacketListener");
            final Object instance = api.getMethod("getAPI").invoke(null);
            final Object events = loader.loadClass(API + "PacketEventsAPI").getMethod("getEventManager").invoke(instance);
            if (events.getClass() != loader.loadClass("io.github.retrooper.packetevents.factory.spigot.BukkitEventManager")) {
                throw new IllegalArgumentException("Unknown PacketEvents manager");
            }
            final MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            final Class<?> send = loader.loadClass(API + "event.PacketSendEvent");
            final Class<?> user = loader.loadClass(API + "protocol.player.User");
            final MethodHandle dispatch = lookup.findStatic(loader.loadClass(API + "util.PacketEventsImplHelper"), "handleClientBoundPacket",
                MethodType.methodType(send, Object.class, user, Object.class, Object.class, boolean.class))
                .asType(MethodType.methodType(Object.class, Channel.class, Object.class, Object.class, ByteBuf.class, boolean.class));
            final MethodHandle after = lookup.findVirtual(send, "hasTasksAfterSend", MethodType.methodType(boolean.class))
                .asType(MethodType.methodType(boolean.class, Object.class));
            final MethodHandle tasks = lookup.findVirtual(send, "getTasksAfterSend", MethodType.methodType(List.class))
                .asType(MethodType.methodType(List.class, Object.class));
            return new Events(field(api, "API"), instance, field(manager, "serverListeners").get(events), field(manager, "clientListeners").get(events),
                field(container, "listeners"), internal, field(type, "hold"), field(type, "queuedMessages"),
                type.getField("preVia"), type.getField("compressionHandled"), type.getField("relocateOnCompression"),
                type.getField("user"), type.getField("player"), dispatch, after, tasks);
        }
    };

    private record Events(Field api, Object instance, Object server, Object client, Field listeners, Class<?> internal,
                          Field hold, Field queue, Field preVia, Field handled, Field relocate,
                          Field user, Field player, MethodHandle dispatch, MethodHandle after, MethodHandle tasks) {
        // Leave queuing, translation and handler relocation entirely to the plugin.
        boolean ready(final ChannelHandler handler) {
            try {
                return this.api.get(null) == this.instance && !this.hold.getBoolean(handler)
                    && ((Queue<?>)this.queue.get(handler)).isEmpty() && ((Enum<?>)this.preVia.get(handler)).name().equals("NORMAL")
                    && (this.handled.getBoolean(handler) || !this.relocate.getBoolean(handler));
            } catch (final ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                return false;
            }
        }

        @SuppressWarnings("unchecked")
        ChannelPromise inspect(final ChannelHandlerContext ctx, final ByteBuf body) throws Throwable {
            // Use PacketEvents' own dispatcher for both the event and any wrapper re-encode. The normal
            // PLAY path uses the user's encoder state, server version and server-side listeners.
            final ChannelHandler handler = ctx.handler();
            final Object event = this.dispatch.invokeExact(ctx.channel(), this.user.get(handler), this.player.get(handler), body, true);
            if (event == null || !(boolean)this.after.invokeExact(event)) {
                return ctx.voidPromise();
            }
            final List<Runnable> actions = (List<Runnable>)this.tasks.invokeExact(event);
            return ctx.voidPromise().unvoid().addListener(result -> actions.forEach(Runnable::run));
        }

        boolean observes(final ChannelHandler handler) {
            try {
                final Object[] serverSide = (Object[])this.listeners.get(this.server);
                return serverSide.length != 1 || serverSide[0].getClass() != this.internal
                    || ((Object[])this.listeners.get(this.client)).length != 0 || !this.ready(handler);
            } catch (final ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                return true;
            }
        }
    }

    record ByteHook(ChannelHandlerContext context, ChannelHandlerContext encoder, Events events) {
        boolean observes() {
            return this.events.observes(this.context.handler());
        }

        void send(final byte[] body) {
            // Each listener gets an independent, expandable copy. Small packets will be copied into the
            // final direct buffer after the callback, so do not allocate a direct buffer for each one.
            final ByteBuf copy = body.length <= 256 ? Unpooled.buffer(body.length) : this.encoder.alloc().ioBuffer(body.length);
            copy.writeBytes(body);
            if (this.context.isRemoved() || !this.events.ready(this.context.handler())) {
                this.encoder.write(copy, this.encoder.voidPromise());
                return;
            }

            // Most listeners have no completion task. Allocate a promise only when requested. Never
            // retry an event after dispatch, since a listener may already have acted on it.
            final ChannelPromise promise;
            try {
                promise = this.events.inspect(this.context, copy);
            } catch (final Throwable error) {
                copy.release();
                if (error instanceof final VirtualMachineError fatal) throw fatal;
                this.context.voidPromise().tryFailure(error);
                return;
            }
            if (copy.isReadable()) {
                this.context.write(copy, promise);
            } else {
                copy.release();
                promise.trySuccess();
            }
        }
    }

    static @Nullable ByteHook events(final ChannelHandler handler, final ChannelHandlerContext encoder) {
        final Events events = ENCODERS.get(handler.getClass());
        final ChannelHandlerContext context = encoder.pipeline().context(handler);
        if (events == null || context == null || context.executor() != encoder.channel().eventLoop()) {
            return null;
        }
        return new ByteHook(context, encoder, events);
    }
}
