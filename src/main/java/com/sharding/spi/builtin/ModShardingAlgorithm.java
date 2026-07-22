package com.sharding.spi.builtin;

import com.sharding.config.DataNode;
import com.sharding.spi.PreciseShardingAlgorithm;
import com.sharding.spi.ShardingValue.Precise;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Properties;

/**
 * 取模分片算法 — value % sharding-count 计算目标分片
 *
 * <p>最常用的精确分片算法。配置 props 中需指定 sharding-count（分片总数）。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public class ModShardingAlgorithm implements PreciseShardingAlgorithm<Long> {

    private int shardingCount;

    @Override
    public String getType() {
        return "MOD";
    }

    @Override
    public void init(Properties props) {
        String count = props.getProperty("sharding-count");
        if (count == null) {
            throw new IllegalArgumentException("MOD 算法需要配置 sharding-count 属性");
        }
        shardingCount = Integer.parseInt(count);
    }

    @Override
    public String doSharding(Collection<DataNode> availableTargets, Precise<Long> shardingValue) {
        List<DataNode> targets = new ArrayList<>(availableTargets);
        long value = shardingValue.getValue();
        int index = (int) (Math.abs(value) % shardingCount);
        if (index >= targets.size()) {
            throw new IllegalStateException(
                    "分片索引 " + index + " 超出可用节点数量 " + targets.size());
        }
        return targets.get(index).getTableName();
    }
}
