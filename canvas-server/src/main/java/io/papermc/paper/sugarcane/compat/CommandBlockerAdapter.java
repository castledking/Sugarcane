package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandle;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.LoggerFactory;

/** Keep a blocked command cancelled even if its optional action cannot run on Folia. */
public final class CommandBlockerAdapter {
    static final String PIN = "b5bc554701f4a5ec4637b0ba24d9582d9f6acfa29472b3fa5c50c8789a5667bb";
    static final String LISTENER = "ecb/ajneb97/spigot/listeners/PlayerListener";
    private static final String ACTIONS = "ecb/ajneb97/spigot/utils/ActionsUtils";
    private static final String PLAYER = "Lorg/bukkit/entity/Player;";
    private static final String EVENT = "Lorg/bukkit/event/player/PlayerCommandPreprocessEvent;";
    private static final String REASON = "You can't see the version of the server!";
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<PluginMeta> WARNED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private CommandBlockerAdapter() {}

    static void review(PluginMeta meta, String fingerprint) {
        if (PIN.equals(fingerprint) && "EasyCommandBlocker".equals(meta.getName())
                && "1.20.1".equals(meta.getVersion()) && !meta.isFoliaSupported()) REVIEWED.add(meta);
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!(LISTENER + ".class").equals(path) || !REVIEWED.contains(meta)) return bytes;
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        int sites = 0;
        if (LISTENER.equals(node.name)) {
            for (var method : node.methods) {
                if (!method.name.equals("executeCommand") || !method.desc.equals("(" + EVENT + ")V")) continue;
                for (var instruction : method.instructions.toArray()) {
                    if (!(instruction instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKESTATIC
                            || !ACTIONS.equals(call.owner) || !"executeActions".equals(call.name)
                            || !("(Ljava/util/List;" + PLAYER + ")V").equals(call.desc)) continue;
                    // This site runs only after the plugin's bypass and cancellable CommandBlockedEvent checks.
                    method.instructions.insertBefore(call, new VarInsnNode(Opcodes.ALOAD, 1));
                    method.instructions.insertBefore(call, new LdcInsnNode(new Handle(Opcodes.H_INVOKESTATIC, ACTIONS,
                        "executeAction", "(Ljava/lang/String;" + PLAYER + ")V", false)));
                    call.owner = Type.getInternalName(CommandBlockerAdapter.class);
                    call.name = "blocked";
                    call.desc = "(Ljava/util/List;" + PLAYER + EVENT + "Ljava/lang/invoke/MethodHandle;)V";
                    sites++;
                }
            }
        }
        if (sites != 1) throw new IllegalStateException("Unexpected EasyCommandBlocker action sites");
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        LoggerFactory.getLogger("SugarcaneLegacy").info("Routing EasyCommandBlocker 1.20.1 stock kicks to player owners");
        return writer.toByteArray();
    }

    public static void blocked(List<String> actions, Player player, PlayerCommandPreprocessEvent event,
                               MethodHandle original) throws Throwable {
        // The original listener cancels after executing actions. A thrown action allowed the command to run.
        event.setCancelled(true);
        var session = LegacyCompat.callerSession();
        if (session == null || !session.live() || !REVIEWED.contains(session.plugin.getPluginMeta())
                || player != event.getPlayer() || !Bukkit.isOwnedByCurrentRegion(player)
                || !player.isConnected() || Bukkit.getPlayer(player.getUniqueId()) != player) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] EasyCommandBlocker action requires the original player owner");
        }
        for (String action : actions) {
            if (!action.startsWith("console_command:")) {
                original.invokeExact(action, player);
            } else if (stockKick(action)) {
                player.kick(Component.text(REASON), PlayerKickEvent.Cause.PLUGIN);
            } else if (WARNED.add(session.plugin.getPluginMeta())) {
                session.plugin.getLogger().warning("[SugarcaneLegacy] EasyCommandBlocker custom console_command actions "
                    + "are unsupported. The command remains blocked. Use a message or the bundled player kick.");
            }
        }
    }

    static boolean stockKick(String action) {
        return ("console_command: kick %player% " + REASON).equals(action);
    }
}
