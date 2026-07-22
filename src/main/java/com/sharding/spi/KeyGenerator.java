package com.sharding.spi;

/**
 * 主键生成器接口
 *
 * <p>分片场景下每个物理库的 auto_increment 从 1 开始，
 * 不同库会产生重复主键。此接口提供全局唯一主键生成能力。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public interface KeyGenerator extends TypedSPI {

    /**
     * 生成全局唯一主键
     *
     * @return 主键值，Snowflake 实现返回 Long
     */
    Comparable<?> generateKey();
}
