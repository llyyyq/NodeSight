package io.github.llyyyq.nodesight.center.telemetry;

/** 只有同一帧的完整读数才可计算使用率。NONE 表示未上报，不等同于读取失败。 */
public record Memory(Long totalBytes, Long availableBytes, Missing missing) {
    public enum Missing { PERMISSION_DENIED, UNAVAILABLE }

    public static final Memory NONE = new Memory(null, null, null);

    public Memory {
        if (totalBytes != null && totalBytes <= 0) {
            throw new IllegalArgumentException("Invalid memory total");
        }
        if (availableBytes != null) {
            if (totalBytes == null || availableBytes < 0 || availableBytes > totalBytes || missing != null) {
                throw new IllegalArgumentException("Invalid available memory");
            }
        } else if (totalBytes != null && missing == null) {
            throw new IllegalArgumentException("Missing available memory reason");
        }
    }

    public Double usedPercent() {
        return availableBytes == null ? null : (totalBytes - availableBytes) / (double) totalBytes * 100;
    }
}
