package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;

import java.nio.file.AccessDeniedException;

import static io.github.llyyyq.nodesight.agent.core.NetworkSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class NetworkSamplerTest {
    private enum Card implements Identity { FIRST, SECOND }

    private long now;
    private Reading current = row(0, 0);
    private RuntimeException failure;
    private final NetworkSampler sampler = new NetworkSampler(() -> {
        if (failure != null) {
            throw failure;
        }
        return current;
    }, () -> now);

    private Reading row(long rx, long tx) {
        return new Reading(Card.FIRST, new Octets(rx), new Octets(tx));
    }

    private Sample at(long nanos, Reading reading) {
        now = nanos;
        current = reading;
        return sampler.sample();
    }

    private Sample both(Missing reason) {
        return new Sample(reason, reason);
    }

    @Test
    void d02UsesActualElapsedTimeAndIndependentUnsignedDeltas() {
        assertEquals(both(Missing.BASELINE), at(0, row(Long.MAX_VALUE, 1)));
        assertEquals(new Sample(new Value(2), new Value(0)), at(500_000_000L, row(Long.MIN_VALUE, 1)));
        assertEquals(new Sample(Missing.RESET, new Value(3)), at(2_500_000_000L, row(1, 7)));
        assertEquals(new Sample(new Value(1.5), Missing.RESET), at(4_500_000_000L, row(4, 2)));
        assertEquals(new Sample(new Value(1), new Value(2)), at(5_500_000_000L, row(5, 4)));
    }

    @Test
    void d02MonotonicWrapAndInvalidIntervals() {
        assertEquals(both(Missing.BASELINE), at(Long.MAX_VALUE, row(0, 0)));
        var peak = at(Long.MIN_VALUE, row(-1, 1));
        assertTrue(((Value) peak.networkRxBytesPerSec()).bytesPerSec() > 1.8e28);
        assertEquals(new Value(1e9), peak.networkTxBytesPerSec());
        assertEquals(both(Missing.INVALID_INTERVAL), at(Long.MIN_VALUE, row(0, 2)));
        assertEquals(both(Missing.BASELINE), at(10, row(10, 10)));
        assertEquals(both(Missing.INVALID_INTERVAL), at(9, row(11, 11)));
        assertThrows(IllegalArgumentException.class, () -> new Value(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> new Value(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new Value(-1));
    }

    @Test
    void d02MissingResetsOnlyAffectedDirection() {
        at(0, row(0, 0));
        var partial = new Reading(Card.FIRST, Missing.DENIED, new Octets(6));
        assertEquals(new Sample(Missing.DENIED, new Value(6)), at(1_000_000_000L, partial));
        assertEquals(new Sample(Missing.BASELINE, new Value(1)), at(2_000_000_000L, row(9, 7)));
        assertEquals(new Sample(new Value(2), new Value(0)), at(3_000_000_000L, row(11, 7)));
    }

    @Test
    void d04ResetAndReplacementNeverRebind() {
        at(0, row(1, 1));
        sampler.reset();
        assertEquals(both(Missing.BASELINE), at(1, row(2, 2)));
        var other = new Reading(Card.SECOND, new Octets(999), new Octets(999));
        assertEquals(both(Missing.TARGET_CHANGED), at(2, other));
        sampler.reset();
        assertEquals(both(Missing.TARGET_CHANGED), at(3, other));
        assertEquals(both(Missing.BASELINE), at(4, row(3, 4)));
        failure = new IllegalStateException("private");
        assertEquals(both(Missing.READ_FAILED), sampler.sample());
        failure = null;
        assertEquals(both(Missing.BASELINE), at(6, row(6, 7)));
    }

    @Test
    void d02SelectionFailureCannotAdoptFutureCard() {
        var unavailable = new NetworkSampler(() -> {
            if (now == 0) {
                throw new AccessDeniedException("private");
            }
            return current;
        });
        now++;
        assertEquals(both(Missing.DENIED), unavailable.sample());
    }
}
