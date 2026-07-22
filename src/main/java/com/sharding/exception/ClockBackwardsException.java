package com.sharding.exception;

/**
 * 时钟回拨异常 — Snowflake 检测到时钟回拨超阈值时抛出
 *
 * @author spec
 * @since 2026-07-21
 */
public class ClockBackwardsException extends ShardingException {

    public ClockBackwardsException(String message) {
        super(message);
    }
}
