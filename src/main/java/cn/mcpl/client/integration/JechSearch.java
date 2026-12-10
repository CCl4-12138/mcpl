package cn.mcpl.client.integration;

import java.lang.reflect.Method;
import net.neoforged.fml.ModList;

public final class JechSearch {
    private static Method matcher = findMatcher();

    private JechSearch() {}

    public static boolean contains(String title, String query) {
        var match = matcher;
        if (match == null) return false;
        try {
            return (boolean) match.invoke(null, title, query);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            matcher = null;
            return false;
        }
    }

    private static Method findMatcher() {
        if (!ModList.get().isLoaded("jecharacters")) return null;
        try {
            var type = Class.forName("me.towdium.jecharacters.utils.Match", false, JechSearch.class.getClassLoader());
            return type.getMethod("contains", String.class, CharSequence.class);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }
}
