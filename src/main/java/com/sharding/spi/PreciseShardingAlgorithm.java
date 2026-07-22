package com.sharding.spi;

import com.sharding.config.DataNode;
import com.sharding.spi.ShardingValue.Precise;

import java.util.Collection;

/**
 * 精确分片算法 — 处理 = 和 IN 条件
 *
 * <p>路由引擎从 SQL WHERE 中提取 = / IN 条件的分片键值后，
 * 调用此算法计算目标物理分片。</p>
 *
 * @author spec
 * @since 2026-07-21
 * @param <T> 分片键值类型
 */
public interface PreciseShardingAlgorithm<T extends Comparable<?>> extends TypedSPI {

    /**
     * 根据精确分片值计算目标分片
     *
     * @param availableTargets 可用的数据节点列表
     * @param shardingValue 分片键值（= 单值或 IN 多值）
     * @return 目标物理表名
     */
    String doSharding(Collection<DataNode> availableTargets, Precise<T> shardingValue);
}
