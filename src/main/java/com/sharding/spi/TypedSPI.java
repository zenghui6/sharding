package com.sharding.spi;

import java.util.Properties;

/**
 * 可插拔 SPI 基接口 — 所有分片算法和主键生成器的父接口
 *
 * <p>提供类型注册（getType）和属性注入（init）的统一机制，
 * 由 {@link TypedSPIRegistry} 负责实例化和初始化。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public interface TypedSPI {

    /**
     * 内置实现的类型名，如 "MOD"、"SNOWFLAKE"
     *
     * @return 类型名，自定义实现返回 null（只能通过全限定类名使用）
     */
    String getType();

    /**
     * 系统在实例化后调用，注入配置中的 props
     *
     * @param props 配置属性，如 {"sharding-count": 4}
     */
    default void init(Properties props) {
    }
}
