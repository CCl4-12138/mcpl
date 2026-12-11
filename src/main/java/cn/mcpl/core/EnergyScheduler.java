package cn.mcpl.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 从控制器共享电量中分配加工步数，实际扣电由执行加工的节点完成。 */
public final class EnergyScheduler {
    /** 记录节点、组内工作单元、单步成本及本轮最多可执行的步数。 */
    public record Request(int node, int worker, long unitCost, int maximum) {
        public Request {
            if (node < 0 || worker < 0 || unitCost <= 0 || maximum <= 0) throw new IllegalArgumentException("Invalid energy request");
        }

        public long id() { return (long) node << 32 | Integer.toUnsignedLong(worker); }
    }

    /** 按请求下标保存获准步数，并给出本轮的执行顺序。 */
    public record Allocation(int[] grants, int[] order) {}

    /** 标记同一节点在已排序请求列表中的区间，用于在节点内轮询。 */
    private record NodeJobs(int start, int end) {
        int index(int first, int offset) { return start + (first - start + offset) % (end - start); }
    }

    private final Map<Integer, Integer> workers = new HashMap<>();
    private long cursor;
    private long waiting = -1;
    private long revision;

    public long cursor() { return cursor; }
    public long waiting() { return waiting; }
    public long revision() { return revision; }
    public Map<Integer, Integer> workers() { return Map.copyOf(workers); }

    public void restore(long cursor, long waiting, Map<Integer, Integer> workers) {
        if (cursor < 0 || waiting < -1 || workers.entrySet().stream().anyMatch(entry -> entry.getKey() < 0 || entry.getValue() < 0)) {
            throw new IllegalArgumentException("Invalid energy cursor");
        }
        this.cursor = cursor;
        this.waiting = waiting;
        this.workers.clear();
        this.workers.putAll(workers);
    }

    /** 请求必须按节点和组内工作单元编号排序。计算电量配额并推进轮询状态，由调用方按执行结果扣电。 */
    public Allocation allocate(List<Request> requests, long available, long capacity) {
        int[] grants = new int[requests.size()];
        if (requests.isEmpty()) {
            if (waiting != -1) revision++;
            waiting = -1;
            return new Allocation(grants, new int[0]);
        }
        var nodes = new ArrayList<NodeJobs>();
        int firstNode = -1;
        int waitingNode = -1;
        int waitingWorker = -1;
        long payable = Math.max(capacity, available);
        for (int i = 0; i < requests.size();) {
            int start = i;
            int node = requests.get(i).node();
            if (firstNode < 0 && node >= cursor) firstNode = nodes.size();
            while (i < requests.size() && requests.get(i).node() == node) {
                Request request = requests.get(i);
                if (request.id() == waiting && request.unitCost() <= payable) {
                    // 为上轮没能获准的高耗电任务留电，避免便宜的任务持续耗尽余额。
                    if (request.unitCost() > available) return new Allocation(grants, new int[0]);
                    waitingNode = nodes.size();
                    waitingWorker = i;
                }
                i++;
            }
            nodes.add(new NodeJobs(start, i));
        }
        if (waitingNode >= 0) firstNode = waitingNode;
        else if (firstNode < 0) firstNode = 0;

        int[] order = new int[requests.size()];
        int ordered = 0;
        long firstServed = -1;
        long nextWaiting = -1;
        for (int offset = 0; offset < nodes.size(); offset++) {
            int index = (firstNode + offset) % nodes.size();
            NodeJobs jobs = nodes.get(index);
            int node = requests.get(jobs.start()).node();
            int first = jobs.start();
            if (index == waitingNode) first = waitingWorker;
            else {
                int worker = workers.getOrDefault(node, 0);
                while (first < jobs.end() && requests.get(first).worker() < worker) first++;
                if (first == jobs.end()) first = jobs.start();
            }
            boolean served = false;
            // 第一轮每个节点最多分到一步。设备组只在节点内部轮询，拆组不会增加这一轮的份额。
            for (int step = 0; step < jobs.end() - jobs.start(); step++) {
                int i = jobs.index(first, step);
                order[ordered++] = i;
                if (served) continue;
                Request request = requests.get(i);
                if (request.unitCost() > payable) continue;
                if (available < request.unitCost()) {
                    if (nextWaiting < 0) nextWaiting = request.id();
                    continue;
                }
                available -= request.unitCost();
                grants[i] = 1;
                served = true;
                if (firstServed < 0) firstServed = node;
                int nextWorker = request.worker() == Integer.MAX_VALUE ? 0 : request.worker() + 1;
                if (workers.getOrDefault(node, 0) != nextWorker) {
                    workers.put(node, nextWorker);
                    revision++;
                }
            }
        }
        // 有任务在等电时保留剩余余额。没有等待任务时才继续分配余电。
        if (nextWaiting < 0) {
            for (int i : order) {
                Request request = requests.get(i);
                int extra = (int) Math.min(request.maximum() - grants[i], available / request.unitCost());
                if (extra <= 0) continue;
                grants[i] += extra;
                available -= extra * request.unitCost();
            }
        }
        long nextCursor = firstServed < 0 ? cursor : firstServed + 1;
        if (cursor != nextCursor || waiting != nextWaiting) revision++;
        cursor = nextCursor;
        waiting = nextWaiting;
        return new Allocation(grants, order);
    }
}
