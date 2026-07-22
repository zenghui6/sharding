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
 * ModShardingAlgorithm 单元测试
 */
class ModShardingAlgorithmTest {

    private ModShardingAlgorithm algorithm;
    private List<DataNode> targets;

    @BeforeEach
    void setUp() {
        algorithm = new ModShardingAlgorithm();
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
    void shouldRouteToCorrectShardByMod() {
        // 0 % 4 = 0 → t_order_0
        assertEquals("t_order_0",
                algorithm.doSharding(targets, Precise.of("user_id", 0L)));
        // 1 % 4 = 1 → t_order_1
        assertEquals("t_order_1",
                algorithm.doSharding(targets, Precise.of("user_id", 1L)));
        // 7 % 4 = 3 → t_order_3
        assertEquals("t_order_3",
                algorithm.doSharding(targets, Precise.of("user_id", 7L)));
        // 8 % 4 = 0 → t_order_0
        assertEquals("t_order_0",
                algorithm.doSharding(targets, Precise.of("user_id", 8L)));
    }

    @Test
    void shouldHandleNegativeValue() {
        // |-1| % 4 = 1 → t_order_1
        assertEquals("t_order_1",
                algorithm.doSharding(targets, Precise.of("user_id", -1L)));
    }

    @Test
    void shouldThrowWhenShardingCountNotConfigured() {
        ModShardingAlgorithm algo = new ModShardingAlgorithm();
        assertThrows(IllegalArgumentException.class, () -> algo.init(new Properties()));
    }

    @Test
    void shouldReturnType() {
        assertEquals("MOD", algorithm.getType());
    }
}
