package com.sharding.spi.builtin;

import com.sharding.config.DataNode;
import com.sharding.spi.ShardingValue.Precise;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HashModShardingAlgorithm 单元测试
 */
class HashModShardingAlgorithmTest {

    private HashModShardingAlgorithm algorithm;
    private List<DataNode> targets;

    @BeforeEach
    void setUp() {
        algorithm = new HashModShardingAlgorithm();
        Properties props = new Properties();
        props.setProperty("sharding-count", "4");
        algorithm.init(props);

        targets = Arrays.asList(
                new DataNode("ds_0", "t_order_0"),
                new DataNode("ds_0", "t_order_1"),
                new DataNode("ds_1", "t_order_2"),
                new DataNode("ds_1", "t_order_3")
        );
    }

    @Test
    void shouldRouteStringByHashCodeMod() {
        // "abc".hashCode() % 4
        int expectedIndex = Math.abs("abc".hashCode()) % 4;
        String expectedTable = targets.get(expectedIndex).getTableName();
        assertEquals(expectedTable,
                algorithm.doSharding(targets, Precise.of("name", "abc")));
    }

    @Test
    void shouldRouteSameValueToSameShard() {
        // 相同值应路由到同一个分片（幂等性）
        String result1 = algorithm.doSharding(targets, Precise.of("name", "test_user"));
        String result2 = algorithm.doSharding(targets, Precise.of("name", "test_user"));
        assertEquals(result1, result2);
    }

    @Test
    void shouldReturnType() {
        assertEquals("HASH_MOD", algorithm.getType());
    }
}
