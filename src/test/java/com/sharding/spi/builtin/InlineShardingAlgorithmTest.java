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
 * InlineShardingAlgorithm 单元测试
 */
class InlineShardingAlgorithmTest {

    private InlineShardingAlgorithm algorithm;
    private List<DataNode> targets;

    @BeforeEach
    void setUp() {
        algorithm = new InlineShardingAlgorithm();
        Properties props = new Properties();
        props.setProperty("algorithm-expression", "t_order_${user_id % 4}");
        algorithm.init(props);

        targets = Arrays.asList(
                new DataNode("ds_0", "t_order_0"),
                new DataNode("ds_0", "t_order_1"),
                new DataNode("ds_1", "t_order_2"),
                new DataNode("ds_1", "t_order_3")
        );
    }

    @Test
    void shouldEvaluateExpressionAndReturnTableName() {
        assertEquals("t_order_0",
                algorithm.doSharding(targets, Precise.of("user_id", 4L)));
        assertEquals("t_order_1",
                algorithm.doSharding(targets, Precise.of("user_id", 5L)));
        assertEquals("t_order_2",
                algorithm.doSharding(targets, Precise.of("user_id", 6L)));
        assertEquals("t_order_3",
                algorithm.doSharding(targets, Precise.of("user_id", 7L)));
    }

    @Test
    void shouldSupportStringExpression() {
        InlineShardingAlgorithm strAlgo = new InlineShardingAlgorithm();
        Properties props = new Properties();
        props.setProperty("algorithm-expression", "'t_order_' + (name.hashCode() % 4)");
        strAlgo.init(props);

        String result = strAlgo.doSharding(targets, Precise.of("name", "test"));
        assertNotNull(result);
        assertTrue(result.startsWith("t_order_"));
    }

    @Test
    void shouldThrowWhenExpressionNotConfigured() {
        InlineShardingAlgorithm algo = new InlineShardingAlgorithm();
        assertThrows(IllegalArgumentException.class, () -> algo.init(new Properties()));
    }

    @Test
    void shouldReturnType() {
        assertEquals("INLINE", algorithm.getType());
    }
}
