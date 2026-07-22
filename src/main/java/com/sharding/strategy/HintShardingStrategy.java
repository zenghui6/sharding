package com.sharding.strategy;

import com.sharding.config.DataNode;
import com.sharding.spi.HintShardingAlgorithm;
import com.sharding.spi.ShardingValue;

import java.util.Collection;
import java.util.List;

/**
 * Hint 分片策略 — 不分片键列名，值来自 HintManager
 *
 * @author spec
 * @since 2026-07-21
 */
public final class HintShardingStrategy implements ShardingStrategy {

    private final HintShardingAlgorithm hintAlgorithm;

    public HintShardingStrategy(HintShardingAlgorithm hintAlgorithm) {
        this.hintAlgorithm = hintAlgorithm;
    }

    @Override
    public String getShardingColumn() {
        return null;
    }

    @Override
    public Collection<String> doSharding(List<DataNode> availableTargets,
                                          ShardingValue.Precise<?> shardingValue) {
        // Hint 策略不通过 SQL WHERE 提取值，此方法不应被调用
        throw new UnsupportedOperationException("HintShardingStrategy 不支持通过 SQL WHERE 路由");
    }

    @Override
    public Collection<String> doSharding(List<DataNode> availableTargets,
                                          ShardingValue.Range<?> shardingValue) {
        throw new UnsupportedOperationException("HintShardingStrategy 不支持通过 SQL WHERE 路由");
    }

    /**
     * 根据 Hint 值执行路由
     *
     * @param availableTargets 可用数据节点
     * @param hintValue Hint 分片值
     * @return 目标表名集合
     */
    public Collection<String> doSharding(List<DataNode> availableTargets,
                                          ShardingValue.Hint hintValue) {
        return hintAlgorithm.doSharding(availableTargets, hintValue);
    }

    public HintShardingAlgorithm getHintAlgorithm() {
        return hintAlgorithm;
    }
}
