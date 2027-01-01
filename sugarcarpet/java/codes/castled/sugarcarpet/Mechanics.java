package codes.castled.sugarcarpet;

import codes.castled.sugarcarpet.core.Counter;
import codes.castled.sugarcarpet.core.Rules;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Tag;
import org.bukkit.craftbukkit.inventory.CraftInventory;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.HopperInventorySearchEvent;
import org.bukkit.event.player.PlayerExpCooldownChangeEvent;

final class Mechanics implements Listener {
    final Map<String, Counter> counters = new TreeMap<>();
    private final Rules rules;
    private final Listener hopperEvents = new Listener() {};
    private boolean watchingHoppers;

    Mechanics(Rules rules) {
        this.rules = rules;
        for (DyeColor color : DyeColor.values()) counters.put(color.name().toLowerCase(java.util.Locale.ROOT), new Counter());
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void explode(EntityExplodeEvent event) {
        if (rules.enabled("explosionNoBlockDamage")) event.blockList().clear();
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void explode(BlockExplodeEvent event) {
        if (rules.enabled("explosionNoBlockDamage")) event.blockList().clear();
    }

    @EventHandler
    public void cooldown(PlayerExpCooldownChangeEvent event) {
        if (rules.enabled("xpNoCooldown") && event.getReason() == PlayerExpCooldownChangeEvent.ChangeReason.PICKUP_ORB) {
            event.setNewCooldown(0);
        }
    }

    // Avoid enabling Paper's hopper search event on busy farms when counters are off.
    void updateHoppers(SugarCarpet plugin) {
        boolean enabled = rules.enabled("hopperCounters");
        if (enabled == watchingHoppers) return;
        if (enabled) {
            Bukkit.getPluginManager().registerEvent(HopperInventorySearchEvent.class, hopperEvents, EventPriority.HIGH,
                (listener, event) -> hopper((HopperInventorySearchEvent) event), plugin);
        } else {
            HopperInventorySearchEvent.getHandlerList().unregister(hopperEvents);
        }
        watchingHoppers = enabled;
    }

    private void hopper(HopperInventorySearchEvent event) {
        if (!rules.enabled("hopperCounters") || event.getInventory() != null
            || event.getContainerType() != HopperInventorySearchEvent.ContainerType.DESTINATION) return;
        var target = event.getSearchBlock();
        if (!Bukkit.isOwnedByCurrentRegion(target) || !target.getWorld().isChunkLoaded(target.getX() >> 4, target.getZ() >> 4)) return;
        var material = target.getType();
        if (!Tag.WOOL.isTagged(material)) return;
        Counter counter = counters.get(material.getKey().getKey().replace("_wool", ""));
        if (counter == null) return;
        // A new sink per search. Paper still performs and can veto the actual move.
        // Never count at search time, when a protection plugin could still cancel.
        event.setInventory(new CraftInventory(new SimpleContainer(1) {
            @Override
            public void setItem(int slot, ItemStack stack) {
                if (!stack.isEmpty()) {
                    counter.record(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), System.nanoTime());
                }
            }
        }));
    }
}
