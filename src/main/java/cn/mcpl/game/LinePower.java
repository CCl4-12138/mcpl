package cn.mcpl.game;

import cn.mcpl.core.EnergyScheduler;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

final class LinePower {
    private record Job(EnergyScheduler.Request request, IntConsumer work) {}

    private final List<Job> jobs = new ArrayList<>();
    private final java.util.Set<Integer> limitedNodes = new java.util.HashSet<>();
    private final Map<Integer, Long> energyUsed = new HashMap<>();
    private long totalEnergyUsed;

    void request(int node, int worker, long cost, int maximum, IntConsumer work) {
        if (maximum <= 0) return;
        if (cost == 0) work.accept(maximum);
        else jobs.add(new Job(new EnergyScheduler.Request(node, worker, cost, maximum), work));
    }

    java.util.Set<Integer> limitedNodes() { return limitedNodes; }
    void markLimited(int node) { limitedNodes.add(node); }
    Map<Integer, Long> energyUsed() { return energyUsed; }
    long totalEnergyUsed() { return totalEnergyUsed; }

    void apply(LineBlockEntity host, EnergyScheduler scheduler) {
        jobs.sort(Comparator.comparingLong(job -> job.request().id()));
        long revision = scheduler.revision();
        var requests = jobs.stream().map(Job::request).toList();
        var allocation = scheduler.allocate(requests, host.battery.stored(), host.battery.capacity());
        int[] grants = allocation.grants();
        for (int i = 0; i < jobs.size(); i++) {
            var request = jobs.get(i).request();
            if (grants[i] < request.maximum()) limitedNodes.add(request.node());
        }
        for (int i : allocation.order()) {
            var job = jobs.get(i);
            if (grants[i] == 0) continue;
            // Earlier jobs can change available inputs or output space before this grant is used.
            long before = host.battery.stored();
            job.work().accept(grants[i]);
            long used = before - host.battery.stored();
            if (used > 0) {
                energyUsed.merge(job.request().node(), used, Long::sum);
                totalEnergyUsed += used;
            }
        }
        if (scheduler.revision() != revision) host.setChanged();
    }
}
