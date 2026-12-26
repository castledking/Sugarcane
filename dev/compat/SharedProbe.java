package lab;

import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.translation.GlobalTranslator;
import net.kyori.adventure.translation.TranslationStore;
import org.bukkit.Bukkit;
import org.bukkit.EntityEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** Makes entities do everything that viewers are told about, and hooks one viewer's connection as packet plugins do. */
public final class SharedProbe extends JavaPlugin implements Listener {
    private static final int TICKS = 60;
    private final ConcurrentHashMap<String, Integer> packets = new ConcurrentHashMap<>();
    private volatile boolean blink;
    private Villager villager;
    private Minecart cart;

    @Override
    public void onEnable() {
        TranslationStore.StringBased<java.text.MessageFormat> texts = TranslationStore.messageFormat(Key.key("lab", "shared"));
        texts.register("lab.guard", Locale.ENGLISH, new java.text.MessageFormat("Guard"));
        texts.register("lab.guard", Locale.GERMAN, new java.text.MessageFormat("Wache"));
        GlobalTranslator.translator().addSource(texts);
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Player actor = Bukkit.getPlayerExact("Sched2");
        switch (args[0]) {
            case "hook" -> this.hook(Bukkit.getPlayerExact(args[1]));
            case "state" -> Bukkit.getOnlinePlayers().forEach(this::state);
            case "start" -> actor.getScheduler().run(this, task -> this.start(actor), null);
            case "act" -> {
                int[] tick = {0};
                actor.getScheduler().runAtFixedRate(this, task -> {
                    if (tick[0]++ == TICKS) task.cancel();
                    else this.act(actor, tick[0]);
                }, null, 1, 1);
            }
            default -> throw new IllegalArgumentException(args[0]);
        }
        return true;
    }

    private void start(Player actor) {
        Location at = actor.getLocation().add(2, 0, 2);
        this.villager = at.getWorld().spawn(at, Villager.class, spawned -> spawned.setAI(false));
        this.cart = at.getWorld().spawn(at.clone().add(0, 0, 2), Minecart.class);
        System.out.println("SHARED targets [" + actor.getEntityId() + "," + this.villager.getEntityId() + "," + this.cart.getEntityId() + "]");
    }

    private static List<Player> viewers() {
        return List.of(Bukkit.getPlayerExact("FieldTest"), Bukkit.getPlayerExact("RidgeTest"), Bukkit.getPlayerExact("Sched1"));
    }

    /** One tick. Everything here reaches all three viewers. */
    private void act(Player actor, int tick) {
        Location home = actor.getLocation();
        if (tick == 1 || tick == TICKS) mark(home, tick == 1 ? Material.GOLD_BLOCK : Material.DIAMOND_BLOCK);
        double turn = tick * .3;
        for (Entity entity : List.of(this.villager, this.cart)) {
            entity.setVelocity(new Vector(Math.cos(turn) * .1, tick % 9 == 0 ? .3 : 0, Math.sin(turn) * .1));
        }
        this.villager.setRotation(tick * 13, tick % 40);
        if (tick % 4 == 0) {
            hit(actor);
            hit(this.villager);
            this.villager.playHurtAnimation(tick);
            actor.playEffect(EntityEffect.TOTEM_RESURRECT);
        }
        switch (tick % 12) {
            case 1 -> this.villager.getEquipment().setHelmet(new ItemStack(tick % 24 == 1 ? Material.IRON_HELMET : Material.GOLDEN_HELMET));
            case 2 -> actor.getInventory().setItemInMainHand(named(tick));
            case 3 -> {
                this.villager.customName(Component.translatable("lab.guard").append(Component.text(" " + tick)));
                this.villager.setCustomNameVisible(true);
            }
            case 4 -> this.cart.addPassenger(this.villager);
            case 5 -> home.getWorld().playSound(this.cart, Sound.BLOCK_ANVIL_LAND, SoundCategory.BLOCKS, 1, 1);
            case 6 -> home.getWorld().playSound(home, Sound.BLOCK_BELL_USE, 1, 1);
            case 7 -> this.villager.setGlowing(!this.villager.isGlowing());
            case 8 -> this.cart.eject();
            case 9 -> {
                for (int i = 0; i < 4; i++) block(home, i, tick % 24 == 9 ? Material.STONE : Material.DIRT);
            }
            case 10 -> viewers().forEach(viewer -> viewer.hideEntity(this, this.villager));
            case 11 -> viewers().forEach(viewer -> viewer.showEntity(this, this.villager));
            case 0 -> { // The viewers lose and find the actor while its changes are being sent
                this.blink = true;
                actor.setVelocity(new Vector(.05, .2, 0));
            }
            default -> throw new AssertionError();
        }
        if (tick % 10 == 0) home.getWorld().dropItem(home, new ItemStack(Material.APPLE)).setPickupDelay(0);
    }

    @EventHandler
    public void velocity(PlayerVelocityEvent event) {
        if (this.blink && event.getPlayer().getName().equals("Sched2")) {
            this.blink = false;
            viewers().forEach(viewer -> viewer.hidePlayer(this, event.getPlayer()));
            viewers().forEach(viewer -> viewer.showPlayer(this, event.getPlayer()));
        }
    }

    private static ItemStack named(int tick) {
        ItemStack item = new ItemStack(tick % 24 == 2 ? Material.IRON_SWORD : Material.GOLDEN_SWORD);
        if (tick % 24 == 2) item.editMeta(meta -> meta.customName(Component.translatable("lab.guard")));
        return item;
    }

    private static void hit(LivingEntity target) {
        target.setNoDamageTicks(0);
        target.setHealth(20);
        target.damage(1, DamageSource.builder(DamageType.MOB_ATTACK).build());
    }

    private static void mark(Location home, Material material) {
        block(home, 5, material);
    }

    private static void block(Location home, int x, Material material) {
        home.getWorld().getBlockAt(4096 + x, -61, 0).setType(material, false);
    }

    private static Channel channel(Player player) {
        try {
            Object handle = player.getClass().getMethod("getHandle").invoke(player);
            Object listener = handle.getClass().getField("connection").get(handle);
            Object connection = listener.getClass().getField("connection").get(listener);
            return (Channel) connection.getClass().getField("channel").get(connection);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void hook(Player player) {
        Channel channel = channel(player);
        channel.eventLoop().execute(() -> channel.pipeline().addBefore("packet_handler", "shared_probe", new ChannelDuplexHandler() {
            @Override
            public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) throws Exception {
                SharedProbe.this.packets.merge(message.getClass().getSimpleName(), 1, Integer::sum);
                super.write(ctx, message, promise);
            }
        }));
    }

    /** Whether the server would write shared packets for this player, and what the hook saw. */
    private void state(Player player) {
        Channel channel = channel(player);
        channel.eventLoop().execute(() -> {
            try {
                ClassLoader server = Bukkit.getServer().getClass().getClassLoader();
                Object writer = Class.forName("io.papermc.paper.sugarcane.SharedPackets$Writer", true, server)
                    .getMethod("open", Channel.class, Consumer.class).invoke(null, channel, (Consumer<Object>) packet -> {
                    });
                System.out.println("SHARED writer " + player.getName() + " " + (writer != null));
            } catch (ReflectiveOperationException e) {
                System.out.println("SHARED writer " + player.getName() + " missing");
            }
            Collection<Integer> counts = this.packets.values();
            System.out.println("SHARED seen " + counts.stream().mapToInt(Integer::intValue).sum() + " " + this.packets.keySet());
        });
    }
}
