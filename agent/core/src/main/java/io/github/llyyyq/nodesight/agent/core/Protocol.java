package io.github.llyyyq.nodesight.agent.core;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

final class Protocol {
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    static void require(boolean condition) throws IOException {
        if (!condition) {
            throw new IOException("Invalid agent message");
        }
    }

    static final class Incompatible extends IOException {}

    static long epoch(JsonNode node) throws IOException {
        var value = node.path("epoch");
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new Incompatible();
        }
        return value.longValue();
    }

    static JsonNode parse(String text) throws IOException {
        require(text.getBytes(StandardCharsets.UTF_8).length <= 4096);
        var node = JSON.readTree(text);
        var version = node.get("version");
        require(node.isObject());
        boolean metric = "metric.sample".equals(node.path("type").textValue());
        if (metric || version != null) {
            if (version == null || !version.isInt() || version.intValue() != (metric ? 2 : 1)) {
                throw new Incompatible();
            }
            if (metric) {
                epoch(node);
            }
        }
        return node;
    }

    static String field(JsonNode node, String name) throws IOException {
        String value = node.path(name).textValue();
        require(value != null && !value.isBlank());
        return value;
    }

    static JsonNode metric(String id, String session, long epoch, long sequence, Instant time,
                           CpuSampler.Sample cpu, MemorySampler.Sample memory) {
        var node = (com.fasterxml.jackson.databind.node.ObjectNode) metric(id, session, epoch, sequence, time, cpu);
        var metrics = node.withObject("/metrics");
        switch (memory) {
            case MemorySampler.Value(long total, long available) -> metrics
                    .put("memoryTotalBytes", total).put("memoryAvailableBytes", available);
            case MemorySampler.TotalOnly(long total) -> {
                metrics.put("memoryTotalBytes", total);
                node.withObject("/missingReasons").put("memoryAvailableBytes", "UNAVAILABLE");
            }
            case MemorySampler.Missing reason -> node.withObject("/missingReasons").put("memory",
                    reason == MemorySampler.Missing.DENIED ? "PERMISSION_DENIED" : "UNAVAILABLE");
        }
        return node;
    }

    static JsonNode metric(String id, String session, long epoch, long sequence, Instant time,
                           CpuSampler.Sample sample) {
        if (epoch <= 0 || sequence <= 0) {
            throw new IllegalArgumentException();
        }
        var node = JSON.createObjectNode().put("version", 2).put("type", "metric.sample")
                .put("deviceId", id).put("sessionId", session).put("epoch", epoch).put("sequence", sequence)
                .put("sampledAt", time.toString());
        var metrics = node.putObject("metrics");
        switch (sample) {
            case CpuSampler.Value(double value) -> {
                if (!(value >= 0 && value <= 100)) {
                    throw new IllegalArgumentException();
                }
                metrics.put("cpuPercent", value);
            }
            case CpuSampler.Missing reason -> node.putObject("missingReasons").put("cpuPercent", switch (reason) {
                case BASELINE, INVALID_INTERVAL -> "NO_INTERVAL";
                case DENIED -> "PERMISSION_DENIED";
                case UNSUPPORTED, READ_FAILED -> "UNAVAILABLE";
            });
        }
        return node;
    }
}
