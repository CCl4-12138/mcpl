package cn.mcpl.core;

import java.util.Arrays;
import java.util.Comparator;
import java.util.function.IntBinaryOperator;
import java.util.function.IntUnaryOperator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 从控制器共享电量中分配加工步数，实际扣电由执行加工的节点完成。 */
public final class EnergyScheduler {
    /** 记录节点、组内工作单元、单步成本及本轮最多可执行的步数。 */
    public record Request(int node, int worker, long unitCost, int maximum,
                          int priority, boolean started, double costPerOutput) {
        public Request(int node, int worker, long unitCost, int maximum) {
            this(node, worker, unitCost, maximum, 0, false, unitCost);
        }

        public Request {
            if (node < 0 || worker < 0 || unitCost <= 0 || maximum <= 0) throw new IllegalArgumentException("Invalid energy request");
        }

        public long id() { return (long) node << 32 | Integer.toUnsignedLong(worker); }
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

    /**
     * 先按供电优先级分层。同层节点轮询，节点内优先续作，再按整份配方耗电从低到高排列。
     * limit 在执行前重读库存，execute 返回实际付费步数。每组只调用一次，避免跨刻批次重复推进。
     */
    public int[] allocate(List<Request> requests, long available, long capacity,
                          IntUnaryOperator limit, IntBinaryOperator execute) {
        int[] grants = new int[requests.size()];
        Integer[] order = new Integer[requests.size()];
        Arrays.setAll(order, i -> i);
        long payable = Math.max(capacity, available);
        long waitingFor = waiting;
        Comparator<Request> rank = Comparator.comparingInt(Request::priority).reversed()
              .thenComparingInt(r -> r.node() == (waitingFor >> 32) ? 0 : r.node() >= cursor ? 1 : 2)
              .thenComparingInt(Request::node)
              .thenComparingInt(r -> r.id() == waitingFor ? 0 : r.started() ? 1 : 2)
              .thenComparingDouble(Request::costPerOutput)
              .thenComparingInt(r -> r.worker() >= workers.getOrDefault(r.node(), 0) ? 0 : 1)
              .thenComparingInt(Request::worker);
        Arrays.sort(order, Comparator.comparing(requests::get, rank));
        long nextWaiting = -1;
        long nextCursor = cursor;
        for (int start = 0; start < order.length;) {
            int end = start;
            int priority = requests.get(order[start]).priority();
            int reservedNode = -1;
            int first = -1;
            // 先为每个节点保留一步，避免拆成多个设备组就能多拿保底份额。
            while (end < order.length && requests.get(order[end]).priority() == priority) {
                int i = order[end++];
                Request r = requests.get(i);
                if (r.node() == reservedNode || r.unitCost() > payable) continue;
                if (r.unitCost() > available) {
                    if (nextWaiting < 0) nextWaiting = r.id();
                    if (r.id() == waitingFor) break;
                    continue;
                }
                available -= r.unitCost();
                grants[i] = 1;
                reservedNode = r.node();
                if (first < 0) first = reservedNode;
                int next = r.worker() == Integer.MAX_VALUE ? 0 : r.worker() + 1;
                if (workers.getOrDefault(reservedNode, 0) != next) {
                    workers.put(reservedNode, next);
                    revision++;
                }
            }
            if (first >= 0) nextCursor = first + 1L;
            boolean blocked = false;
            for (int k = start; k < end; k++) {
                int i = order[k];
                Request r = requests.get(i);
                int demand = Math.min(r.maximum(), limit.applyAsInt(i));
                int reserved = grants[i];
                int extra = nextWaiting >= 0 ? 0 : (int) Math.min(Math.max(0, demand - reserved), available / r.unitCost());
                int approved = Math.min(demand, reserved + extra);
                int used = approved == 0 ? 0 : execute.applyAsInt(i, approved);
                // 只结算实际消耗，原料或空间被同节点前一组占用时，余额立即可供后续组使用。
                available += (reserved - (long) used) * r.unitCost();
                grants[i] = used;
                if (approved < demand && r.unitCost() <= payable) blocked = true;
            }
            if (blocked || nextWaiting >= 0) break;
            start = end;
        }
        if (cursor != nextCursor || waiting != nextWaiting) revision++;
        cursor = nextCursor;
        waiting = nextWaiting;
        return grants;
    }
}
