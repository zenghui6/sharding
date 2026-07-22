package com.sharding.engine.merge;

/**
 * 归并策略类型
 *
 * @author spec
 * @since 2026-07-21
 */
public enum MergeStrategy {

    /** 流式归并 — 多路归并排序，使用 PriorityQueue */
    STREAM,

    /** 迭代归并 — 顺序拼接各分片结果 */
    ITERATION
}
