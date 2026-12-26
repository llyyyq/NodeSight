package io.github.llyyyq.nodesight.agent.core;

import java.time.Instant;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/** 跨连接共用一个工作位。旧读取未返回时不排队，也不替换线程。 */
final class SamplingLane {
    static final long BUDGET = TimeUnit.MILLISECONDS.toNanos(1500);
    private final AtomicReference<Round> current = new AtomicReference<>();
    private final CpuSampler cpu;
    private final MemorySampler memory;
    private final Executor executor;
    private volatile Runnable wakeup;

    SamplingLane(CpuSampler cpu, MemorySampler memory, Executor executor) {
        this.cpu = cpu;
        this.memory = memory;
        this.executor = executor;
    }

    void onIdle(Runnable wakeup) {
        this.wakeup = wakeup;
    }

    boolean busy() {
        return current.get() != null;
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
        var round = new Round(now);
        if (!current.compareAndSet(null, round)) {
            return null;
        }
        Runnable task = () -> {
            try {
                if (round.cancelled || round.expired(clock.getAsLong())) {
                    return;
                }
                if (baseline) {
                    cpu.reset();
                }
                CpuSampler.Sample value;
                try {
                    value = cpu.sample();
                } catch (RuntimeException failure) {
                    value = CpuSampler.Missing.READ_FAILED;
                }
                if (round.cancelled || round.expired(clock.getAsLong())) {
                    return;
                }
                MemorySampler.Sample physical = null;
                if (!baseline && includeMemory) {
                    try {
                        physical = memory.sample();
                    } catch (RuntimeException failure) {
                        physical = MemorySampler.Missing.READ_FAILED;
                    }
                }
                round.result = new Result(clock.getAsLong(), Instant.now(), value, physical);
            } finally {
                current.compareAndSet(round, null);
                // 旧任务释放时唤醒当前连接，结果仍只属于投递它的轮次。
                var notifyIdle = wakeup;
                if (notifyIdle != null) {
                    notifyIdle.run();
                }
            }
        };
        try {
            executor.execute(task);
        } catch (RuntimeException | Error failure) {
            // 同步执行器可能已运行完任务，不释放后来投递的工作位。
            current.compareAndSet(round, null);
            throw failure;
        }
        return round;
    }
}
