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

final class ReportSession {
    private static final long HEARTBEAT = TimeUnit.SECONDS.toNanos(10);
    private static final long PERIOD = CpuSampler.DEFAULT_PERIOD.toNanos();
    private final CpuSampler sampler;
    private final MemorySampler memory;
    private final String device;
    private final String session;
    private final Set<Long> pending = new HashSet<>();
    private long sequence;
    private long nextBeat;
    private long nextSample;
    private boolean waiting;
    private boolean active;
    private boolean confirmed;
    private long epoch;
    private String state;

    ReportSession(Binding local, String welcome, CpuSampler sampler, MemorySampler memory, long now) throws IOException {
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
        this.memory = local.capabilities().contains("memory") ? memory : null;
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
        if (memory == null) {
            return metric(device, session, epoch, sequence, Instant.now(), value).toString();
        }
        var physical = memory.sample();
        return metric(device, session, epoch, sequence, Instant.now(), value, physical).toString();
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
        sampler.reset();
        if (active) {
            sampler.sample();
            nextSample = now.getAsLong() + PERIOD;
        }
    }
}
