package cn.mcpl.game;

import cn.mcpl.core.EnergyScheduler;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntConsumer;

final class LinePower {
    private record Job(EnergyScheduler.Request request, IntConsumer work) {}

    private final List<Job> jobs = new ArrayList<>();
    private final java.util.Set<Integer> limitedNodes = new java.util.HashSet<>();
    private int remainingWork = 65_536;

    int limit(int requested) { return Math.min(requested, remainingWork); }
    void used(int count) { remainingWork -= count; }

    void request(int node, int worker, long cost, int maximum, IntConsumer work) {
        if (maximum <= 0) return;
        if (cost == 0) work.accept(maximum);
        else jobs.add(new Job(new EnergyScheduler.Request((long) node << 32 | Integer.toUnsignedLong(worker), cost, maximum), work));
    }

    java.util.Set<Integer> limitedNodes() { return limitedNodes; }

    void apply(LineBlockEntity host, EnergyScheduler scheduler) {
        jobs.sort(Comparator.comparingLong(job -> job.request().id()));
        long cursor = scheduler.cursor(), waiting = scheduler.waiting();
        var requests = jobs.stream().map(Job::request).toList();
        int[] grants = scheduler.allocate(requests, host.battery.stored(), host.battery.capacity());
        int start = 0;
        while (start < jobs.size() && jobs.get(start).request().id() < cursor) start++;
        for (int offset = 0; offset < jobs.size(); offset++) {
            int i = (start + offset) % jobs.size();
            var job = jobs.get(i);
            if (grants[i] < job.request().maximum()) limitedNodes.add((int) (job.request().id() >>> 32));
            if (grants[i] != 0) job.work().accept(grants[i]);
        }
        if (scheduler.cursor() != cursor || scheduler.waiting() != waiting) host.setChanged();
    }
}
