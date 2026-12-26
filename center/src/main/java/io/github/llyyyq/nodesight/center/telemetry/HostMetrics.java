package io.github.llyyyq.nodesight.center.telemetry;

import java.util.Objects;

/** 可选能力为 null 表示未上报。已上报的能力必须给出读数或明确原因。 */
public record HostMetrics(Disk disk, Network network, Tcp tcp) {
    public static final HostMetrics NONE = new HostMetrics(null, null, null);

    public enum Missing { PERMISSION_DENIED, UNAVAILABLE }

    public record Disk(Long totalBytes, Long availableBytes, Missing missing) {
        public Disk {
            if (missing != null) {
                if (totalBytes != null || availableBytes != null) {
                    throw new IllegalArgumentException("Unexpected disk values");
                }
            } else if (totalBytes == null || totalBytes <= 0 || availableBytes == null
                    || availableBytes < 0 || availableBytes > totalBytes) {
                throw new IllegalArgumentException("Invalid disk capacity");
            }
        }
    }

    public record Tcp(Long established, Missing missing) {
        public Tcp {
            if ((established == null) == (missing == null) || established != null && established < 0) {
                throw new IllegalArgumentException("Invalid TCP count");
            }
        }
    }

    public record Rate(Double bytesPerSec, CpuSample.Missing missing) {
        public Rate {
            if ((bytesPerSec == null) == (missing == null)) {
                throw new IllegalArgumentException("Expected rate or missing reason");
            }
            if (bytesPerSec != null) {
                if (!Double.isFinite(bytesPerSec) || bytesPerSec < 0) {
                    throw new IllegalArgumentException("Invalid network rate");
                }
                if (bytesPerSec == 0) {
                    bytesPerSec = 0d;
                }
            }
        }
    }

    public record Network(Rate rx, Rate tx) {
        public Network {
            Objects.requireNonNull(rx);
            Objects.requireNonNull(tx);
        }
    }
}
