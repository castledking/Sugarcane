package io.papermc.paper.sugarcane.event;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.player.PlayerRespawnEvent.RespawnReason;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.NullMarked;

/**
 * Fired on the player's owner before Canvas removes a player for respawn.
 * Read local player state here. Do not move the player, start another respawn, or read
 * foreign chunks. Bed and anchor validity is determined later by the destination region.
 *
 * <p>Proposals are applied in listener order once the vanilla destination is known.
 * Canvas' native respawn event can still change the result. Observe placement through
 * {@link io.canvasmc.canvas.event.PlayerPostRespawnAsyncEvent}.</p>
 */
@NullMarked
@ApiStatus.Experimental
public final class PlayerRespawnRequestEvent extends PlayerEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final RespawnReason reason;
    private final List<Proposal> proposals = new ArrayList<>();
    private final List<Condition> conditions = new ArrayList<>();
    private boolean open = true;

    private PlayerRespawnRequestEvent(Player player, RespawnReason reason) {
        super(player);
        this.reason = reason;
    }

    public enum Spawn { DEFAULT, BED, ANCHOR }

    public RespawnReason getRespawnReason() {
        return reason;
    }

    /**
     * Propose fixed coordinates. Only the selected kinds of vanilla spawn are affected.
     * If the destination chosen so far belongs to an excluded world, keep that destination.
     * The server copies all input values and skips destinations whose world unloads.
     * No user callbacks or chunk reads are needed to resolve a proposal.
     */
    public void propose(Location target, Set<Spawn> kinds, Set<UUID> excludedWorlds) {
        proposals.add(copyProposal(target, kinds, excludedWorlds));
    }

    /**
     * Propose a fixed death destination subject to a check on another owner. The check must
     * already be in progress and must not access the player from the destination region.
     * The server keeps the dead player on the original owner for up to 60 ticks without
     * blocking it. Failure, timeout or plugin disable skips this entry. Submit a fallback
     * first if the previous choice is unsuitable. Disconnect abandons the entire request.
     */
    public void proposeIf(Plugin plugin, Location target, Set<Spawn> kinds, Set<UUID> excludedWorlds,
                          CompletionStage<Boolean> check) {
        if (reason != RespawnReason.DEATH) throw new IllegalStateException("Only death respawns may wait for validation");
        if (!plugin.isEnabled()) throw new IllegalStateException("Validator is disabled");
        Proposal proposal = copyProposal(target, kinds, excludedWorlds);
        CompletableFuture<Boolean> accepted = new CompletableFuture<>();
        check.whenComplete((value, error) -> accepted.complete(error == null && Boolean.TRUE.equals(value)));
        conditions.add(new Condition(plugin, proposal, accepted));
        proposals.add(proposal);
    }

    private Proposal copyProposal(Location target, Set<Spawn> kinds, Set<UUID> excludedWorlds) {
        if (!open || !Bukkit.isOwnedByCurrentRegion(player)) {
            throw new IllegalStateException("Respawn proposal outside the request owner's callback");
        }
        if (kinds.isEmpty()) throw new IllegalArgumentException("Select at least one spawn kind");
        World world = Objects.requireNonNull(target.getWorld(), "Missing respawn world");
        Location copy = new Location(world, target.getX(), target.getY(), target.getZ(), target.getYaw(), target.getPitch());
        copy.checkFinite();
        if (Math.abs(copy.getX()) >= 30_000_000 || Math.abs(copy.getZ()) >= 30_000_000
                || copy.getY() < world.getMinHeight() || copy.getY() >= world.getMaxHeight()) {
            throw new IllegalArgumentException("Respawn proposal outside world bounds");
        }
        return new Proposal(world, copy, Set.copyOf(kinds), Set.copyOf(excludedWorlds));
    }

    private record Proposal(World world, Location target, Set<Spawn> kinds, Set<UUID> excluded) {}
    private record Condition(Plugin plugin, Proposal proposal, CompletableFuture<Boolean> accepted) {}

    @ApiStatus.Internal
    public static final class Preparation {
        private static final Preparation EMPTY = new Preparation(List.of(), List.of());
        private final List<Proposal> proposals;
        private final List<Condition> conditions;

        private Preparation(List<Proposal> proposals, List<Condition> conditions) {
            this.proposals = List.copyOf(proposals);
            this.conditions = List.copyOf(conditions);
        }

        public boolean pending() {
            for (Condition c : conditions) {
                if (c.plugin.isEnabled() && !c.accepted.isDone()) return true;
            }
            return false;
        }

        /** Called once on the original owner. No futures or plugins travel with the player. */
        public Plan finish() {
            if (proposals.isEmpty()) return Plan.EMPTY;
            List<Proposal> allowed = new ArrayList<>(proposals);
            for (Condition c : conditions) {
                if (!c.plugin.isEnabled() || !c.accepted.getNow(false)) {
                    allowed.removeIf(p -> p == c.proposal);
                }
            }
            return new Plan(allowed);
        }
    }

    @ApiStatus.Internal
    public static final class Plan {
        private static final Plan EMPTY = new Plan(List.of());
        private final List<Proposal> proposals;

        private Plan(List<Proposal> proposals) {
            this.proposals = List.copyOf(proposals);
        }

        public Location resolve(Location vanilla, boolean bed, boolean anchor, Predicate<World> available) {
            Spawn kind = bed ? Spawn.BED : anchor ? Spawn.ANCHOR : Spawn.DEFAULT;
            Location selected = vanilla;
            for (Proposal p : proposals) {
                if (p.kinds.contains(kind) && !p.excluded.contains(selected.getWorld().getUID()) && available.test(p.world)) {
                    selected = p.target.clone();
                }
            }
            return selected;
        }
    }

    @ApiStatus.Internal
    public static Preparation prepare(Player player, RespawnReason reason) {
        if (HANDLERS.getRegisteredListeners().length == 0) return Preparation.EMPTY;
        PlayerRespawnRequestEvent event = new PlayerRespawnRequestEvent(player, reason);
        try {
            event.callEvent();
            return new Preparation(event.proposals, event.conditions);
        } finally {
            event.open = false;
        }
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }
}
