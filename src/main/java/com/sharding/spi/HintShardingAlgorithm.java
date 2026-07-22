package com.sharding.spi;

import com.sharding.config.DataNode;
import com.sharding.spi.ShardingValue.Hint;

import java.util.Collection;

/**
 * Hint 分片算法 — 强制路由，值来自 HintManager 而非 SQL
 *
 * @author spec
 * @since 2026-07-21
 */
public interface HintShardingAlgorithm extends TypedSPI {

    /**
     * 根据 Hint 值计算目标分片集合
     *
     * @param availableTargets 可用的数据节点列表
     * @param shardingValue Hint 分片值
     * @return 目标物理表名集合
     */
    Collection<String> doSharding(Collection<DataNode> availableTargets, Hint shardingValue);
}
