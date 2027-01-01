package codes.castled.sugarcarpet;

import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueOutput;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.craftbukkit.util.CraftSpawnCategory;
import org.bukkit.entity.Player;

/** Read on the viewing player's entity scheduler. Never acquires a remote chunk. */
final class WorldData {
    private WorldData() {}

    static ServerPlayer handle(Player player) {
        return ((CraftPlayer) player).getHandle();
    }

    static CompoundTag spawn() {
        World world = Bukkit.getWorlds().getFirst();
        Location spawn = world.getSpawnLocation();
        CompoundTag tag = new CompoundTag();
        tag.putString("spawnDimension", world.getKey().toString());
        tag.putInt("spawnPosX", spawn.getBlockX());
        tag.putInt("spawnPosY", spawn.getBlockY());
        tag.putInt("spawnPosZ", spawn.getBlockZ());
        return tag;
    }

    static CompoundTag weather(World world) {
        CompoundTag tag = new CompoundTag();
        tag.putBoolean("isRaining", world.hasStorm());
        tag.putBoolean("isThundering", world.isThundering());
        tag.putInt("SetRaining", world.getWeatherDuration());
        tag.putInt("SetThundering", world.getThunderDuration());
        tag.putInt("SetClear", world.getClearWeatherDuration());
        return tag;
    }

    record Timing(double tps, double mspt) {
        String summary() {
            return String.format(Locale.ROOT, "%.1f TPS  %.2f ms/tick", tps, mspt);
        }

        CompoundTag tag(ServerLevel level) {
            var manager = level.getServer().tickRateManager();
            CompoundTag data = new CompoundTag();
            data.putDouble("tps", manager.isFrozen() ? 0 : tps);
            data.putDouble("mspt", mspt);
            data.putLong("sprintTicks", 0);
            data.putBoolean("frozen", manager.isFrozen());
            data.putBoolean("sprinting", manager.isSprinting());
            data.putBoolean("stepping", manager.isSteppingForward());
            return data;
        }
    }

    static Timing timing() {
        double tps = Bukkit.getTPS()[0];
        double mspt = Bukkit.getAverageTickTime();
        return new Timing(Double.isFinite(tps) ? tps : 0, Double.isFinite(mspt) ? mspt : 0);
    }

    // The order is part of MiniHUD's MobCapData codec, including the final MISC slot.
    private static final MobCategory[] CATEGORIES = {
        MobCategory.MONSTER, MobCategory.CREATURE, MobCategory.AMBIENT, MobCategory.AXOLOTLS,
        MobCategory.UNDERGROUND_WATER_CREATURE, MobCategory.WATER_CREATURE, MobCategory.WATER_AMBIENT, MobCategory.MISC
    };

    record Caps(String summary, CompoundTag tag) {}

    static Caps caps(Player viewer) {
        ServerPlayer player = handle(viewer);
        ServerLevel level = player.level();
        var state = level.getChunkSource().getLastSpawnState();
        boolean local = level.paperConfig().entities.spawning.perPlayerMobSpawns;
        ListTag entries = new ListTag();
        StringBuilder text = new StringBuilder();
        for (MobCategory category : CATEGORIES) {
            int count = 0;
            int limit = 0;
            if (category != MobCategory.MISC) {
                limit = viewer.getWorld().getSpawnLimit(CraftSpawnCategory.toBukkit(category));
                if (local) {
                    count = player.mobCounts[category.ordinal()];
                } else if (state != null) {
                    count = state.getMobCategoryCounts().getInt(category);
                    limit = (int) ((long) limit * state.getSpawnableChunkCount() / 289);
                }
                if (!text.isEmpty()) text.append("  ");
                text.append(category.getName()).append(' ').append(count).append('/').append(limit);
            }
            CompoundTag entry = new CompoundTag();
            entry.putInt("current", count);
            entry.putInt("cap", limit);
            entries.add(entry);
        }
        CompoundTag data = new CompoundTag();
        data.putLong("WorldTick", level.getGameTime());
        data.putInt("cap_count", entries.size());
        data.put("cap_data", entries);
        CompoundTag dimensions = new CompoundTag();
        dimensions.put(level.dimension().identifier().toString(), data);
        return new Caps(text.toString(), dimensions);
    }

    static CompoundTag structures(Player viewer, int radius) {
        ServerPlayer player = handle(viewer);
        ServerLevel level = player.level();
        var registry = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        int x = player.chunkPosition().x();
        int z = player.chunkPosition().z();
        ListTag starts = new ListTag();
        int remaining = 2048;
        // Nearest first. Only bounding boxes go on the wire, never structure template NBT.
        for (int r = 0; r <= radius && remaining > 0; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    if (!Bukkit.isOwnedByCurrentRegion(viewer.getWorld(), x + dx, z + dz)) continue;
                    LevelChunk chunk = level.getChunkSource().getChunkNow(x + dx, z + dz);
                    if (chunk == null) continue;
                    for (var start : chunk.getAllStarts().values()) {
                        if (start.getPieces().isEmpty() || start.getPieces().size() > remaining) continue;
                        var id = registry.getKey(start.getStructure());
                        if (id == null) continue;
                        CompoundTag structure = new CompoundTag();
                        structure.putString("id", id.toString());
                        structure.putBoolean("ExpandBox", "pillager_outpost".equals(id.getPath()));
                        ListTag children = new ListTag();
                        for (var piece : start.getPieces()) {
                            var box = piece.getBoundingBox();
                            CompoundTag child = new CompoundTag();
                            child.putIntArray("BB", new int[]{box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ()});
                            children.add(child);
                        }
                        remaining -= children.size();
                        structure.put("Children", children);
                        starts.add(structure);
                    }
                }
            }
        }
        CompoundTag data = new CompoundTag();
        data.put("Structures", starts);
        return data;
    }

    static CompoundTag inspect(Player viewer, BlockPos block, int entityId) {
        ServerPlayer player = handle(viewer);
        ServerLevel level = player.level();
        if (block != null) {
            if (!block.closerToCenterThan(player.position(), 16)
                || !Bukkit.isOwnedByCurrentRegion(viewer.getWorld(), block.getX() >> 4, block.getZ() >> 4)) return null;
            LevelChunk chunk = level.getChunkSource().getChunkNow(block.getX() >> 4, block.getZ() >> 4);
            if (chunk == null) return null;
            var tile = chunk.getBlockEntity(block, LevelChunk.EntityCreationType.CHECK);
            if (tile == null) return null;
            CompoundTag tag = tile.saveWithFullMetadata(level.registryAccess());
            tag.remove("PublicBukkitValues");
            return tag;
        }
        // Search the player's own vicinity. Never dereference a remote entity by numeric ID.
        for (var entity : level.getEntities(player, player.getBoundingBox().inflate(16), e -> e.getId() == entityId)) {
            if (entity instanceof ServerPlayer || !Bukkit.isOwnedByCurrentRegion(entity.getBukkitEntity())
                || entity.distanceToSqr(player) > 256 || !viewer.canSee(entity.getBukkitEntity())) continue;
            var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
            if (!entity.save(output)) return null;
            CompoundTag data = output.buildResult();
            data.remove("Passengers");
            data.remove("BukkitValues");
            return data;
        }
        return null;
    }
}
