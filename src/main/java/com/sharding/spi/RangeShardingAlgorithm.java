package com.sharding.spi;

import com.sharding.config.DataNode;
import com.sharding.spi.ShardingValue.Range;

import java.util.Collection;

/**
 * 范围分片算法 — 处理 BETWEEN、>、< 条件
 *
 * <p>路由引擎从 SQL WHERE 中提取 BETWEEN / > / < 条件的分片键区间后，
 * 调用此算法计算目标物理分片集合。</p>
 *
 * @author spec
 * @since 2026-07-21
 * @param <T> 分片键值类型
 */
public interface RangeShardingAlgorithm<T extends Comparable<?>> extends TypedSPI {

    /**
     * 根据范围分片值计算目标分片集合
     *
     * @param availableTargets 可用的数据节点列表
     * @param shardingValue 分片键区间
     * @return 目标物理表名集合
     */
    Collection<String> doSharding(Collection<DataNode> availableTargets, Range<T> shardingValue);
}
