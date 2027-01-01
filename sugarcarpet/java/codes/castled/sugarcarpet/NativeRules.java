package codes.castled.sugarcarpet;

import codes.castled.sugarcarpet.core.Rules;
import java.lang.reflect.Method;

/** Optional Sugarcane hooks. Stock Paper and Folia use the same plugin jar. */
record NativeRules(Method configure) {
    static NativeRules find() {
        try {
            Class<?> hooks = Class.forName("io.papermc.paper.sugarcane.SugarCarpetHooks");
            return new NativeRules(hooks.getMethod("configure", int.class, boolean.class, boolean.class));
        } catch (ClassNotFoundException | NoSuchMethodException missing) {
            return new NativeRules(null);
        }
    }

    boolean supported() { return configure != null; }

    void apply(Rules rules) {
        if (!supported()) return;
        try {
            configure.invoke(null, Integer.parseInt(rules.get("pushLimit")), rules.enabled("tntDoNotUpdate"), rules.enabled("movableBlockEntities"));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Sugarcane rejected the mechanical rules", failure);
        }
    }
}
