package cn.mcpl.core;

import java.util.ArrayList;
import java.util.function.IntSupplier;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

/** 收集单个 tick 的加工供电请求，按配额执行并统计节点实际耗电。 */
public final class LinePower {
    /** 关联调度器所需的请求参数与取得配额后执行加工的回调。 */
    private record Job(EnergyScheduler.Request request, IntSupplier limit, IntConsumer work) {}

    private final List<Job> jobs = new ArrayList<>();
    private final java.util.Set<Integer> limitedNodes = new java.util.HashSet<>();
    private final Map<Integer, Long> energyUsed = new HashMap<>();
    private long totalEnergyUsed;

    private final Map<Integer, Integer> priorities = new HashMap<>();

    public void priority(int node, int priority) {
        if (priority != 0) priorities.put(node, priority);
    }

    /** 零耗电的工作立即执行，其余请求等统一分配。回调按实际能推进的步数扣电。 */
    public void request(int node, int worker, long cost, int maximum, IntConsumer work) {
        request(node, worker, cost, maximum, 1, 1, false, () -> maximum, work);
    }

    /** 周期和单份产出只用于比较单位产物成本，浮点值不参与结算，实际扣电仍按本刻推进的份数计算。 */
    public void request(int node, int worker, long cost, int maximum, int period, long output, boolean started,
                        IntSupplier limit, IntConsumer work) {
        if (maximum <= 0) return;
        if (cost == 0) work.accept(maximum);
        else jobs.add(new Job(new EnergyScheduler.Request(node, worker, cost, maximum, priorities.getOrDefault(node, 0),
              started, (double) cost * period / output), limit, work));
    }

    public java.util.Set<Integer> limitedNodes() { return limitedNodes; }
    public void markLimited(int node) { limitedNodes.add(node); }
    public Map<Integer, Long> energyUsed() { return energyUsed; }
    public long totalEnergyUsed() { return totalEnergyUsed; }

    /** 结算本轮供电并统计实际扣电量。返回值表示需要持久化的调度状态是否变化。 */
    public boolean apply(Battery battery, EnergyScheduler scheduler) {
        long revision = scheduler.revision();
        var requests = jobs.stream().map(Job::request).toList();
        // 前组可能先用掉共享库存，而本组启动批次后又会预扣全部原料。只记本组执行前的有效需求。
        int[] demand = new int[jobs.size()];
        java.util.Arrays.fill(demand, -1);
        int[] grants = scheduler.allocate(requests, battery.stored(), battery.capacity(), i -> {
            var job = jobs.get(i);
            demand[i] = Math.min(job.request().maximum(), job.limit().getAsInt());
            return demand[i];
        }, (i, grant) -> {
            var job = jobs.get(i);
            long before = battery.stored();
            job.work().accept(grant);
            long used = before - battery.stored();
            if (used > 0) {
                energyUsed.merge(job.request().node(), used, Long::sum);
                totalEnergyUsed += used;
            }
            return (int) (used / job.request().unitCost());
        });
        for (int i = 0; i < jobs.size(); i++) {
            var job = jobs.get(i);
            // 高优先级耗尽电量时调度会提前结束，未访问的组仍须排除已经无料可用的情况。
            int needed = demand[i] < 0 ? job.limit().getAsInt() : demand[i];
            if (grants[i] < needed) limitedNodes.add(job.request().node());
        }
        return scheduler.revision() != revision;
    }
}
