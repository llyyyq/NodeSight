package io.github.llyyyq.nodesight.agent.core;

import java.time.Instant;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/** 跨连接共用一个工作位。旧读取未返回时不排队，也不替换线程。 */
final class SamplingLane {
    static final long BUDGET = TimeUnit.MILLISECONDS.toNanos(1500);
    private final AtomicBoolean busy = new AtomicBoolean();
    private final CpuSampler cpu;
    private final MemorySampler memory;
    private final Executor executor;

    SamplingLane(CpuSampler cpu, MemorySampler memory, Executor executor) {
        this.cpu = cpu;
        this.memory = memory;
        this.executor = executor;
    }

    record Result(long finished, Instant sampledAt, CpuSampler.Sample cpu, MemorySampler.Sample memory) {}

    // 每次投递独占一个结果槽，连接线程只持有当前会话、当前授权的最新一轮。
    static final class Round {
        final long start;
        volatile boolean cancelled;
        volatile Result result;

        Round(long start) {
            this.start = start;
        }

        boolean expired(long now) {
            return now - start >= BUDGET;
        }
    }

    Round start(long now, LongSupplier clock, boolean baseline, boolean includeMemory) {
        if (!busy.compareAndSet(false, true)) {
            return null;
        }
        var round = new Round(now);
        executor.execute(() -> {
            try {
                if (round.cancelled || round.expired(clock.getAsLong())) {
                    return;
                }
                if (baseline) {
                    cpu.reset();
                }
                var value = cpu.sample();
                if (round.cancelled || round.expired(clock.getAsLong())) {
                    return;
                }
                var physical = !baseline && includeMemory ? memory.sample() : null;
                round.result = new Result(clock.getAsLong(), Instant.now(), value, physical);
            } finally {
                busy.set(false);
            }
        });
        return round;
    }
}
