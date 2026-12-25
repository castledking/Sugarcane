package lab;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;

/** Lab only. Asks "is anyone in this block" the way placement plugins do, far from the world's origin. */
public final class EmptyBoxProbe extends JavaPlugin {
    @Override public void onEnable() {
        World world = Bukkit.getWorlds().getFirst();
        Bukkit.getRegionScheduler().execute(this, world, 512, 512, () -> away(world));
        // The chunk's entities load after the chunk; a stand spawned before then is not in the world yet.
        world.addPluginChunkTicket(0, 0, this);
        Bukkit.getRegionScheduler().runDelayed(this, world, 0, 0, task -> origin(world), 40);
    }

    private void away(World world) {
        if (Bukkit.isOwnedByCurrentRegion(world, 0, 0)) throw new AssertionError("Expected a region away from the origin");
        Block air = world.getBlockAt(8200, 200, 8200);
        if (!air.isEmpty() || !air.getBoundingBox().equals(new BoundingBox())) throw new AssertionError("Expected a shapeless block");
        if (!world.getNearbyEntities(air.getBoundingBox()).isEmpty()) throw new AssertionError("Found someone in an empty box");
        try {
            world.getNearbyEntities(new BoundingBox(0, 0, 0, 1, 1, 1));
            throw new AssertionError("Read a region without owning it");
        } catch (IllegalStateException expected) {
            // Any box with room in it still needs its owner.
        }
        ArmorStand stand = world.spawn(new Location(world, 8200.5, 200, 8200.5), ArmorStand.class, s -> s.setPersistent(false));
        try {
            if (!world.getNearbyEntities(BoundingBox.of(air)).contains(stand)) throw new AssertionError("Missed the stand in its own cell");
        } finally {
            stand.remove();
        }
        getLogger().info("EMPTYBOX away ok");
    }

    private void origin(World world) {
        ArmorStand stand = world.spawn(new Location(world, 0, -1, 0), ArmorStand.class, s -> {
            s.setPersistent(false);
            s.setGravity(false);
        });
        try {
            if (!stand.isValid()) throw new AssertionError("The stand never joined the world");
            if (!world.getNearbyEntities(new BoundingBox()).contains(stand)) throw new AssertionError("The owner's answer changed");
        } finally {
            stand.remove();
        }
        getLogger().info("EMPTYBOX origin ok");
    }
}
