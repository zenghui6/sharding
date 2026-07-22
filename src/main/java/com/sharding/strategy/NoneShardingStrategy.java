package com.sharding.strategy;

import com.sharding.config.DataNode;
import com.sharding.spi.ShardingValue;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 无分片策略 — 不路由，广播到所有物理节点
 *
 * @author spec
 * @since 2026-07-21
 */
public final class NoneShardingStrategy implements ShardingStrategy {

    @Override
    public String getShardingColumn() {
        return null;
    }

    @Override
    public Collection<String> doSharding(List<DataNode> availableTargets,
                                          ShardingValue.Precise<?> shardingValue) {
        return broadcastAll(availableTargets);
    }

    @Override
    public Collection<String> doSharding(List<DataNode> availableTargets,
                                          ShardingValue.Range<?> shardingValue) {
        return broadcastAll(availableTargets);
    }

    private Collection<String> broadcastAll(List<DataNode> availableTargets) {
        Set<String> result = new LinkedHashSet<>();
        for (DataNode node : availableTargets) {
            result.add(node.getTableName());
        }
        return result;
    }
}
