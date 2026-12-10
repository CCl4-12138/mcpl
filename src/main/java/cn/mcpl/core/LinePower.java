package cn.mcpl.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

public final class LinePower {
    private record Job(EnergyScheduler.Request request, IntConsumer work) {}

    private final List<Job> jobs = new ArrayList<>();
    private final java.util.Set<Integer> limitedNodes = new java.util.HashSet<>();
    private final Map<Integer, Long> energyUsed = new HashMap<>();
    private long totalEnergyUsed;

    public void request(int node, int worker, long cost, int maximum, IntConsumer work) {
        if (maximum <= 0) return;
        if (cost == 0) work.accept(maximum);
        else jobs.add(new Job(new EnergyScheduler.Request(node, worker, cost, maximum), work));
    }

    public java.util.Set<Integer> limitedNodes() { return limitedNodes; }
    public void markLimited(int node) { limitedNodes.add(node); }
    public Map<Integer, Long> energyUsed() { return energyUsed; }
    public long totalEnergyUsed() { return totalEnergyUsed; }

    public boolean apply(Battery battery, EnergyScheduler scheduler) {
        jobs.sort(Comparator.comparingLong(job -> job.request().id()));
        long revision = scheduler.revision();
        var requests = jobs.stream().map(Job::request).toList();
        var allocation = scheduler.allocate(requests, battery.stored(), battery.capacity());
        int[] grants = allocation.grants();
        for (int i = 0; i < jobs.size(); i++) {
            var request = jobs.get(i).request();
            if (grants[i] < request.maximum()) limitedNodes.add(request.node());
        }
        for (int i : allocation.order()) {
            var job = jobs.get(i);
            if (grants[i] == 0) continue;
            // Earlier jobs can change available inputs or output space before this grant is used.
            long before = battery.stored();
            job.work().accept(grants[i]);
            long used = before - battery.stored();
            if (used > 0) {
                energyUsed.merge(job.request().node(), used, Long::sum);
                totalEnergyUsed += used;
            }
        }
        return scheduler.revision() != revision;
    }
}
