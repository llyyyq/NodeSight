package io.github.llyyyq.nodesight.center.device;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static io.github.llyyyq.nodesight.center.device.DeviceAccess.MetricResult.*;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class MetricHealthTest {
    private final AtomicLong now = new AtomicLong();
    private final MetricHealth.Window window = new MetricHealth.Window(now::get, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

    @Test
    void d05CompletionWindowAndMostRecentOverwriteExpireIndependentlyEvenAcrossNanoWrap() {
        long start = Long.MAX_VALUE - 10;
        now.set(start);
        window.finish(ACCEPTED, start - 100);
        now.incrementAndGet();
        window.finish(DUPLICATE, start - 200);
        now.incrementAndGet();
        for (int i = 0; i < 1022; i++) {
            window.finish(CONFLICT, start);
        }
        assertFalse(window.snapshot(0, 0).truncated());
        window.finish(STALE_EXPIRED, start);
        window.finish(ACCEPTED, start);
        var full = window.snapshot(0, 0);
        assertEquals(1024, full.count());
        assertEquals(2, full.maxNanos());
        assertEquals(2, full.averageNanos());
        assertTrue(full.truncated());
        now.set(start + SECONDS.toNanos(60));
        assertTrue(window.snapshot(0, 0).truncated());
        now.incrementAndGet();
        assertFalse(window.snapshot(0, 0).truncated());
        assertEquals(1024, window.snapshot(0, 0).count());
        now.incrementAndGet();
        assertEquals(0, window.snapshot(0, 0).count());
    }

    @Test
    void d05NearestRankAndMaxUseRawNanosAndRetainRealZeros() {
        long second = SECONDS.toNanos(1);
        window.finish(DUPLICATE, -3 * second + 1);
        window.finish(CONFLICT, -second + 1);
        for (int i = 0; i < 18; i++) {
            window.finish(STALE_EXPIRED, 0);
        }
        var below = window.snapshot(7, 3);
        assertEquals(20, below.count());
        assertEquals(second - 1, below.p95Nanos());
        assertEquals((4 * second - 2) / 20.0, below.averageNanos());
        assertFalse(below.slow());
        assertFalse(below.backlog());
        assertTrue(window.snapshot(8, 3).backlog());
        assertTrue(window.snapshot(4, 4).backlog());
        window.finish(ACCEPTED, -second);
        assertEquals(second, window.snapshot(0, 0).p95Nanos());
        assertTrue(window.snapshot(0, 0).slow());
        now.set(SECONDS.toNanos(60));
        window.finish(ACCEPTED, now.get() - 3 * second);
        for (int i = 0; i < 19; i++) {
            window.finish(DUPLICATE, now.get());
        }
        var outlier = window.snapshot(0, 0);
        assertEquals(0, outlier.p95Nanos());
        assertEquals(3 * second, outlier.maxNanos());
        assertTrue(outlier.slow());
    }

    @Test
    void d05RefusalsAndFailuresDoNotCreateLatencyOrCommitTimes() {
        window.drop();
        window.finish(REJECTED, 0);
        window.finish(PAUSED, 0);
        window.finish(PERMIT_EXPIRED, 0);
        now.incrementAndGet();
        window.finish(STORAGE_ERROR, 0);
        now.set(SECONDS.toNanos(60) - 1);
        var recent = window.snapshot(0, 0);
        assertTrue(recent.recentDrop());
        assertTrue(recent.recentError());
        assertEquals(0, recent.count());
        assertNull(recent.committedAt());
        now.incrementAndGet();
        assertFalse(window.snapshot(0, 0).recentDrop());
        assertTrue(window.snapshot(0, 0).recentError());
        now.incrementAndGet();
        var expired = window.snapshot(0, 0);
        assertFalse(expired.recentError());
        assertEquals(1, expired.errors());
        assertEquals(1, expired.dropped());
    }
}
