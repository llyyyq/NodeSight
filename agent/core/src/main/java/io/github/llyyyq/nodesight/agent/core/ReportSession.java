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
    private SamplingLane.Round round;
    private boolean baseline;
    private final String device;
    private final String session;
    private final Set<Long> pending = new HashSet<>();
    private long sequence;
    private long nextBeat;
    private long nextSample;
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
        this.device = device;
        this.lane = lane;
        nextBeat = now;
    }

    long delay(long now) {
        long delay = nextBeat - now;
        if (active) {
            if (round != null) {
                if (round.result != null) {
                    return 0;
                }
                delay = Math.min(delay, SamplingLane.BUDGET - (now - round.start));
                return baseline ? Math.min(delay, nextSample - now) : delay;
            }
            delay = Math.min(delay, nextSample - now);
            if (baseline && !lane.busy()) {
                delay = Math.min(delay, retryAt - now);
            }
        }
        return delay;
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
        if (baseline) {
            establishBaseline(now, clock);
            if (baseline) {
                if (now - nextSample < 0) {
                    return null;
                }
                nextSample = now + PERIOD;
                return unavailable();
            }
        }
        if (round == null) {
            if (now - nextSample < 0) {
                return null;
            }
            nextSample = now + PERIOD;
            round = lane.start(now, clock, false, memory);
        }
        if (round != null) {
            var result = round.result;
            // 已发布的结果按读取完成时间判定，控制帧处理耗时不占采样预算。
            if (result != null && !round.expired(result.finished())) {
                round = null;
                if (result.cpu() == CpuSampler.Missing.BASELINE) {
                    nextSample = result.finished() + PERIOD;
                }
                return report(result.sampledAt(), result.cpu(), result.memory());
            }
            if (!round.expired(now) && result == null) {
                return null;
            }
        }
        discard();
        baseline = true;
        retryAt = now;
        return unavailable();
    }

    private void establishBaseline(long now, LongSupplier clock) {
        if (round == null && now - retryAt >= 0) {
            round = lane.start(now, clock, true, false);
        }
        if (round == null) {
            return;
        }
        var result = round.result;
        if (result != null && !round.expired(result.finished())) {
            baseline = false;
            nextSample = result.finished() + PERIOD;
            round = null;
        } else if (round.expired(now)) {
            retryAt = round.start + PERIOD;
            discard();
        }
    }

    private String unavailable() throws IOException {
        return report(Instant.now(), CpuSampler.Missing.READ_FAILED, MemorySampler.Missing.READ_FAILED);
    }

    private String report(Instant time, CpuSampler.Sample cpu, MemorySampler.Sample physical) throws IOException {
        require(pending.size() < 8 && sequence < Long.MAX_VALUE);
        pending.add(++sequence);
        return memory ? metric(device, session, epoch, sequence, time, cpu, physical).toString()
                : metric(device, session, epoch, sequence, time, cpu).toString();
    }

    private void discard() {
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
        if (active) {
            long start = now.getAsLong();
            retryAt = start;
            nextSample = start + PERIOD;
            round = lane.start(start, now, true, false);
        }
    }
}
