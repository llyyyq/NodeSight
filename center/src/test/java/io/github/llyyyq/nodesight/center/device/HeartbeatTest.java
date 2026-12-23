package io.github.llyyyq.nodesight.center.device;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HeartbeatTest {
    private static final UUID SESSION = new UUID(0, 1);
    private static final UUID NEXT_SESSION = new UUID(0, 2);
    private final Heartbeat heartbeat = new Heartbeat(SESSION, Instant.EPOCH, 0);

    @Test
    void d02OnlineAt29999Milliseconds() {
        assertEquals(HeartbeatStatus.ONLINE, heartbeat.status(SESSION, 29_999_000_000L));
    }

    @Test
    void d02TimesOutAtExactlyThirtySeconds() {
        assertEquals(HeartbeatStatus.REPORT_TIMEOUT, heartbeat.status(SESSION, 30_000_000_000L));
    }

    @Test
    void d02RemainsTimedOutAfterThirtySeconds() {
        assertEquals(HeartbeatStatus.REPORT_TIMEOUT, heartbeat.status(SESSION, 30_000_000_001L));
    }

    @Test
    void d02ElapsedTimeSurvivesNanoTimeWraparound() {
        long start = Long.MAX_VALUE - 1_000_000_000L;
        var nearWrap = new Heartbeat(SESSION, Instant.EPOCH, start);

        assertEquals(HeartbeatStatus.ONLINE, nearWrap.status(SESSION, start + 29_999_999_999L));
        assertEquals(HeartbeatStatus.REPORT_TIMEOUT, nearWrap.status(SESSION, start + 30_000_000_000L));
    }

    @Test
    void d03EqualSessionIdsAreOnline() {
        assertEquals(HeartbeatStatus.ONLINE, heartbeat.status(new UUID(0, 1), 1));
    }

    @Test
    void d03ReplacementWaitsUntilTimeout() {
        assertEquals(HeartbeatStatus.WAITING_FOR_HEARTBEAT, heartbeat.status(NEXT_SESSION, 29_999_999_999L));
        assertEquals(HeartbeatStatus.REPORT_TIMEOUT, heartbeat.status(NEXT_SESSION, 30_000_000_000L));
    }

    @Test
    void d03DisconnectedSessionWaitsUntilTimeout() {
        assertEquals(HeartbeatStatus.WAITING_FOR_HEARTBEAT, heartbeat.status(null, 29_999_999_999L));
        assertEquals(HeartbeatStatus.REPORT_TIMEOUT, heartbeat.status(null, 30_000_000_000L));
    }
}
