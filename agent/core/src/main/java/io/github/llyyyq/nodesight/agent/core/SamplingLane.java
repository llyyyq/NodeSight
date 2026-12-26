package io.github.llyyyq.nodesight.agent.core;

import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** 工作位跨连接复用，结果只属于发起读取的轮次。 */
final class SamplingLane {
    static final long BUDGET = TimeUnit.MILLISECONDS.toNanos(1500);
    private final CpuSampler cpu;
    private final MemorySampler memory;
    private final NetworkSampler network;
    private final DiskSampler disk;
    private final TcpSampler tcp;
    private final Slot<Result> core;
    private final Slot<DiskSampler.Sample> volume;
    private final Slot<TcpSampler.Sample> connections;
    private volatile Runnable wakeup;

    SamplingLane(CpuSampler cpu, MemorySampler memory, Executor executor) {
        this(cpu, memory, null, null, null, executor, null, null);
    }

    SamplingLane(CpuSampler cpu, MemorySampler memory, NetworkSampler network, DiskSampler disk,
                 TcpSampler tcp, Executor worker, Executor diskWorker, Executor tcpWorker) {
        this.cpu = cpu;
        this.memory = memory;
        this.network = network;
        this.disk = disk;
        this.tcp = tcp;
        core = new Slot<>(worker);
        volume = new Slot<>(diskWorker);
        connections = new Slot<>(tcpWorker);
    }

    void onIdle(Runnable wakeup) {
        this.wakeup = wakeup;
    }

    boolean busy() {
        return core.current.get() != null;
    }

    record Result(CpuSampler.Sample cpu, MemorySampler.Sample memory, NetworkSampler.Sample network) {}

    static final class Round<T> {
        final long start;
        volatile boolean cancelled;
        long finished;
        volatile T result;

        Round(long start) {
            this.start = start;
        }

        boolean expired(long now) {
            return now - start >= BUDGET;
        }

        T timely() {
            T published = result;
            return published != null && !expired(finished) ? published : null;
        }
    }

    private final class Slot<T> {
        private final Executor executor;
        private final AtomicReference<Round<T>> current = new AtomicReference<>();

        Slot(Executor executor) {
            this.executor = executor;
        }

        Round<T> start(long now, LongSupplier clock, Function<Round<T>, T> read) {
            var round = new Round<T>(now);
            if (!current.compareAndSet(null, round)) {
                return null;
            }
            try {
                executor.execute(() -> {
                    try {
                        if (current.get() != round || round.cancelled || round.expired(clock.getAsLong())) {
                            return;
                        }
                        T value = read.apply(round);
                        round.finished = clock.getAsLong();
                        round.result = value;
                    } finally {
                        if (current.compareAndSet(round, null)) {
                            var notifyIdle = wakeup;
                            if (notifyIdle != null) {
                                notifyIdle.run();
                            }
                        }
                    }
                });
            } catch (RuntimeException | Error failure) {
                current.compareAndSet(round, null);
                throw failure;
            }
            return round;
        }
    }

    Round<Result> start(long now, LongSupplier clock, boolean baseline, boolean includeMemory) {
        return start(now, clock, baseline ? Mode.BASELINE : Mode.REGULAR, includeMemory, false);
    }

    enum Mode { BASELINE, REGULAR, WAIT_CPU }

    Round<Result> start(long now, LongSupplier clock, Mode mode, boolean includeMemory, boolean includeNetwork) {
        boolean baseline = mode == Mode.BASELINE;
        return core.start(now, clock, round -> {
            if (baseline) {
                cpu.reset();
                if (includeNetwork) {
                    network.reset();
                }
            }
            var value = mode == Mode.WAIT_CPU ? CpuSampler.Missing.INVALID_INTERVAL
                    : safe(cpu::sample, CpuSampler.Missing.READ_FAILED);
            if (round.cancelled || round.expired(clock.getAsLong())) {
                return null;
            }
            var rates = includeNetwork ? safe(network::sample, NO_RATES) : null;
            if (round.cancelled || round.expired(clock.getAsLong())) {
                return null;
            }
            var physical = !baseline && includeMemory ? safe(memory::sample, MemorySampler.Missing.READ_FAILED) : null;
            return new Result(value, physical, rates);
        });
    }

    static final NetworkSampler.Sample NO_RATES = new NetworkSampler.Sample(
            NetworkSampler.Missing.READ_FAILED, NetworkSampler.Missing.READ_FAILED);

    Round<DiskSampler.Sample> disk(long now, LongSupplier clock) {
        return volume.start(now, clock, round -> safe(disk::sample, DiskSampler.Missing.READ_FAILED));
    }

    Round<TcpSampler.Sample> tcp(long now, LongSupplier clock) {
        return connections.start(now, clock, round -> safe(tcp::sample, TcpSampler.Missing.READ_FAILED));
    }

    private static <T> T safe(Supplier<T> read, T missing) {
        try {
            return read.get();
        } catch (RuntimeException failure) {
            return missing;
        }
    }
}
