package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.jar.JarFile;
import org.bukkit.Material;
import org.bukkit.inventory.ShapedRecipe;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.slf4j.LoggerFactory;

/** Two pre-conversion fixes. Preserve normal material validation for every other call site. */
public final class LegacyMaterials {
    private static final String TOME = "pl/teksusik/experiencetome/ExperienceTomeRecipe";
    private static final String BARS = "net/purpurbars/PurpurBarsPlugin";
    private static final String SHAPED = "org/bukkit/inventory/ShapedRecipe";
    private static final Map<PluginMeta, String> REVIEWED = Collections.synchronizedMap(new WeakHashMap<>());

    private LegacyMaterials() {}

    static void inspectBars(PluginMeta meta, JarFile file) {
        if (!"PurpurBars".equals(meta.getName()) || meta.getAPIVersion() != null) return;
        try {
            review(meta, LegacyProfiles.fingerprint(file));
        } catch (IOException | SecurityException ex) {
            LoggerFactory.getLogger("SugarcaneLegacy").warn("Cannot verify PurpurBars GUI material reads", ex);
        }
    }

    static void review(PluginMeta meta, String fingerprint) {
        if ("ExperienceTome".equals(meta.getName()) && !meta.isFoliaSupported()
                && "b080aa75c1264afe00df8b30ffe25e308de22351f73e30e2373001e44a7f21f9".equals(fingerprint)) {
            REVIEWED.put(meta, TOME);
        } else if ("PurpurBars".equals(meta.getName()) && meta.isFoliaSupported() && meta.getAPIVersion() == null
                && "49811db567565de6e64910b1f6f7412072d5597a4506eb470707dd227fe863d8".equals(fingerprint)) {
            REVIEWED.put(meta, BARS);
        }
    }

    // ExperienceTome 1.2.0 configures its nine slots as A-I and explicitly documents AIR for blanks.
    // Re-shaping retains existing assignments for all remaining symbols.
    public static ShapedRecipe ingredient(ShapedRecipe recipe, char key, Material material) {
        if (material != Material.AIR || key < 'A' || key > 'I') return recipe.setIngredient(key, material);
        String[] rows = recipe.getShape();
        int slot = key - 'A';
        if (rows.length != 3 || rows[slot / 3].length() != 3 || rows[slot / 3].charAt(slot % 3) != key) {
            throw new IllegalArgumentException("Unexpected ExperienceTome recipe slot " + key);
        }
        rows[slot / 3] = rows[slot / 3].replace(key, ' ');
        return recipe.shape(rows);
    }

    // PurpurBars 4.0.0 deliberately omits api-version but uses modern materials for these two buttons.
    public static final class Icons {
        private Icons() {}
        public static final Material NETHER_STAR = Material.NETHER_STAR;
        public static final Material GRAY_DYE = Material.GRAY_DYE;
        public static final Material BELL = Material.BELL;
    }

    static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!(TOME + ".class").equals(path) && !(BARS + ".class").equals(path)) return bytes;
        String target = REVIEWED.get(meta);
        if (target == null || !(target + ".class").equals(path)) return bytes;
        ClassReader reader = new ClassReader(bytes);
        if (!target.equals(reader.getClassName())) throw new IllegalStateException("Unexpected material reader class");
        ClassNode node = new ClassNode();
        reader.accept(node, 0);
        int changes = 0;
        for (var method : node.methods) {
            if (TOME.equals(target) && method.name.equals("toShapedRecipe") && method.desc.equals("()L" + SHAPED + ";")) {
                for (var insn : method.instructions) {
                    if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                            && call.owner.equals(SHAPED) && call.name.equals("setIngredient")
                            && call.desc.equals("(CLorg/bukkit/Material;)L" + SHAPED + ";")) {
                        call.setOpcode(Opcodes.INVOKESTATIC);
                        call.owner = Type.getInternalName(LegacyMaterials.class);
                        call.name = "ingredient";
                        call.desc = "(L" + SHAPED + ";" + call.desc.substring(1);
                        changes++;
                    }
                }
            } else if (BARS.equals(target) && method.desc.equals("(Ljava/util/UUID;)Lorg/bukkit/inventory/ItemStack;")
                    && (method.name.equals("rainbowToggleItem") || method.name.equals("alertSoundToggleItem"))) {
                for (var insn : method.instructions) {
                    if (insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC
                            && field.owner.equals("org/bukkit/Material") && field.desc.equals("Lorg/bukkit/Material;")
                            && (field.name.equals("GRAY_DYE") || field.name.equals("NETHER_STAR") || field.name.equals("BELL"))) {
                        field.owner = Type.getInternalName(Icons.class);
                        changes++;
                    }
                }
            }
        }
        if (changes != (TOME.equals(target) ? 1 : 4)) throw new IllegalStateException("Unexpected material use in " + path);
        ClassWriter writer = new ClassWriter(reader, 0);
        node.accept(writer);
        return writer.toByteArray();
    }
}
