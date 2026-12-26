package lab;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.EntityEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** Villagers, items and a minecart that move, dress, swap hands and make noise in front of three viewers. */
public final class ShieldProbe extends JavaPlugin {
    private static final int CROWD = 100, ITEMS = 6;
    private static final Material[] HELMETS = {Material.IRON_HELMET, Material.GOLDEN_HELMET, Material.DIAMOND_HELMET, Material.LEATHER_HELMET};
    private static final Material[] HANDS = {Material.STICK, Material.BOW, Material.APPLE, Material.BONE, Material.CLOCK};
    private static final Material[] DROPS = {Material.BRICK, Material.COAL, Material.FLINT, Material.PAPER, Material.SUGAR, Material.WHEAT};
    private final List<Villager> crowd = new ArrayList<>();
    private final List<Item> items = new ArrayList<>();
    private Minecart cart;
    private int tick;

    private static List<Player> viewers() {
        return List.of(Bukkit.getPlayerExact("FieldTest"), Bukkit.getPlayerExact("RidgeTest"), Bukkit.getPlayerExact("Sched1"));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Player owner = Bukkit.getPlayerExact("RidgeTest"); // everything is next to this player
        switch (args[0]) {
            case "start" -> owner.getScheduler().run(this, task -> this.start(owner.getLocation()), null);
            case "act" -> {
                int until = this.tick + Integer.parseInt(args[1]);
                owner.getScheduler().runAtFixedRate(this, task -> {
                    if (this.tick < until) {
                        this.act(++this.tick);
                    } else {
                        task.cancel();
                        this.crowd.forEach(villager -> villager.setVelocity(new Vector()));
                    }
                }, null, 1, 1);
            }
            case "truth" -> owner.getScheduler().run(this, task -> this.truth(), null);
            case "clock" -> owner.getScheduler().runAtFixedRate(this, task -> Bukkit.getOnlinePlayers().forEach(ShieldProbe::clock), null, 1, 5);
            case "pace" -> viewers().forEach(viewer -> System.out.println("SHIELD pace " + viewer.getName() + " " + pace(viewer)));
            default -> throw new IllegalArgumentException(args[0]);
        }
        return true;
    }

    private void start(Location at) {
        for (int i = 0; i < CROWD; i++) {
            Location place = at.clone().add(-13.5 + i % 10 * 3, 0, 3 + i / 10 * 2.5); // some of them right next to the viewers
            this.crowd.add(at.getWorld().spawn(place, Villager.class, villager -> {
                villager.setAware(false);
                villager.setSilent(true);
                villager.setPersistent(false);
                villager.setCollidable(false);
                villager.setInvulnerable(true);
                villager.setCanPickupItems(false);
                villager.setAdult();
                villager.setBreed(false);
                villager.getEquipment().clear();
            }));
        }
        for (int i = 0; i < ITEMS; i++) {
            Item item = at.getWorld().dropItem(at.clone().add(-8 + i * 3, 1, 14), new ItemStack(DROPS[i]));
            item.setCanPlayerPickup(false);
            item.setCanMobPickup(false);
            item.setPersistent(false);
            this.items.add(item);
        }
        this.cart = at.getWorld().spawn(at.clone().add(12, 0, 12), Minecart.class, cart -> cart.setPersistent(false));
        System.out.println("SHIELD targets " + this.all().stream().map(entity -> String.valueOf(entity.getEntityId())).toList());
    }

    private List<Entity> all() {
        List<Entity> all = new ArrayList<>(this.crowd);
        all.addAll(this.items);
        all.add(this.cart);
        return all;
    }

    private void act(int tick) {
        for (int i = 0; i < CROWD; i++) {
            Villager villager = this.crowd.get(i);
            double turn = tick * .15 + i;
            villager.setVelocity(new Vector(Math.cos(turn) * .15, (tick + i) % 30 == 0 ? .3 : -.08, Math.sin(turn) * .15));
            if ((tick + i) % 7 == 0) villager.setRotation((tick * 31 + i * 17) % 360 - 180, (tick + i) % 60 - 30);
            EntityEquipment wears = villager.getEquipment();
            if ((tick + i) % 20 == 0) wears.setHelmet(new ItemStack(HELMETS[(tick / 20 + i) % HELMETS.length]));
            // The server tells viewers to swap the two items they know of, which are wrong if they missed the change before
            if ((tick + i) % 40 == 5) {
                wears.setItemInMainHand(new ItemStack(HANDS[(tick / 40 + i) % HANDS.length]));
            } else if ((tick + i) % 40 == 6 || (tick + i) % 40 == 30) {
                ItemStack main = wears.getItemInMainHand(), off = wears.getItemInOffHand();
                wears.setItemInMainHand(off);
                wears.setItemInOffHand(main);
            }
            if ((tick + i) % 10 == 0) villager.swingMainHand();
            if ((tick + i) % 50 == 25) villager.playEffect(EntityEffect.VILLAGER_HAPPY);
            if ((tick + i) % 50 == 0) villager.setGlowing(!villager.isGlowing());
        }
        for (int i = 0; i < ITEMS; i++) {
            if ((tick + i * 7) % 40 == 0) this.items.get(i).setVelocity(new Vector((i % 2 - .5) * .3, .35, tick % 80 < 40 ? .1 : -.1));
        }
        if (tick % 50 == 10) this.cart.addPassenger(this.crowd.getFirst());
        if (tick % 50 == 35) this.cart.eject();

        Player viewer = viewers().get(1);
        Location far = this.crowd.getLast().getLocation();
        for (int i = 0; i < 3; i++) {
            far.getWorld().playSound(far, Sound.BLOCK_ANVIL_LAND, SoundCategory.BLOCKS, 4, 1);
            far.getWorld().spawnParticle(Particle.DUST, far, 5, 1, 1, 1, 0, new Particle.DustOptions(Color.RED, 1));
        }
        if (tick % 20 == 0) {
            far.getWorld().playSound(far, Sound.MUSIC_DISC_CAT, SoundCategory.RECORDS, 4, 1);
            for (Player each : viewers()) each.getInventory().setItem(tick / 20 % 9, new ItemStack(DROPS[tick / 20 % DROPS.length], 1 + tick / 20 % 60));
        }
        if (tick % 5 == 0) {
            viewer.getWorld().getBlockAt(viewer.getLocation().getBlockX() + tick / 5 % 7, -61, viewer.getLocation().getBlockZ() + 1)
                .setType(tick / 5 % 14 < 7 ? Material.STONE : Material.DIRT, false);
        }
    }

    private static void clock(Player viewer) {
        viewer.sendMessage("SHIELD clock " + System.currentTimeMillis() + " end");
    }

    /** Where everything is and what it wears. */
    private void truth() {
        System.out.println("SHIELD truth {" + this.all().stream().map(entity -> {
            Location at = entity.getLocation();
            List<Integer> wears = entity instanceof Villager villager ? List.of(id(villager.getEquipment().getItemInMainHand()),
                id(villager.getEquipment().getItemInOffHand()), id(villager.getEquipment().getHelmet())) : List.of();
            return String.format(Locale.ROOT, "\"%d\":[%f,%f,%f,%s]", entity.getEntityId(), at.getX(), at.getY(), at.getZ(), wears);
        }).collect(Collectors.joining(",")) + "}");
    }

    private static int id(ItemStack item) {
        try {
            Object handle = Class.forName(Bukkit.getServer().getClass().getPackageName() + ".inventory.CraftItemStack")
                .getMethod("asNMSCopy", ItemStack.class).invoke(null, item);
            Object registry = Class.forName("net.minecraft.core.registries.BuiltInRegistries", true, handle.getClass().getClassLoader()).getField("ITEM").get(null);
            return (Integer) registry.getClass().getMethod("getId", Object.class).invoke(registry, handle.getClass().getMethod("getItem").invoke(handle));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int pace(Player player) {
        try {
            Object handle = player.getClass().getMethod("getHandle").invoke(player);
            Object listener = handle.getClass().getField("connection").get(handle);
            Object shield = listener.getClass().getField("lagShield").get(listener);
            return (Integer) shield.getClass().getMethod("pace").invoke(shield);
        } catch (NoSuchFieldException e) {
            return 0;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
