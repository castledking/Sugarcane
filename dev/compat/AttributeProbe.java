package lab;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.Arrays;
import java.util.StringJoiner;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Changes attributes of one entity for the attribute check, and prints what they really are. */
public final class AttributeProbe extends JavaPlugin {
    private LivingEntity villager;

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Player viewer = Bukkit.getPlayerExact("FieldTest");
        if (args[0].equals("villager")) {
            viewer.getScheduler().run(this, task -> {
                Location at = viewer.getLocation().add(3, 0, 3);
                this.villager = at.getWorld().spawn(at, Villager.class, spawned -> spawned.setAI(false));
            }, null);
            return true;
        }
        LivingEntity target = args[1].equals("villager") ? this.villager : Bukkit.getPlayerExact(args[1]);
        target.getScheduler().run(this, task -> this.act(args[0], target, viewer), null);
        return true;
    }

    private void act(String action, LivingEntity target, Player viewer) {
        EntityEquipment worn = target.getEquipment();
        AttributeInstance speed = target.getAttribute(Attribute.MOVEMENT_SPEED);
        switch (action) {
            case "wear" -> {
                if (target instanceof Player player) player.setGameMode(GameMode.SURVIVAL);
                worn.setArmorContents(new ItemStack[] {ItemStack.of(Material.DIAMOND_BOOTS), ItemStack.of(Material.DIAMOND_LEGGINGS),
                    ItemStack.of(Material.DIAMOND_CHESTPLATE), ItemStack.of(Material.DIAMOND_HELMET)});
            }
            case "hits" -> {
                int[] left = {10};
                target.getScheduler().runAtFixedRate(this, (ScheduledTask task) -> {
                    this.hit(target);
                    if (--left[0] == 0) task.cancel();
                }, null, 1, 2);
            }
            case "break" -> { // One more hit and the helmet is gone
                ItemStack helmet = ItemStack.of(Material.DIAMOND_HELMET);
                helmet.editMeta(Damageable.class, meta -> meta.setDamage(Material.DIAMOND_HELMET.getMaxDurability() - 1));
                worn.setHelmet(helmet);
                target.getScheduler().runDelayed(this, task -> this.hit(target), null, 5);
            }
            case "strip" -> worn.setChestplate(null);
            case "faster" -> target.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 1200, 1));
            case "slower" -> target.removePotionEffect(PotionEffectType.SPEED);
            case "undo" -> { // Changed and changed back before anyone was told
                speed.setBaseValue(speed.getBaseValue() + .25);
                speed.setBaseValue(speed.getBaseValue() - .25);
            }
            case "undo_seen" -> { // The viewer starts to see the entity in between, so it was told the short-lived value
                double before = speed.getBaseValue();
                viewer.hideEntity(this, target);
                speed.setBaseValue(before + .25);
                viewer.showEntity(this, target);
                speed.setBaseValue(before);
            }
            case "truth" -> System.out.println("ATTRIBUTES " + truth(target));
            default -> throw new IllegalArgumentException(action);
        }
    }

    private void hit(LivingEntity target) {
        target.setNoDamageTicks(0);
        target.setHealth(20);
        target.damage(4, DamageSource.builder(DamageType.MOB_ATTACK).build());
    }

    /** The number that packets use for an attribute. The API does not have it. */
    private static int number(Attribute attribute) {
        try {
            Object registry = Class.forName("net.minecraft.core.registries.BuiltInRegistries").getField("ATTRIBUTE").get(null);
            Object holder = Class.forName("org.bukkit.craftbukkit.attribute.CraftAttribute").getMethod("bukkitToMinecraftHolder", Attribute.class).invoke(null, attribute);
            Object value = Class.forName("net.minecraft.core.Holder").getMethod("value").invoke(holder);
            return (int) Class.forName("net.minecraft.core.IdMap").getMethod("getId", Object.class).invoke(registry, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String truth(LivingEntity target) {
        StringJoiner all = new StringJoiner(",", "{", "}");
        for (Attribute attribute : Registry.ATTRIBUTE) {
            AttributeInstance instance = target.getAttribute(attribute);
            if (instance != null) {
                StringJoiner modifiers = new StringJoiner(",", "{", "}");
                for (AttributeModifier modifier : instance.getModifiers()) {
                    modifiers.add("\"" + modifier.getKey() + "\":[" + modifier.getAmount() + "," + modifier.getOperation().ordinal() + "]");
                }
                all.add("\"" + number(attribute) + "\":[" + instance.getBaseValue() + "," + modifiers + "]");
            }
        }
        int wear = Arrays.stream(target.getEquipment().getArmorContents()).filter(item -> item != null && item.getItemMeta() instanceof Damageable)
            .mapToInt(item -> ((Damageable) item.getItemMeta()).getDamage()).sum();
        return "{\"id\":" + target.getEntityId() + ",\"wear\":" + wear + ",\"attributes\":" + all + "}";
    }
}
