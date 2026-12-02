package cn.mcpl.client;

import cn.mcpl.game.GraphDefinition.Node;
import java.util.function.BiPredicate;

final class GraphRecipeBrowser {
    private static BiPredicate<LineScreen, Node> browser;

    private GraphRecipeBrowser() {}

    static void set(BiPredicate<LineScreen, Node> current) { browser = current; }
    static boolean open(LineScreen screen, Node node) { return browser != null && browser.test(screen, node); }
}
