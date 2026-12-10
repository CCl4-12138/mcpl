package cn.mcpl.client.integration;

import cn.mcpl.client.screen.LineScreen;
import cn.mcpl.graph.GraphDefinition.Node;
import java.util.function.BiPredicate;

public final class GraphRecipeBrowser {
    private static BiPredicate<LineScreen, Node> browser;

    private GraphRecipeBrowser() {}

    static void set(BiPredicate<LineScreen, Node> current) { browser = current; }
    public static boolean open(LineScreen screen, Node node) { return browser != null && browser.test(screen, node); }
}
