package io.github.llyyyq.nodesight.center.telemetry;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.locks.Lock;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;

public interface MetricStore extends AutoCloseable {
    enum Result { STORED, DUPLICATE, CONFLICT, REPLAY, EXPIRED, DENIED }

    /** 事务内只能尝试获取设备提交锁，终检通过且提交完成才发布内存快照。 */
    Result append(CpuSample point, Lock commitLock, BooleanSupplier current, Runnable published) throws SQLException;

    List<CpuSample> history(String device, Instant from, Instant to) throws SQLException;

    int cleanup(int limit) throws SQLException;

    int pruneSessions(BiPredicate<String, String> active) throws SQLException;

    @Override
    void close() throws SQLException;
}
