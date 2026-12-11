package cn.mcpl.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

/** 收集单个 tick 的加工供电请求，按配额执行并统计节点实际耗电。 */
public final class LinePower {
    /** 关联调度器所需的请求参数与取得配额后执行加工的回调。 */
    private record Job(EnergyScheduler.Request request, IntConsumer work) {}

    private final List<Job> jobs = new ArrayList<>();
    private final java.util.Set<Integer> limitedNodes = new java.util.HashSet<>();
    private final Map<Integer, Long> energyUsed = new HashMap<>();
    private long totalEnergyUsed;

    /** 零耗电的工作立即执行，其余请求等统一分配。回调按实际能推进的步数扣电。 */
    public void request(int node, int worker, long cost, int maximum, IntConsumer work) {
        if (maximum <= 0) return;
        if (cost == 0) work.accept(maximum);
        else jobs.add(new Job(new EnergyScheduler.Request(node, worker, cost, maximum), work));
    }

    public java.util.Set<Integer> limitedNodes() { return limitedNodes; }
    public void markLimited(int node) { limitedNodes.add(node); }
    public Map<Integer, Long> energyUsed() { return energyUsed; }
    public long totalEnergyUsed() { return totalEnergyUsed; }

    /** 结算本轮供电并统计实际扣电量。返回值表示需要持久化的调度状态是否变化。 */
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
            // 前一个任务可能已消耗共享原料或占用产物空间，以执行前后的电量差统计实际耗电。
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
