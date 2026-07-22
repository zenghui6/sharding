package com.sharding.exception;

/**
 * 分片中间件通用异常
 *
 * @author spec
 * @since 2026-07-21
 */
public class ShardingException extends RuntimeException {

    public ShardingException(String message) {
        super(message);
    }

    public ShardingException(String message, Throwable cause) {
        super(message, cause);
    }
}
