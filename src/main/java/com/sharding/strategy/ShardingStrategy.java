package com.sharding.strategy;

import com.sharding.config.DataNode;
import com.sharding.spi.ShardingValue;

import java.util.Collection;
import java.util.List;

/**
 * 分片策略接口 — 将分片键和算法组合
 *
 * <p>三种策略类型：Standard（标准）、Hint（强制路由）、None（广播）。
 * 路由引擎根据策略类型调用对应方法计算目标分片。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public interface ShardingStrategy {

    /**
     * 获取分片键列名
     *
     * @return 分片键列名，None 策略返回 null
     */
    String getShardingColumn();

    /**
     * 执行精确路由
     *
     * @param availableTargets 可用数据节点
     * @param shardingValue 精确分片值
     * @return 目标表名集合
     */
    Collection<String> doSharding(List<DataNode> availableTargets,
                                   ShardingValue.Precise<?> shardingValue);

    /**
     * 执行范围路由
     *
     * @param availableTargets 可用数据节点
     * @param shardingValue 范围分片值
     * @return 目标表名集合
     */
    Collection<String> doSharding(List<DataNode> availableTargets,
                                   ShardingValue.Range<?> shardingValue);
}
