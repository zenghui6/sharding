package com.sharding.spi.builtin;

import com.sharding.exception.ClockBackwardsException;
import com.sharding.spi.KeyGenerator;

import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 雪花算法主键生成器 — 64 位 long 型全局唯一 ID
 *
 * <p>结构：1 bit 符号位(0) + 41 bit 时间戳(ms) + 10 bit worker ID + 12 bit 序列号。
 * 纯内存计算，趋势递增，对 B+ 树插入友好。
 * 时钟回拨超阈值抛出 {@link ClockBackwardsException}。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public class SnowflakeKeyGenerator implements KeyGenerator {

    /** 起始时间戳（2020-01-01 00:00:00 UTC），用于减少时间戳位数消耗 */
    private static final long EPOCH = 1577836800000L;

    /** worker ID 位数 */
    private static final long WORKER_ID_BITS = 10L;

    /** 序列号位数 */
    private static final long SEQUENCE_BITS = 12L;

    /** 序列号掩码（0xFFF = 4095） */
    private static final long SEQUENCE_MASK = (1L << SEQUENCE_BITS) - 1;

    /** worker ID 最大值（1023） */
    private static final long MAX_WORKER_ID = (1L << WORKER_ID_BITS) - 1;

    /** worker ID 左移位数 */
    private static final long WORKER_ID_LEFT_SHIFT = SEQUENCE_BITS;

    /** 时间戳左移位数 */
    private static final long TIMESTAMP_LEFT_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS;

    /** 时钟回拨容忍阈值（毫秒） */
    private static final long CLOCK_BACKWARDS_THRESHOLD_MS = 10L;

    /** Worker ID，配置指定 */
    private long workerId;

    /** 上次生成时间戳 */
    private long lastTimestamp = -1L;

    /** 当前毫秒内序列号 */
    private final AtomicLong sequence = new AtomicLong(0L);

    @Override
    public String getType() {
        return "SNOWFLAKE";
    }

    @Override
    public void init(Properties props) {
        String workerIdStr = props.getProperty("worker-id");
        if (workerIdStr == null) {
            throw new IllegalArgumentException("SNOWFLAKE 生成器需要配置 worker-id 属性");
        }
        this.workerId = Long.parseLong(workerIdStr);
        if (workerId < 0 || workerId > MAX_WORKER_ID) {
            throw new IllegalArgumentException(
                    "worker-id 范围: 0-" + MAX_WORKER_ID + ", 实际: " + workerId);
        }
    }

    /**
     * 生成全局唯一主键
     *
     * @return 64 位 long 型 ID
     * @throws ClockBackwardsException 时钟回拨超阈值时抛出
     */
    @Override
    public synchronized Long generateKey() {
        long currentTimestamp = System.currentTimeMillis();

        // 时钟回拨检测
        if (currentTimestamp < lastTimestamp) {
            long backwardsMs = lastTimestamp - currentTimestamp;
            if (backwardsMs <= CLOCK_BACKWARDS_THRESHOLD_MS) {
                // 回拨幅度在阈值内，自旋等待追上
                currentTimestamp = tilNextMillis(lastTimestamp);
            } else {
                throw new ClockBackwardsException(
                        "时钟回拨 " + backwardsMs + "ms，超过阈值 " + CLOCK_BACKWARDS_THRESHOLD_MS + "ms");
            }
        }

        if (currentTimestamp == lastTimestamp) {
            // 同一毫秒内，序列号递增
            long seq = sequence.incrementAndGet() & SEQUENCE_MASK;
            if (seq == 0) {
                // 序列号溢出，等待下一毫秒
                currentTimestamp = tilNextMillis(lastTimestamp);
            }
        } else {
            // 新的毫秒，序列号归零
            sequence.set(0L);
        }

        lastTimestamp = currentTimestamp;

        return ((currentTimestamp - EPOCH) << TIMESTAMP_LEFT_SHIFT)
                | (workerId << WORKER_ID_LEFT_SHIFT)
                | (sequence.get() & SEQUENCE_MASK);
    }

    /**
     * 自旋等待到下一毫秒
     *
     * @param lastTimestamp 上次时间戳
     * @return 下一毫秒时间戳
     */
    private long tilNextMillis(long lastTimestamp) {
        long timestamp = System.currentTimeMillis();
        while (timestamp <= lastTimestamp) {
            timestamp = System.currentTimeMillis();
        }
        return timestamp;
    }
}
