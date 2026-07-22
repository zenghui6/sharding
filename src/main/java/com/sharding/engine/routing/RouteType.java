package com.sharding.engine.routing;

/**
 * 路由类型
 *
 * @author spec
 * @since 2026-07-21
 */
public enum RouteType {

    /** 精确路由 — 根据分片键条件路由到特定分片 */
    PRECISE,

    /** 广播路由 — 无分片键条件，路由到所有分片 */
    BROADCAST
}
