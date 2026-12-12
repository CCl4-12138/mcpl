package cn.mcpl;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.regex.Pattern;

/** 用当前 JDK 的 jdeps 检查主代码字节码，覆盖全限定名、内部类和方法签名中的依赖。 */
public final class ArchitectureChecks {
    private static final Pattern EDGE = Pattern.compile("\\s*(cn\\.mcpl\\.\\S+)\\s+->\\s+(\\S+).*");

    private ArchitectureChecks() {}

    public static void main(String[] args) throws Exception {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path tool = Files.exists(bin.resolve("jdeps.exe")) ? bin.resolve("jdeps.exe") : bin.resolve("jdeps");
        // 保留同一输出目录内的引用。外部依赖无需加载，检查只使用类名。
        var process = new ProcessBuilder(tool.toString(), "-verbose:class", "-filter:none", args[0])
              .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        var violations = new ArrayList<String>();
        int edges = 0;
        try (var reader = process.inputReader()) {
            for (String line; (line = reader.readLine()) != null;) {
                var match = EDGE.matcher(line);
                if (!match.matches()) continue;
                edges++;
                String from = match.group(1);
                String to = match.group(2);
                if (forbidden(from, to)) violations.add(from + " -> " + to);
            }
        }
        if (process.waitFor() != 0 || edges == 0) throw new IllegalStateException("jdeps 未能解析主代码依赖");
        if (!violations.isEmpty()) throw new AssertionError(String.join("\n", violations));
        System.out.println("MCPL checked " + edges + " dependencies");
    }

    private static boolean forbidden(String from, String to) {
        if (from.startsWith("cn.mcpl.core.")) return !to.startsWith("java.") && !to.startsWith("cn.mcpl.core.");
        if (!from.startsWith("cn.mcpl.client.") && to.contains(".client.")) return true;
        if (from.startsWith("cn.mcpl.graph.") && to.startsWith("cn.mcpl.storage.")) return true;
        return from.startsWith("cn.mcpl.network.") && to.startsWith("cn.mcpl.line.");
    }
}
