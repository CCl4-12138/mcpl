package cn.mcpl.core;

import java.util.List;

/** Grants against one balance. Processing commits and charges only the work it can still perform. */
public final class EnergyScheduler {
    public record Request(long id, long unitCost, int maximum) {
        public Request {
            if (id < 0 || unitCost <= 0 || maximum <= 0) throw new IllegalArgumentException("Invalid energy request");
        }
    }

    private long cursor;
    private long waiting = -1;

    public long cursor() { return cursor; }
    public long waiting() { return waiting; }
    public void restore(long cursor, long waiting) {
        if (cursor < 0 || waiting < -1) throw new IllegalArgumentException("Invalid energy cursor");
        this.cursor = cursor;
        this.waiting = waiting;
    }

    /** Requests are sorted by stable id. Grants share a local decreasing budget. */
    public int[] allocate(List<Request> requests, long available, long capacity) {
        int[] grants = new int[requests.size()];
        if (requests.isEmpty()) {
            waiting = -1;
            return grants;
        }
        int start = 0;
        while (start < requests.size() && requests.get(start).id() < cursor) start++;
        if (waiting >= 0) {
            for (int i = 0; i < requests.size(); i++) {
                Request request = requests.get(i);
                if (request.id() == waiting && request.unitCost() <= capacity) {
                    if (request.unitCost() > available) return grants;
                    start = i;
                    break;
                }
            }
            waiting = -1;
        }
        long firstServed = -1;
        for (int step = 0; step < requests.size(); step++) {
            int i = (start + step) % requests.size();
            Request request = requests.get(i);
            if (request.unitCost() > capacity) continue;
            if (available < request.unitCost()) {
                if (waiting < 0) waiting = request.id();
                continue;
            }
            available -= request.unitCost();
            grants[i] = 1;
            if (firstServed < 0) firstServed = request.id();
        }
        if (waiting < 0) {
            for (int step = 0; step < requests.size(); step++) {
                int i = (start + step) % requests.size();
                Request request = requests.get(i);
                int extra = (int) Math.min(request.maximum() - grants[i], available / request.unitCost());
                if (extra <= 0) continue;
                grants[i] += extra;
                available -= extra * request.unitCost();
            }
        }
        if (firstServed >= 0) cursor = firstServed + 1;
        return grants;
    }
}
