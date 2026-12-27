package cn.mcpl.client.screen;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;

/** 从真实客户端截图检查装机清单正文的对比度，包含游戏渲染对文字颜色的影响。 */
public final class EquipmentContrastChecks {
    private EquipmentContrastChecks() {}

    /**
     * 用 Java 21 直接运行此源文件，参数为截图目录。使用默认资源、界面缩放 2、居中窗口且鼠标移出清单。
     * 乙烯装机清单先装一台电解分离器，截取 partial.png，再补齐所有材料并截取 final.png。
     */
    public static void main(String[] args) throws IOException {
        Path directory = Path.of(args[0]);
        check(directory.resolve("partial.png"), 5);
        check(directory.resolve("final.png"), 4);
    }

    private static void check(Path file, int expectedColors) throws IOException {
        var image = ImageIO.read(file.toFile());
        var pixels = new HashMap<Integer, Integer>();
        // 只统计两排按钮之间的正文。出现最多的颜色是背景，忽略零星边缘像素。
        int left = image.getWidth() / 2 - 266;
        int top = image.getHeight() / 2 - 190;
        for (int y = top + 82; y < top + 320; y++) {
            for (int x = left + 22; x < left + 510; x++) {
                pixels.merge(image.getRGB(x, y), 1, Integer::sum);
            }
        }
        int background = pixels.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow().getKey();
        pixels.remove(background);
        pixels.values().removeIf(count -> count < 100);
        // 完成后缺件红色消失，其他文字仍须可见，避免空白截图误通过。
        if (pixels.size() < expectedColors) throw new AssertionError("Missing checklist text in " + file);
        double base = luminance(background);
        for (int color : pixels.keySet()) {
            double ink = luminance(color);
            double ratio = (Math.max(base, ink) + 0.05) / (Math.min(base, ink) + 0.05);
            System.out.printf("%s #%06X %.2f:1%n", file.getFileName(), color & 0xffffff, ratio);
            if (ratio < 4.5) throw new AssertionError("Low contrast in " + file);
        }
    }

    private static double luminance(int rgb) {
        return 0.2126 * linear(rgb >> 16) + 0.7152 * linear(rgb >> 8) + 0.0722 * linear(rgb);
    }

    private static double linear(int channel) {
        double value = (channel & 255) / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }
}
