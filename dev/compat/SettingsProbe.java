package lab;

import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.SpawnCategory;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Disposable lab probe: an unmarked legacy plugin submitting global world
 * settings from its enable path and from an async callback. Never install
 * on a live server.
 */
public final class SettingsProbe extends JavaPlugin {
    private static void check(boolean ok, String failure) {
        if (!ok) throw new AssertionError("SETTINGS_FAILURE " + failure);
    }

    @Override
    public void onEnable() {
        // The harness runs this fixture inside a network-isolated sandbox.
        if (!Boolean.getBoolean("lab.settings")) {
            throw new IllegalStateException("Use only the disconnected fixture");
        }
        boolean restart = Boolean.getBoolean("lab.restart");
        World world = Bukkit.getWorlds().getFirst();

        // Invalid input is still answered synchronously, never deferred.
        check(!world.setGameRuleValue("sugarcane_no_such_rule", "true"), "unknown rule accepted");
        check(!world.setGameRuleValue(null, "true"), "null rule accepted");
        try {
            world.setSpawnLimit(null, 1);
            throw new AssertionError("SETTINGS_FAILURE null category accepted");
        } catch (IllegalArgumentException expected) {
            // validation ran on the caller thread
        }

        String rule = null;
        String flipped = null;
        for (String candidate : world.getGameRules()) {
            String lower = candidate.toLowerCase(java.util.Locale.ROOT);
            if (!lower.contains("respawn") && !lower.contains("keep") && !lower.contains("spawning")) continue;
            String current = world.getGameRuleValue(candidate);
            if ("true".equals(current) || "false".equals(current)) {
                rule = candidate;
                flipped = String.valueOf(!Boolean.parseBoolean(current));
                break;
            }
        }
        check(rule != null, "no boolean string rule found");
        final String stringRule = rule;
        final String expectedRuleValue = flipped;

        // Every call below would fail the global-tick check without the bridge.
        world.setPVP(restart);
        check(world.setGameRuleValue(stringRule, expectedRuleValue), "string rule not accepted");
        world.setSpawnLimit(SpawnCategory.MONSTER, restart ? 56 : 55);
        world.setTicksPerSpawns(SpawnCategory.MONSTER, restart ? 38 : 37);
        world.setHardcore(!restart);

        // An async callback has no region affiliation; its submission must
        // also land on the global tick and win over the enable-time value.
        Bukkit.getAsyncScheduler().runDelayed(this, task -> world.setPVP(!restart), 1, TimeUnit.SECONDS);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            check(world.getPVP() == !restart, "pvp=" + world.getPVP());
            check(expectedRuleValue.equals(world.getGameRuleValue(stringRule)),
                stringRule + "=" + world.getGameRuleValue(stringRule));
            check(world.getSpawnLimit(SpawnCategory.MONSTER) == (restart ? 56 : 55), "spawn limit");
            check(world.getTicksPerSpawns(SpawnCategory.MONSTER) == (restart ? 38 : 37), "ticks per spawns");
            check(world.isHardcore() == !restart, "hardcore=" + world.isHardcore());
            getLogger().info("SETTINGS_OK pvp=" + world.getPVP() + " " + stringRule + "=" + expectedRuleValue
                + " spawn=" + world.getSpawnLimit(SpawnCategory.MONSTER)
                + " ticks=" + world.getTicksPerSpawns(SpawnCategory.MONSTER)
                + " hardcore=" + world.isHardcore());
        }, 60);
    }
}
