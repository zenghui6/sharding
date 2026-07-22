package com.sharding.spi.builtin;

import com.sharding.config.DataNode;
import com.sharding.spi.PreciseShardingAlgorithm;
import com.sharding.spi.ShardingValue.Precise;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Properties;

/**
 * 哈希取模分片算法 — 先对分片键取 hash，再取模
 *
 * <p>适用于字符串等非数值类型分片键。
 * 配置 props 中需指定 sharding-count。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public class HashModShardingAlgorithm implements PreciseShardingAlgorithm<Comparable<?>> {

    private int shardingCount;

    @Override
    public String getType() {
        return "HASH_MOD";
    }

    @Override
    public void init(Properties props) {
        String count = props.getProperty("sharding-count");
        if (count == null) {
            throw new IllegalArgumentException("HASH_MOD 算法需要配置 sharding-count 属性");
        }
        shardingCount = Integer.parseInt(count);
    }

    @Override
    public String doSharding(Collection<DataNode> availableTargets, Precise<Comparable<?>> shardingValue) {
        List<DataNode> targets = new ArrayList<>(availableTargets);
        int hash = Math.abs(shardingValue.getValue().hashCode());
        int index = hash % shardingCount;
        if (index >= targets.size()) {
            throw new IllegalStateException(
                    "分片索引 " + index + " 超出可用节点数量 " + targets.size());
        }
        return targets.get(index).getTableName();
    }
}
