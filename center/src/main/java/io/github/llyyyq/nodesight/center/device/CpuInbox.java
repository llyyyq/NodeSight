package io.github.llyyyq.nodesight.center.device;

import io.github.llyyyq.nodesight.center.device.DeviceAccess.MetricResult;
import io.github.llyyyq.nodesight.center.device.DeviceSessions.Session;
import io.github.llyyyq.nodesight.center.telemetry.CpuHistory;
import io.github.llyyyq.nodesight.center.telemetry.CpuSample;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

import static io.github.llyyyq.nodesight.center.device.DeviceAccess.MetricResult.*;

final class CpuInbox implements AutoCloseable {
    // 每次权限变化都更换对象，即使暂停恢复后的会话编号不变。
    private record Permit(Session session, boolean active) {}
    private record Job(Permit permit, CpuSample sample, long nanos, CompletableFuture<MetricResult> reply) {}

    private record Reading(CpuSample point, long nanos) {}

    private static final class Lane {
        final ReentrantLock commit = new ReentrantLock();
        final ArrayDeque<Job> waiting = new ArrayDeque<>();
        volatile Permit permit;
        int pending;
        long dropped;
        long highest;
        volatile Reading valid;

        void publish(Job job) {
            if (job.sample().sequence() > highest) {
                highest = job.sample().sequence();
                if (job.sample().cpuPercent() != null) {
                    valid = new Reading(job.sample(), job.nanos());
                }
            }
        }
    }

    private final ConcurrentHashMap<String, Lane> lanes = new ConcurrentHashMap<>();
    private final ArrayDeque<Lane> ready = new ArrayDeque<>();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("cpu-writer").factory());
    private final CpuHistory history;
    private final Clock clock;
    private final LongSupplier nanoTime;
    private boolean running;
    private volatile boolean authorizing;
    private boolean closed;

    CpuInbox(Path database, Clock clock, LongSupplier nanoTime) {
        this.clock = clock;
        this.nanoTime = nanoTime;
        try {
            history = new CpuHistory(database, clock, point -> true);
        } catch (SQLException failure) {
            throw new IllegalStateException("CPU storage unavailable", failure);
        }
        worker.scheduleWithFixedDelay(this::clean, 10, 10, TimeUnit.SECONDS);
    }

    // 注册表串行执行授权变更。当前短事务结束后，不再与授权操作争下一次写锁。
    synchronized void authorizing(boolean value) {
        authorizing = value;
        startIfReady();
    }

    private void startIfReady() {
        if (!running && !authorizing && !closed && !ready.isEmpty()) {
            running = true;
            worker.execute(this::drain);
        }
    }

    private void clean() {
        if (authorizing) {
            return;
        }
        try {
            history.cleanup(32);
            history.pruneSessions((id, session) -> {
                var lane = lanes.get(id);
                var permit = lane == null ? null : lane.permit;
                return permit != null && permit.session().sessionId().toString().equals(session);
            });
        } catch (SQLException failure) {
            System.getLogger(CpuInbox.class.getName()).log(System.Logger.Level.WARNING, "CPU cleanup failed");
        }
    }

    void attach(Session session, boolean active) {
        var lane = lanes.computeIfAbsent(session.deviceId(), id -> new Lane());
        lane.commit.lock();
        try {
            lane.permit = new Permit(session, active);
            lane.valid = null;
            lane.highest = 0;
        } finally {
            lane.commit.unlock();
        }
    }

    void change(String id, Session departing, boolean active) {
        var lane = lanes.get(id);
        if (lane == null) {
            return;
        }
        lane.commit.lock();
        try {
            var prior = lane.permit;
            if (prior != null && (departing == null || departing.equals(prior.session()))) {
                synchronized (this) {
                    lane.permit = departing == null ? new Permit(prior.session(), active) : null;
                    if (!lane.waiting.isEmpty()) {
                        ready.remove(lane);
                        var cancelled = List.copyOf(lane.waiting);
                        lane.pending -= cancelled.size();
                        lane.waiting.clear();
                        var status = departing == null ? PAUSED : REJECTED;
                        worker.execute(() -> cancelled.forEach(job -> job.reply().complete(status)));
                    }
                }
            }
        } finally {
            lane.commit.unlock();
        }
    }

    synchronized CompletableFuture<MetricResult> offer(Session session, CpuSample point, long nanos) {
        var lane = lanes.get(session.deviceId());
        var permit = lane == null ? null : lane.permit;
        if (closed || permit == null || !session.equals(permit.session())
                || !session.deviceId().equals(point.deviceId()) || !session.sessionId().toString().equals(point.sessionId())) {
            return CompletableFuture.completedFuture(REJECTED);
        }
        if (!permit.active()) {
            return CompletableFuture.completedFuture(PAUSED);
        }
        if (lane.pending >= 8) {
            lane.dropped++;
            return CompletableFuture.completedFuture(BUSY);
        }
        var reply = new CompletableFuture<MetricResult>();
        if (lane.waiting.isEmpty()) {
            ready.addLast(lane);
        }
        lane.waiting.addLast(new Job(permit, point, nanos, reply));
        lane.pending++;
        startIfReady();
        return reply;
    }

    // 每轮每设备一条，单点立即提交。短批结束后让出执行器给定时清理。
    private void drain() {
        long start = System.nanoTime();
        for (int i = 0; i < 32; i++) {
            Lane lane;
            Job job;
            synchronized (this) {
                lane = authorizing ? null : ready.pollFirst();
                if (lane == null) {
                    running = false;
                    return;
                }
                job = lane.waiting.removeFirst();
                if (!lane.waiting.isEmpty()) {
                    ready.addLast(lane);
                }
            }
            var result = write(lane, job);
            synchronized (this) {
                lane.pending--;
            }
            job.reply().complete(result);
            if (System.nanoTime() - start >= 50_000_000L) {
                break;
            }
        }
        synchronized (this) {
            running = false;
            startIfReady();
        }
    }

    private MetricResult write(Lane lane, Job job) {
        var point = job.sample();
        try {
            if (lane.permit == job.permit()) {
                var result = history.append(point, lane.commit, () -> lane.permit == job.permit(),
                        () -> lane.publish(job));
                switch (result) {
                    case STORED -> { return ACCEPTED; }
                    case DUPLICATE -> { return DUPLICATE; }
                    case CONFLICT -> { return CONFLICT; }
                    case EXPIRED, REPLAY -> { return STALE_EXPIRED; }
                    case DENIED -> { /* 根据当前会话区分暂停与连接失效。 */ }
                }
            }
            var current = lane.permit;
            return current != null && current.session().equals(job.permit().session()) ? PAUSED : REJECTED;
        } catch (SQLException | RuntimeException failure) {
            return STORAGE_ERROR;
        }
    }

    DeviceRegistry.CpuView view(String id, boolean online) {
        var lane = lanes.get(id);
        if (lane == null) {
            return new DeviceRegistry.CpuView(null, null, "MISSING", 0);
        }
        long dropped;
        synchronized (this) {
            dropped = lane.dropped;
        }
        var permit = lane.permit;
        var valid = lane.valid;
        if (permit == null || valid == null || valid.point().receivedAt().isBefore(clock.instant().minusSeconds(86400))) {
            return new DeviceRegistry.CpuView(null, null, "MISSING", dropped);
        }
        boolean stale = !online || !permit.active()
                || nanoTime.getAsLong() - valid.nanos() > Duration.ofSeconds(15).toNanos();
        return new DeviceRegistry.CpuView(valid.point().cpuPercent(), valid.point().receivedAt(),
                stale ? "STALE" : "FRESH", dropped);
    }

    List<CpuSample> history(String id, int minutes) {
        var now = clock.instant();
        try {
            return history.history(id, now.minusSeconds(minutes * 60L), now);
        } catch (SQLException failure) {
            throw new IllegalStateException("CPU history unavailable", failure);
        }
    }

    @Override
    public void close() {
        var abandoned = new ArrayDeque<Job>();
        synchronized (this) {
            closed = true;
            for (var lane : ready) {
                abandoned.addAll(lane.waiting);
            }
            ready.clear();
        }
        abandoned.forEach(job -> job.reply().complete(REJECTED));
        worker.close();
        try {
            history.close();
        } catch (SQLException failure) {
            throw new IllegalStateException("CPU storage close failed", failure);
        }
    }
}
