package io.github.llyyyq.nodesight.center.device;

import io.github.llyyyq.nodesight.center.device.DeviceAccess.MetricReply;
import io.github.llyyyq.nodesight.center.device.DeviceAccess.Permission;
import io.github.llyyyq.nodesight.center.device.DeviceAccess.State;
import io.github.llyyyq.nodesight.center.device.DeviceSessions.Session;
import io.github.llyyyq.nodesight.center.telemetry.MetricStore;
import io.github.llyyyq.nodesight.center.telemetry.Memory;
import io.github.llyyyq.nodesight.center.telemetry.HostMetrics;
import io.github.llyyyq.nodesight.center.telemetry.CpuSample;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import static io.github.llyyyq.nodesight.center.device.DeviceAccess.MetricResult.*;

final class CpuInbox implements AutoCloseable {
    // 每次权限变化都更换对象，即使暂停恢复后的会话编号不变。
    private record Permit(Session session, Permission permission) {}
    private record Job(Permit permit, CpuSample sample, long nanos, CompletableFuture<MetricReply> reply) {}

    private record Reading(CpuSample point, long nanos) {}

    private record HostReadings(Reading disk, Reading rx, Reading tx, Reading tcp) {
        HostReadings advance(Reading reading) {
            var host = reading.point().host();
            var net = host.network();
            return new HostReadings(
                    host.disk() != null && host.disk().totalBytes() != null ? reading : disk,
                    net != null && net.rx().bytesPerSec() != null ? reading : rx,
                    net != null && net.tx().bytesPerSec() != null ? reading : tx,
                    host.tcp() != null && host.tcp().established() != null ? reading : tcp);
        }
    }

    private record Live(Reading latest, Reading cpu, Reading memory, HostReadings host) {
        static final Live EMPTY = new Live(null, null, null, new HostReadings(null, null, null, null));
    }

    private static final class Lane {
        final ReentrantLock commit = new ReentrantLock();
        final ArrayDeque<Job> waiting = new ArrayDeque<>();
        volatile Permit permit;
        int pending;
        long dropped;
        volatile Live live = Live.EMPTY;

        void publish(Job job) {
            var before = live;
            var point = job.sample();
            if (before.latest() == null || point.sequence() > before.latest().point().sequence()) {
                var reading = new Reading(point, job.nanos());
                live = new Live(reading, point.cpuPercent() == null ? before.cpu() : reading,
                        point.memory().availableBytes() == null ? before.memory() : reading, before.host().advance(reading));
            }
        }
    }

    private final ConcurrentHashMap<String, Lane> lanes = new ConcurrentHashMap<>();
    private final ArrayDeque<Lane> ready = new ArrayDeque<>();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("cpu-writer").factory());
    private final MetricStore history;
    private final MetricHealth.Window health;
    private final Clock clock;
    private final LongSupplier nanoTime;
    private boolean running;
    private volatile boolean authorizing;
    private boolean closed;

    // 接管存储所有权，停止工作线程后关闭一次。
    CpuInbox(MetricStore history, Clock clock, LongSupplier nanoTime) {
        this.clock = clock;
        this.nanoTime = nanoTime;
        this.history = history;
        health = new MetricHealth.Window(nanoTime, clock);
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
            lane.permit = new Permit(session, new Permission(active ? State.ACTIVE : State.PAUSED, 1));
            lane.live = Live.EMPTY;
        } finally {
            lane.commit.unlock();
        }
    }

    // 与提交终检共用设备锁。写线程在 SQLite 事务内只 tryLock，不能反向等待此处落库。
    boolean change(String id, Session departing, Permission next, BooleanSupplier persist) {
        var lane = lanes.get(id);
        if (lane == null) {
            return persist.getAsBoolean();
        }
        lane.commit.lock();
        try {
            if (!persist.getAsBoolean()) {
                return false;
            }
            var prior = lane.permit;
            if (prior != null && (departing == null || departing.equals(prior.session()))) {
                synchronized (this) {
                    lane.permit = next == null ? null : new Permit(prior.session(), next);
                    if (!lane.waiting.isEmpty()) {
                        ready.remove(lane);
                        var cancelled = List.copyOf(lane.waiting);
                        lane.pending -= cancelled.size();
                        lane.waiting.clear();
                        var reply = refusal(lane.permit);
                        worker.execute(() -> cancelled.forEach(job -> job.reply().complete(reply)));
                    }
                }
            }
            return true;
        } finally {
            lane.commit.unlock();
        }
    }

    private static MetricReply refusal(Permit current) {
        if (current == null) {
            return new MetricReply(REJECTED);
        }
        var permission = current.permission();
        return new MetricReply(permission.state() == State.PAUSED ? PAUSED : PERMIT_EXPIRED, permission);
    }

    synchronized CompletableFuture<MetricReply> offer(Session session, CpuSample point, long nanos) {
        var lane = lanes.get(session.deviceId());
        var permit = lane == null ? null : lane.permit;
        if (closed || permit == null || !session.equals(permit.session())
                || !session.deviceId().equals(point.deviceId()) || !session.sessionId().toString().equals(point.sessionId())) {
            return CompletableFuture.completedFuture(new MetricReply(REJECTED));
        }
        var permission = permit.permission();
        if (point.epoch() > permission.epoch()) {
            return CompletableFuture.completedFuture(new MetricReply(REJECTED));
        }
        if (permission.state() == State.PAUSED || point.epoch() != permission.epoch()) {
            return CompletableFuture.completedFuture(refusal(permit));
        }
        if (lane.pending >= 8) {
            lane.dropped++;
            health.drop();
            return CompletableFuture.completedFuture(new MetricReply(BUSY));
        }
        var reply = new CompletableFuture<MetricReply>();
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
            health.finish(result.status(), job.nanos());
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

    private MetricReply write(Lane lane, Job job) {
        var point = job.sample();
        try {
            if (lane.permit == job.permit()) {
                var result = history.append(point, lane.commit, () -> lane.permit == job.permit(),
                        () -> lane.publish(job));
                switch (result) {
                    case STORED -> { return new MetricReply(ACCEPTED); }
                    case DUPLICATE -> { return new MetricReply(DUPLICATE); }
                    case CONFLICT -> { return new MetricReply(CONFLICT); }
                    case EXPIRED, REPLAY -> { return new MetricReply(STALE_EXPIRED); }
                    case DENIED -> { /* 根据当前会话区分暂停与连接失效。 */ }
                }
            }
            // 此时已退出 SQLite 事务。等并发权限操作结束后再取一次拒收快照。
            lane.commit.lock();
            try {
                var current = lane.permit;
                if (current == job.permit()) {
                    return new MetricReply(STORAGE_ERROR);
                }
                return refusal(current != null && current.session().equals(job.permit().session()) ? current : null);
            } finally {
                lane.commit.unlock();
            }
        } catch (SQLException | RuntimeException failure) {
            return new MetricReply(STORAGE_ERROR);
        }
    }

    MetricHealth health() {
        int pending = 0;
        int max = 0;
        synchronized (this) {
            for (var lane : lanes.values()) {
                pending += lane.pending;
                max = Math.max(max, lane.pending);
            }
        }
        return health.snapshot(pending, max);
    }

    DeviceRegistry.CpuView view(String id, boolean online) {
        var lane = lanes.get(id);
        long dropped;
        synchronized (this) {
            dropped = lane == null ? 0 : lane.dropped;
        }
        var permit = lane == null ? null : lane.permit;
        var live = permit == null ? Live.EMPTY : lane.live;
        var cutoff = clock.instant().minusSeconds(86400);
        var cpu = retained(live.cpu(), cutoff);
        var memory = retained(live.memory(), cutoff);
        var latest = retained(live.latest(), cutoff);
        long now = nanoTime.getAsLong();
        var host = live.host();
        var view = new DeviceRegistry.HostView(latest == null ? HostMetrics.NONE : latest.point().host(),
                freshness(retained(host.disk(), cutoff), permit, online, now),
                freshness(retained(host.rx(), cutoff), permit, online, now),
                freshness(retained(host.tx(), cutoff), permit, online, now),
                freshness(retained(host.tcp(), cutoff), permit, online, now));
        return new DeviceRegistry.CpuView(cpu == null ? null : cpu.point().cpuPercent(),
                cpu == null ? null : cpu.point().receivedAt(), status(cpu, permit, online, now), dropped,
                latest == null ? Memory.NONE : latest.point().memory(),
                memory == null ? null : memory.point().receivedAt(), status(memory, permit, online, now), view);
    }

    private static DeviceRegistry.Freshness freshness(Reading valid, Permit permit, boolean online, long now) {
        return new DeviceRegistry.Freshness(valid == null ? null : valid.point().receivedAt(),
                status(valid, permit, online, now));
    }

    private static Reading retained(Reading reading, java.time.Instant cutoff) {
        return reading == null || reading.point().receivedAt().isBefore(cutoff) ? null : reading;
    }

    private static String status(Reading valid, Permit permit, boolean online, long now) {
        if (valid == null) {
            return "MISSING";
        }
        boolean stale = !online || permit.permission().state() != State.ACTIVE
                || valid.point().epoch() != permit.permission().epoch()
                || now - valid.nanos() > Duration.ofSeconds(15).toNanos();
        return stale ? "STALE" : "FRESH";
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
            if (closed) {
                return;
            }
            closed = true;
            for (var lane : ready) {
                abandoned.addAll(lane.waiting);
                // 已取出的在途作业由写线程完成后扣减。
                lane.pending -= lane.waiting.size();
                lane.waiting.clear();
            }
            ready.clear();
        }
        abandoned.forEach(job -> job.reply().complete(new MetricReply(REJECTED)));
        worker.close();
        try {
            history.close();
        } catch (SQLException failure) {
            throw new IllegalStateException("CPU storage close failed", failure);
        }
    }
}
