package io.github.llyyyq.nodesight.agent.core;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import static io.github.llyyyq.nodesight.agent.core.Protocol.*;

final class ReportSession implements AutoCloseable {
    private static final long HEARTBEAT = TimeUnit.SECONDS.toNanos(10);
    private static final long PERIOD = CpuSampler.DEFAULT_PERIOD.toNanos();
    private final SamplingLane lane;
    private final boolean memory;
    private final boolean network;
    private final boolean disk;
    private final boolean tcp;
    private Batch batch;
    private SamplingLane.Round<SamplingLane.Result> round;
    private boolean baseline;
    private final String device;
    private final String session;
    private final Set<Long> pending = new HashSet<>();
    private long sequence;
    private long nextBeat;
    private long nextSample;
    private long coreReadyAt;
    private long cpuReadyAt;
    private boolean cadenceStarted;
    private long retryAt;
    private boolean waiting;
    private boolean active;
    private boolean confirmed;
    private long epoch;
    private String state;

    ReportSession(Binding local, String welcome, SamplingLane lane, long now) throws IOException {
        String device = local.deviceId();
        var node = parse(welcome);
        require("connected".equals(field(node, "type")) && device.equals(field(node, "deviceId")));
        session = field(node, "sessionId");
        require(UUID.fromString(session).toString().equals(session));
        var offered = node.get("metricCapabilities");
        var supported = new HashSet<String>();
        if (offered == null) {
            supported.add("cpu");
        } else {
            if (!offered.isArray()) {
                throw new Incompatible();
            }
            for (var item : offered) {
                if (!item.isTextual() || !item.textValue().matches("[a-z][a-z0-9._-]{0,31}")
                        || !supported.add(item.textValue())) {
                    throw new Incompatible();
                }
            }
        }
        if (!supported.containsAll(local.capabilities())) {
            throw new Incompatible();
        }
        this.memory = local.capabilities().contains("memory");
        network = local.capabilities().contains("network");
        disk = local.capabilities().contains("disk");
        tcp = local.capabilities().contains("tcp");
        this.device = device;
        this.lane = lane;
        nextBeat = now;
    }

    long delay(long now) {
        long delay = nextBeat - now;
        if (!active) {
            return delay;
        }
        if (batch != null) {
            return batch.ready(now) ? 0 : Math.min(delay, SamplingLane.BUDGET - (now - batch.start));
        }
        delay = Math.min(delay, nextSample - now);
        if (round != null) {
            return round.result != null ? 0 : Math.min(delay, SamplingLane.BUDGET - (now - round.start));
        }
        return baseline && !lane.busy() ? Math.min(delay, retryAt - now) : delay;
    }

    String next(LongSupplier clock) throws IOException {
        long now = clock.getAsLong();
        if (now - nextBeat >= 0) {
            require(!waiting);
            waiting = true;
            nextBeat = now + HEARTBEAT;
            return JSON.createObjectNode().put("type", "heartbeat").put("deviceId", device)
                    .put("sessionId", session).toString();
        }
        if (!active) {
            return null;
        }
        if (batch == null) {
            if (baseline) {
                establishBaseline(now, clock);
            }
            if (now - nextSample < 0) {
                return null;
            }
            nextSample = now + PERIOD;
            batch = new Batch(now, clock);
            cadenceStarted = true;
        }
        if (!batch.ready(now)) {
            return null;
        }
        var point = batch;
        batch = null;
        var sample = point.collect(now);
        require(pending.size() < 8 && sequence < Long.MAX_VALUE);
        String message = sample.encode(device, session, epoch, sequence + 1, point.time);
        pending.add(++sequence);
        return message;
    }

    private void establishBaseline(long now, LongSupplier clock) {
        if (round == null && now - retryAt >= 0) {
            round = lane.start(now, clock, SamplingLane.Mode.BASELINE, false, network);
        }
        if (round == null) {
            return;
        }
        if (round.timely() != null) {
            baseline = false;
            coreInterval(round.finished);
            round = null;
        } else if (round.expired(now)) {
            retryAt = round.start + PERIOD;
            round.cancelled = true;
            round = null;
        }
    }

    private void coreInterval(long finished) {
        coreReadyAt = finished + PERIOD;
        cpuReadyAt = coreReadyAt;
        // 首轮等待完整区间。已有独立路在采样时，重建基准只限制核心路。
        if (!cadenceStarted || (!disk && !tcp)) {
            nextSample = coreReadyAt;
        }
    }

    // 会话及授权切换均丢弃整个批次，迟到任务只持有各自的结果槽。
    private final class Batch {
        final long start;
        final boolean coreDue;
        final boolean waitingForCpu;
        final Instant time = Instant.now();
        private SamplingLane.Round<SamplingLane.Result> core;
        private SamplingLane.Round<DiskSampler.Sample> volume;
        private SamplingLane.Round<TcpSampler.Sample> connections;

        Batch(long start, LongSupplier clock) {
            this.start = start;
            boolean ready = !baseline && start - coreReadyAt >= 0;
            waitingForCpu = ready && start - cpuReadyAt < 0;
            coreDue = ready && (!waitingForCpu || memory || network);
            try {
                launch(start, clock);
            } catch (RuntimeException | Error failure) {
                cancel();
                throw failure;
            }
        }

        private void launch(long start, LongSupplier clock) {
            if (coreDue) {
                var mode = waitingForCpu ? SamplingLane.Mode.WAIT_CPU : SamplingLane.Mode.REGULAR;
                core = lane.start(start, clock, mode, memory, network);
            }
            volume = disk ? lane.disk(start, clock) : null;
            connections = tcp ? lane.tcp(start, clock) : null;
        }

        boolean ready(long now) {
            return now - start >= SamplingLane.BUDGET || done(core) && done(volume) && done(connections);
        }

        private boolean done(SamplingLane.Round<?> task) {
            return task == null || task.result != null;
        }

        HostSample collect(long now) {
            var result = core == null ? null : core.timely();
            if (result == null && coreDue) {
                baseline = true;
                retryAt = now;
            } else if (result != null && result.cpu() == CpuSampler.Missing.BASELINE) {
                // 仅 CPU 首次重新取得计数，其他项仍按原时隙采样。
                cpuReadyAt = core.finished + PERIOD;
                if (!memory && !network && !disk && !tcp) {
                    nextSample = cpuReadyAt;
                }
            }
            var capacity = volume == null ? null : volume.timely();
            var count = connections == null ? null : connections.timely();
            cancel();
            var cpu = waitingForCpu ? CpuSampler.Missing.INVALID_INTERVAL
                    : result == null ? CpuSampler.Missing.READ_FAILED : result.cpu();
            return new HostSample(cpu,
                    !memory ? null : result == null ? MemorySampler.Missing.READ_FAILED : result.memory(),
                    !disk ? null : capacity == null ? DiskSampler.Missing.READ_FAILED : capacity,
                    !network ? null : result == null ? SamplingLane.NO_RATES : result.network(),
                    !tcp ? null : count == null ? TcpSampler.Missing.READ_FAILED : count);
        }

        void cancel() {
            if (core != null) {
                core.cancelled = true;
            }
            if (volume != null) {
                volume.cancelled = true;
            }
            if (connections != null) {
                connections.cancelled = true;
            }
        }
    }

    private void discard() {
        if (batch != null) {
            batch.cancel();
            batch = null;
        }
        if (round != null) {
            round.cancelled = true;
            round = null;
        }
    }

    @Override
    public void close() {
        active = false;
        discard();
    }

    void receive(String text, LongSupplier now) throws IOException {
        var node = parse(text);
        switch (field(node, "type")) {
            case "heartbeatAck" -> {
                require(waiting);
                waiting = false;
                permission(node, true, now);
            }
            case "deviceState" -> {
                require(session.equals(field(node, "sessionId")));
                permission(node, false, now);
            }
            case "metricAck" -> {
                var number = node.path("sequence");
                require(session.equals(field(node, "sessionId")) && number.isIntegralNumber()
                        && number.canConvertToLong() && pending.remove(number.longValue()));
                String status = field(node, "status");
                switch (status) {
                    case "PAUSED", "PERMIT_EXPIRED" -> {
                        String expected = status.equals("PAUSED") ? "PAUSED" : "ACTIVE";
                        require(expected.equals(field(node, "state")));
                        permission(node, false, now);
                    }
                    case "ACCEPTED", "DUPLICATE", "STALE_EXPIRED", "BUSY" -> { }
                    case "CONFLICT", "STORAGE_ERROR" -> System.err.println("CPU " + status);
                    default -> throw new IOException();
                }
            }
            default -> throw new IOException();
        }
    }

    private void permission(JsonNode node, boolean heartbeat, LongSupplier now) throws IOException {
        long incoming = Protocol.epoch(node);
        String next = field(node, "state");
        require(next.equals("ACTIVE") || next.equals("PAUSED"));
        if (incoming < epoch) {
            return;
        }
        if (incoming == epoch) {
            require(next.equals(state));
            if (confirmed || !heartbeat) {
                return;
            }
        }
        epoch = incoming;
        state = next;
        confirmed |= heartbeat;
        active = confirmed && next.equals("ACTIVE");
        discard();
        baseline = active;
        cadenceStarted = false;
        if (active) {
            long start = now.getAsLong();
            retryAt = start;
            nextSample = start + PERIOD;
            round = lane.start(start, now, SamplingLane.Mode.BASELINE, false, network);
        }
    }
}
