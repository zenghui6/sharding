package com.sharding.strategy;

import com.sharding.config.DataNode;
import com.sharding.spi.PreciseShardingAlgorithm;
import com.sharding.spi.RangeShardingAlgorithm;
import com.sharding.spi.ShardingValue;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 标准分片策略 — 分片键列名 + 精确算法（+ 可选范围算法）
 *
 * <p>路由引擎从 SQL WHERE 中提取该列的值，
 * 按条件类型（= / IN / BETWEEN / > / <）调用对应算法。
 * SQL 中无分片键条件时，广播到所有目标。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class StandardShardingStrategy implements ShardingStrategy {

    /** 分片键列名 */
    private final String shardingColumn;

    /** = / IN 时调用的精确分片算法 */
    private final PreciseShardingAlgorithm<?> preciseAlgorithm;

    /** BETWEEN / > / < 时调用的范围分片算法（可选） */
    private final RangeShardingAlgorithm<?> rangeAlgorithm;

    public StandardShardingStrategy(String shardingColumn,
                                     PreciseShardingAlgorithm<?> preciseAlgorithm,
                                     RangeShardingAlgorithm<?> rangeAlgorithm) {
        this.shardingColumn = shardingColumn;
        this.preciseAlgorithm = preciseAlgorithm;
        this.rangeAlgorithm = rangeAlgorithm;
    }

    @Override
    public String getShardingColumn() {
        return shardingColumn;
    }

    @SuppressWarnings("unchecked")
    @Override
    public Collection<String> doSharding(List<DataNode> availableTargets,
                                          ShardingValue.Precise<?> shardingValue) {
        Set<String> result = new LinkedHashSet<>();
        PreciseShardingAlgorithm algorithm = preciseAlgorithm;
        if (shardingValue.isSingleValue()) {
            // = 条件：单值精确路由
            result.add(algorithm.doSharding(availableTargets,
                    ShardingValue.Precise.of(shardingValue.getColumn(), shardingValue.getValue())));
        } else {
            // IN 条件：对每个值分别调用算法，合并结果
            for (Object value : shardingValue.getValues()) {
                result.add(algorithm.doSharding(availableTargets,
                        ShardingValue.Precise.of(shardingValue.getColumn(), (Comparable<?>) value)));
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    @Override
    public Collection<String> doSharding(List<DataNode> availableTargets,
                                          ShardingValue.Range<?> shardingValue) {
        if (rangeAlgorithm == null) {
            // 没有范围算法时，广播到所有节点
            return broadcastAll(availableTargets);
        }
        RangeShardingAlgorithm algorithm = rangeAlgorithm;
        return algorithm.doSharding(availableTargets,
                new ShardingValue.Range<>(shardingValue.getColumn(),
                        shardingValue.getLower(), shardingValue.getUpper()));
    }

    private Collection<String> broadcastAll(List<DataNode> availableTargets) {
        Set<String> result = new LinkedHashSet<>();
        for (DataNode node : availableTargets) {
            result.add(node.getTableName());
        }
        return result;
    }

    public PreciseShardingAlgorithm<?> getPreciseAlgorithm() {
        return preciseAlgorithm;
    }

    public RangeShardingAlgorithm<?> getRangeAlgorithm() {
        return rangeAlgorithm;
    }
}
