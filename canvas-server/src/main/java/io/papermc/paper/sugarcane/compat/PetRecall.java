package io.papermc.paper.sugarcane.compat;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sittable;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityTameEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;

/** Replace the two world scans in PetTeleport_Improved 1.0.0. The plugin keeps its command and config gates. */
public final class PetRecall implements Listener {
    static final String PIN = "97b3f75449cac6c6da11a5bdfbd97ee670e407495947a59b524ee8c4a0ece272";
    private static final String ROOT = "me/Balbab/petTeleport_Improved/";
    static final String CALL = ROOT + "commands/CallPetCommand$1";
    static final String CHANGE = ROOT + "listeners/PlayerWorldChangeListener$1";
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    static void review(PluginMeta meta, String fingerprint) {
        if (PIN.equals(fingerprint) && "PetTeleport_Improved".equals(meta.getName())
                && "1.0.0".equals(meta.getVersion()) && !meta.isFoliaSupported()) REVIEWED.add(meta);
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        boolean change = (CHANGE + ".class").equals(path);
        if ((!change && !(CALL + ".class").equals(path)) || !REVIEWED.contains(meta)) return bytes;
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        String player = change ? "val$player" : "val$finalPlayer";
        if (!node.name.equals(change ? CHANGE : CALL)
                || node.fields.stream().noneMatch(f -> f.name.equals(player) && f.desc.equals(Type.getDescriptor(Player.class)))
                || !node.methods.removeIf(m -> m.name.equals("run") && m.desc.equals("()V"))) {
            throw new IllegalStateException("Unexpected PetTeleport_Improved callback");
        }
        var method = node.visitMethod(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
        method.visitCode();
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitFieldInsn(Opcodes.GETFIELD, node.name, player, Type.getDescriptor(Player.class));
        method.visitInsn(change ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
        method.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(PetRecall.class), "recall",
            "(Lorg/bukkit/entity/Player;Z)V", false);
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(2, 1);
        method.visitEnd();
        var writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    private record Pet(UUID owner, Tameable entity) {}
    private enum Outcome { SKIPPED, ARRIVED, FAILED }

    // Scheduling addresses only. Ownership, sitting and world are checked again on the pet's thread.
    private final ConcurrentHashMap<UUID, Pet> loaded = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Object> requests = new ConcurrentHashMap<>();
    private final LegacyCompat.Session session;

    private PetRecall(LegacyCompat.Session session) {
        this.session = session;
    }

    static PetRecall create(LegacyCompat.Session session) {
        return REVIEWED.contains(session.plugin.getPluginMeta()) ? new PetRecall(session) : null;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void added(EntityAddToWorldEvent event) {
        if (event.getEntity() instanceof Tameable pet && pet instanceof Sittable && pet.isTamed()) {
            UUID owner = pet.getOwnerUniqueId();
            if (owner != null) loaded.put(pet.getUniqueId(), new Pet(owner, pet));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void tamed(EntityTameEvent event) {
        if (event.getEntity() instanceof Tameable pet && pet instanceof Sittable && event.getOwner() != null) {
            loaded.put(pet.getUniqueId(), new Pet(event.getOwner().getUniqueId(), pet));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void removed(EntityRemoveFromWorldEvent event) {
        if (event.getEntity() instanceof Tameable pet && pet instanceof Sittable) {
            loaded.computeIfPresent(pet.getUniqueId(), (id, old) -> old.entity() == pet ? null : old);
        }
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        requests.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void changed(PlayerChangedWorldEvent event) {
        requests.remove(event.getPlayer().getUniqueId());
    }

    public static void recall(Player player, boolean change) {
        var session = LegacyCompat.callerSession();
        if (session == null || !session.live() || session.pets == null || !Bukkit.isOwnedByCurrentRegion(player)) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Pet recall requires the reviewed player callback");
        }
        if (player.isConnected() && Bukkit.getPlayer(player.getUniqueId()) == player) session.pets.start(player, change);
    }

    private void start(Player player, boolean change) {
        UUID owner = player.getUniqueId();
        Object ticket = new Object();
        if (requests.putIfAbsent(owner, ticket) != null) return;
        Location target = player.getLocation();
        var pending = new ArrayList<CompletableFuture<Outcome>>();
        for (Pet pet : loaded.values()) {
            if (pet.owner().equals(owner)) pending.add(move(pet.entity(), owner, target, ticket, change));
        }
        CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new)).orTimeout(30, TimeUnit.SECONDS)
            .whenComplete((ignored, error) -> {
                if (!session.live() || requests.get(owner) != ticket) return;
                if (error != null) session.plugin.getLogger().log(Level.WARNING, "Pet recall did not complete for " + owner, error);
                boolean failed = error != null || pending.stream().anyMatch(f -> f.getNow(null) == Outcome.FAILED);
                boolean moved = !failed && pending.stream().anyMatch(f -> f.getNow(null) == Outcome.ARRIVED);
                Runnable retired = () -> requests.remove(owner, ticket);
                if (!player.getScheduler().execute(session.plugin, () -> {
                    if (!requests.remove(owner, ticket) || !session.live() || !player.isConnected()
                            || Bukkit.getPlayer(owner) != player || player.getWorld() != target.getWorld()) return;
                    String message = resultMessage(change, moved, failed);
                    if (message != null) send(player, message);
                }, retired, 1L)) retired.run();
            });
    }

    private CompletableFuture<Outcome> move(Tameable pet, UUID owner, Location target, Object ticket, boolean change) {
        var result = new CompletableFuture<Outcome>();
        Runnable retired = () -> result.complete(Outcome.FAILED);
        try {
            if (!pet.getScheduler().execute(session.plugin, () -> {
                try {
                    if (!session.live() || requests.get(owner) != ticket || !pet.isValid() || pet.isDead()
                            || !pet.isTamed() || !owner.equals(pet.getOwnerUniqueId()) || ((Sittable) pet).isSitting()
                            || (!change && pet.getWorld() != target.getWorld())) {
                        result.complete(Outcome.SKIPPED);
                        return;
                    }
                    pet.teleportAsync(target.clone()).whenComplete((ok, ex) -> {
                        if (ex != null) result.completeExceptionally(ex);
                        else result.complete(Boolean.TRUE.equals(ok) ? Outcome.ARRIVED : Outcome.FAILED);
                    });
                } catch (RuntimeException ex) {
                    result.completeExceptionally(ex);
                }
            }, retired, 1L)) retired.run();
        } catch (RuntimeException ex) {
            result.completeExceptionally(ex);
        }
        return result;
    }

    static String resultMessage(boolean change, boolean moved, boolean failed) {
        if (failed) return change ? "sendWorldChangeFailed" : "sendTeleportFailed";
        if (moved) return change ? "sendWorldChangeSuccess" : "sendTeleportSuccess";
        return change ? null : "sendTeleportNoTarget";
    }

    private void send(Player player, String method) {
        try {
            Object messages = session.plugin.getClass().getMethod("getMessageUtils").invoke(session.plugin);
            messages.getClass().getMethod(method, Player.class).invoke(messages, player);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot send PetTeleport_Improved result", ex);
        }
    }
}
