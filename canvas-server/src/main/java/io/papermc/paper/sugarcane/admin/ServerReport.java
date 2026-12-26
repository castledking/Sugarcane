package io.papermc.paper.sugarcane.admin;

import ca.spottedleaf.common.time.TickData;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import io.canvasmc.canvas.GlobalConfiguration;
import io.canvasmc.canvas.simd.SIMDDetection;
import io.netty.channel.Channel;
import io.netty.channel.ChannelOutboundBuffer;
import io.papermc.paper.ServerBuildInfo;
import io.papermc.paper.sugarcane.compat.CompatReport;
import io.papermc.paper.sugarcane.LagShield;
import io.papermc.paper.sugarcane.ParallelChunks;
import io.papermc.paper.sugarcane.WorkerCompression;
import io.papermc.paper.sugarcane.sugartab.SugarTab;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;

/** Read-only numbers about the running server. Everything here is safe to ask for from any thread. */
final class ServerReport {
    /** Unsent data that a healthy connection clears within a tick or two. */
    private static final long SLOW_BYTES = 1L << 20;
    private static final double LOW_TPS = 0.9;
    private static final double BUSY = 0.85;

    private ServerReport() {
    }

    /** One region over the last 15 seconds. Width and depth are the blocks its sections cover. */
    record Region(ServerLevel world, int x, int z, double busy, double tps, double mspt, int chunks, int players,
                  int entities, int width, int depth) {
        String contents() {
            return count(this.players, "player") + ", " + count(this.entities, "entity") + ", " + count(this.chunks, "chunk");
        }

        String place() {
            return this.world.getWorld().getName() + " " + this.x + ", " + this.z;
        }
    }

    /** Busiest first. */
    static List<Region> regions(@Nullable ServerLevel only) {
        long now = System.nanoTime();
        List<Region> rows = new ArrayList<>();
        for (ServerLevel world : MinecraftServer.getServer().getAllLevels()) {
            if (only != null && only != world) continue;
            List<ThreadedRegion<TickRegions.TickRegionData, TickRegions.TickRegionSectionData>> found = new ArrayList<>();
            world.regioniser.computeForAllRegions(found::add);
            for (var region : found) {
                TickData.TickReportData report = region.getData().getRegionSchedulingHandle().getTickReport15s(now);
                ChunkPos center = region.getCenterChunk();
                LongArrayList sections = region.getOwnedSections();
                // A region can start or end while it is being read.
                if (report == null || center == null || sections.isEmpty()) continue;
                int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
                for (int i = 0; i < sections.size(); i++) {
                    int x = CoordinateUtils.getChunkX(sections.getLong(i));
                    int z = CoordinateUtils.getChunkZ(sections.getLong(i));
                    minX = Math.min(minX, x);
                    maxX = Math.max(maxX, x);
                    minZ = Math.min(minZ, z);
                    maxZ = Math.max(maxZ, z);
                }
                int blocks = 16 << world.regioniser.getSectionShift();
                TickRegions.RegionStats stats = region.getData().getRegionStats();
                rows.add(new Region(world, (center.x() << 4) | 7, (center.z() << 4) | 7, report.utilisation(),
                    report.tpsData().segmentAll().average(), report.timePerTickData().segmentAll().average() / 1.0E6,
                    stats.getChunkCount(), stats.getPlayerCount(), stats.getEntityCount(),
                    (maxX - minX + 1) * blocks, (maxZ - minZ + 1) * blocks));
            }
        }
        rows.sort(Comparator.comparingDouble(Region::busy).reversed());
        return rows;
    }

    /** Data waiting to leave for one player, measured now. With {@code held}, the lag shield sends the player less. */
    record Link(String player, int ping, long unsent, boolean full, boolean held, long waitMillis, long leftOut) {
        boolean slow() {
            return this.held || this.unsent >= SLOW_BYTES;
        }

        String waiting() {
            return bytes(this.unsent) + (this.held ? " or " + this.waitMillis + " ms" : "");
        }
    }

    /** Most unsent data first. */
    static List<Link> links() {
        List<Link> rows = new ArrayList<>();
        for (ServerPlayer player : MinecraftServer.getServer().getPlayerList().getPlayers()) {
            if (player.connection == null) continue;
            Channel channel = player.connection.connection.channel;
            ChannelOutboundBuffer waiting = channel == null ? null : channel.unsafe().outboundBuffer();
            // The buffer is gone once a connection closes.
            if (waiting == null) continue;
            rows.add(new Link(player.getScoreboardName(), player.connection.latency(), waiting.totalPendingWriteBytes(), !channel.isWritable(),
                player.connection.lagShield.pace() > 1, player.connection.lagShield.waitMillis(), player.connection.lagShield.updatesLeftOut()));
        }
        rows.sort(Comparator.comparingLong(Link::unsent).reversed());
        return rows;
    }

    /** What the lag shield and the workers that compress chunks did since the server started. */
    static List<String> network() {
        Map<String, Long> shield = LagShield.counts(), chunks = WorkerCompression.counts(), filled = ParallelChunks.counts();
        List<String> lines = new ArrayList<>();
        lines.add("Lag shield: " + (GlobalConfiguration.getInstance().networking.lagShield ? "on" : "off") + ", holding back "
            + count(links().stream().filter(Link::held).count(), "player") + " now");
        lines.add("Left out so far: " + count(shield.get("updates left out"), "entity update") + ", made up for by " + shield.get("catch-ups")
            + ". Sounds and particles: " + shield.get("effects left out") + ". Ticks without room for more chunks: " + shield.get("ticks chunks waited"));
        lines.add("Large packets: " + chunks.get("compressed by workers") + " compressed by workers, " + chunks.get("compressed by network threads")
            + " by network threads, " + chunks.get("compressed before") + " times a copy was enough. " + bytes(WorkerCompression.waitingBytes()) + " waiting");
        long sugarTab = MinecraftServer.getServer().getPlayerList().getPlayers().stream()
            .filter(player -> player.connection != null && player.connection.sugarcane$sugarTab != null && player.connection.sugarcane$sugarTab.isOn()).count();
        lines.add("Chunks filled with blocks and light: " + filled.get("filled by regions") + " by regions, " + filled.get("filled by workers") + " by workers");
        lines.add("SugarTab: " + count(sugarTab, "player") + ". Requests: " + String.join(", ", SugarTab.counts().entrySet().stream().map(row -> row.getValue() + " " + row.getKey()).toList()));
        return lines;
    }

    static List<String> status(List<Region> regions) {
        ServerBuildInfo build = ServerBuildInfo.buildInfo();
        TickData.TickReportData global = RegionizedServer.getGlobalTickData().getTickReport15s(System.nanoTime());
        int threads = TickRegions.getScheduler().getTotalThreadCount();
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        List<String> lines = new ArrayList<>();
        lines.add(build.brandName() + " " + build.asString(ServerBuildInfo.StringRepresentation.VERSION_SIMPLE)
            + ", Java " + Runtime.version().feature());
        lines.add("Running for " + time(Duration.ofMillis(ManagementFactory.getRuntimeMXBean().getUptime())));
        lines.add("Players: " + Bukkit.getOnlinePlayers().size() + ", worlds: " + Bukkit.getWorlds().size()
            + ", regions: " + regions.size());
        lines.add("Tick threads: " + threads + ", " + percent(busy(regions, global) / threads) + " busy");
        if (global != null) {
            lines.add(String.format(Locale.ROOT, "Global tick: %.1f TPS, %.2f ms", global.tpsData().segmentAll().average(),
                global.timePerTickData().segmentAll().average() / 1.0E6));
        }
        lines.add(String.format(Locale.ROOT, "Memory: %.1f of %.1f GB in use", heap.getUsed() / 1.0E9, heap.getMax() / 1.0E9));
        lines.add("Through the compatibility layer: " + count(helped().size(), "plugin"));
        return lines;
    }

    private static double busy(List<Region> regions, TickData.@Nullable TickReportData global) {
        double total = global == null ? 0 : global.utilisation();
        for (Region region : regions) total += region.busy();
        return total;
    }

    /** Plugins that were not written for region threading and run through the compatibility layer. */
    static List<String> helped() {
        List<String> rows = new ArrayList<>();
        for (Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            String mode = CompatReport.mode(plugin);
            if (mode != null) rows.add(plugin.getPluginMeta().getDisplayName() + " (" + mode + ")");
        }
        return rows;
    }

    enum Level { PROBLEM, NOTE }

    record Finding(Level level, String text) {
    }

    /**
     * What is worth looking at right now. Reports are meant to be shared, so they carry no coordinates or player names.
     */
    static List<Finding> findings(List<Region> regions, boolean share) {
        List<Finding> found = new ArrayList<>();
        double rate = TickRegionScheduler.getTickRate();
        for (Region region : regions) {
            if (region.tps() >= rate * LOW_TPS) continue;
            found.add(new Finding(Level.PROBLEM, String.format(Locale.ROOT,
                "A region%s runs at %.1f TPS (%.1f ms per tick) with %s. It is one connected area, "
                    + "so more threads will not speed it up.",
                share ? "" : " at " + region.place(), region.tps(), region.mspt(), region.contents())));
        }
        int threads = TickRegions.getScheduler().getTotalThreadCount();
        double busy = busy(regions, RegionizedServer.getGlobalTickData().getTickReport15s(System.nanoTime())) / threads;
        if (busy >= BUSY) {
            int cores = Runtime.getRuntime().availableProcessors();
            found.add(new Finding(Level.PROBLEM, "The " + threads + " tick threads are " + percent(busy) + " busy. "
                + (threads < cores ? "Raise threaded-regions.threads in paper-global.yml if the machine has cores to spare."
                : "Every core is already in use, so less work or a faster machine is needed.")));
        }
        double kept = keptMemory();
        if (kept >= BUSY) {
            found.add(new Finding(Level.PROBLEM, percent(kept) + " of the memory is still in use right after cleaning up. Give the server more memory or look for a leak."));
        }
        if (!share) {
            for (Link link : links()) {
                if (link.slow()) found.add(new Finding(Level.PROBLEM, link.player() + "'s connection is behind by " + link.waiting() + "."));
            }
        }
        for (Map.Entry<String, String> plugin : CompatReport.notLoaded().entrySet()) {
            found.add(new Finding(Level.PROBLEM, plugin.getKey() + " was not loaded: " + plugin.getValue() + "."));
        }
        for (Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            if (!plugin.isEnabled()) {
                found.add(new Finding(Level.PROBLEM, plugin.getName() + " is loaded but switched off. The log has the reason."));
            }
        }
        for (CompatReport.Refusal refusal : CompatReport.refusals()) {
            found.add(new Finding(Level.PROBLEM, refusal.plugin() + " was refused " + count(refusal.count(), "time")
                + " (" + refusal.operation() + "): " + refusal.reason()));
        }
        if (CompatReport.untracked() > 0) {
            found.add(new Finding(Level.NOTE, CompatReport.untracked() + " more refusals did not fit in this list."));
        }
        GlobalConfiguration.RegionScheduler.GuardSeverity guard = GlobalConfiguration.getInstance().regionScheduler.guardSeverity;
        if (guard != GlobalConfiguration.RegionScheduler.GuardSeverity.THROW) {
            found.add(new Finding(Level.NOTE, "region-scheduler.guard-severity is " + guard + ", so plugins that touch another region's data are not stopped."));
        }
        if (!SIMDDetection.isEnabled) {
            found.add(new Finding(Level.NOTE, "Faster map drawing is off. Add --add-modules=jdk.incubator.vector before -jar in the start command to turn it on."));
        }
        return found;
    }

    /** The share of memory still used after the last collection, or 0 when the collector does not say. */
    private static double keptMemory() {
        long used = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() != MemoryType.HEAP || pool.getCollectionUsage() == null) continue;
            used += pool.getCollectionUsage().getUsed();
        }
        long max = Runtime.getRuntime().maxMemory();
        return max == Long.MAX_VALUE ? 0 : (double) used / max;
    }

    /** The text file behind {@code /sugarcane doctor export}. */
    static String share() {
        List<Region> regions = regions(null);
        StringBuilder text = new StringBuilder("Sugarcane report\n\n");
        for (String line : status(regions)) text.append(line).append('\n');
        text.append("Machine: ").append(Runtime.getRuntime().availableProcessors()).append(" processors, ")
            .append(System.getProperty("os.name")).append(' ').append(System.getProperty("os.arch"))
            .append(", Java ").append(Runtime.version()).append(" from ").append(System.getProperty("java.vendor")).append('\n');
        text.append("\nWorth a look\n");
        List<Finding> findings = findings(regions, true);
        for (Finding finding : findings) text.append(finding.level() == Level.PROBLEM ? "! " : "- ").append(finding.text()).append('\n');
        if (findings.isEmpty()) text.append("Nothing found.\n");
        text.append("\nBusiest regions (last 15 seconds)\n");
        for (Region region : regions.subList(0, Math.min(10, regions.size()))) {
            text.append(String.format(Locale.ROOT, "%s: %s busy, %.1f TPS, %.2f ms, %s, %d x %d blocks%n",
                region.world().dimension().identifier(), percent(region.busy()), region.tps(), region.mspt(), region.contents(),
                region.width(), region.depth()));
        }
        text.append("\nNetwork since the start\n");
        for (String line : network()) text.append(line).append('\n');
        text.append("\nPlugins running through the compatibility layer\n");
        for (String plugin : helped()) text.append(plugin).append('\n');
        text.append("\nAll plugins\n");
        for (Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            text.append(plugin.getPluginMeta().getDisplayName()).append(plugin.isEnabled() ? "" : " (off)").append('\n');
        }
        return text.toString();
    }

    static String count(long count, String one) {
        return count + " " + (count == 1 ? one : one.endsWith("y") ? one.substring(0, one.length() - 1) + "ies" : one + "s");
    }

    static String percent(double share) {
        return String.format(Locale.ROOT, "%.0f%%", share * 100);
    }

    static String bytes(long bytes) {
        return bytes < 1000 ? bytes + " B" : bytes < 1_000_000 ? bytes / 1000 + " KB"
            : String.format(Locale.ROOT, "%.1f MB", bytes / 1.0E6);
    }

    static String time(Duration time) {
        if (time.toDays() > 0) return time.toDays() + "d " + time.toHoursPart() + "h";
        return time.toHours() > 0 ? time.toHours() + "h " + time.toMinutesPart() + "m" : time.toMinutes() + "m " + time.toSecondsPart() + "s";
    }
}
