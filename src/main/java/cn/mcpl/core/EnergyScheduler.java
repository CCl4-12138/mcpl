package cn.mcpl.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Grants against one balance. Processing commits and charges only the work it can still perform. */
public final class EnergyScheduler {
    public record Request(int node, int worker, long unitCost, int maximum) {
        public Request {
            if (node < 0 || worker < 0 || unitCost <= 0 || maximum <= 0) throw new IllegalArgumentException("Invalid energy request");
        }

        public long id() { return (long) node << 32 | Integer.toUnsignedLong(worker); }
    }

    public record Allocation(int[] grants, int[] order) {}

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

    /** Requests are sorted by node and stable worker id. */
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
