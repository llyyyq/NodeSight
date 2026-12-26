package io.github.llyyyq.nodesight.agent.core;

import java.io.IOException;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static io.github.llyyyq.nodesight.agent.core.Protocol.*;

final class ReportSession {
    private static final long HEARTBEAT = TimeUnit.SECONDS.toNanos(10);
    private static final long PERIOD = CpuSampler.DEFAULT_PERIOD.toNanos();
    private final CpuSampler sampler;
    private final String device;
    private final String session;
    private final Set<Long> pending = new HashSet<>();
    private long sequence;
    private long nextBeat;
    private long nextSample;
    private boolean waiting;
    private boolean active;

    ReportSession(String device, String welcome, CpuSampler sampler, long now) throws IOException {
        var node = parse(welcome);
        require("connected".equals(field(node, "type")) && device.equals(field(node, "deviceId")));
        session = field(node, "sessionId");
        require(UUID.fromString(session).toString().equals(session));
        this.device = device;
        this.sampler = sampler;
        sampler.reset();
        nextBeat = now;
    }

    long delay(long now) {
        return active ? Math.min(nextBeat - now, nextSample - now) : nextBeat - now;
    }

    String next(long now) throws IOException {
        if (now - nextBeat >= 0) {
            require(!waiting);
            waiting = true;
            nextBeat = now + HEARTBEAT;
            return JSON.createObjectNode().put("type", "heartbeat").put("deviceId", device)
                    .put("sessionId", session).toString();
        }
        if (!active || now - nextSample < 0) {
            return null;
        }
        require(pending.size() < 8 && sequence < Long.MAX_VALUE);
        nextSample = now + PERIOD;
        var value = sampler.sample();
        pending.add(++sequence);
        return metric(device, session, sequence, Instant.now(), value).toString();
    }

    void receive(String text, long now) throws IOException {
        var node = parse(text);
        switch (field(node, "type")) {
            case "heartbeatAck" -> {
                require(waiting);
                waiting = false;
                switch (field(node, "state")) {
                    case "ACTIVE" -> {
                        if (!active) {
                            sampler.reset();
                            sampler.sample();
                            nextSample = now + PERIOD;
                            active = true;
                        }
                    }
                    case "PAUSED" -> pause();
                    default -> throw new IOException();
                }
            }
            case "metricAck" -> {
                var number = node.path("sequence");
                require(session.equals(field(node, "sessionId")) && number.isIntegralNumber()
                        && number.canConvertToLong() && pending.remove(number.longValue()));
                String status = field(node, "status");
                switch (status) {
                    case "PAUSED" -> pause();
                    case "ACCEPTED", "DUPLICATE", "STALE_EXPIRED", "BUSY" -> { }
                    case "CONFLICT", "STORAGE_ERROR" -> System.err.println("CPU " + status);
                    default -> throw new IOException();
                }
            }
            default -> throw new IOException();
        }
    }

    private void pause() {
        active = false;
        sampler.reset();
    }
}
