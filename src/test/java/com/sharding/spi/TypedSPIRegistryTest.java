package com.sharding.spi;

import com.sharding.spi.builtin.ModShardingAlgorithm;
import com.sharding.spi.builtin.SnowflakeKeyGenerator;
import org.junit.jupiter.api.Test;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TypedSPIRegistry 单元测试
 */
class TypedSPIRegistryTest {

    @Test
    void shouldLoadBuiltinAlgorithmByType() {
        Properties props = new Properties();
        props.setProperty("sharding-count", "4");

        PreciseShardingAlgorithm<?> algo = TypedSPIRegistry.newInstance(
                PreciseShardingAlgorithm.class, "MOD", props);

        assertNotNull(algo);
        assertTrue(algo instanceof ModShardingAlgorithm);
        assertEquals("MOD", algo.getType());
    }

    @Test
    void shouldLoadBuiltinKeyGeneratorByType() {
        Properties props = new Properties();
        props.setProperty("worker-id", "0");

        KeyGenerator generator = TypedSPIRegistry.newInstance(
                KeyGenerator.class, "SNOWFLAKE", props);

        assertNotNull(generator);
        assertTrue(generator instanceof SnowflakeKeyGenerator);
    }

    @Test
    void shouldLoadByFullClassName() {
        Properties props = new Properties();
        props.setProperty("sharding-count", "2");

        PreciseShardingAlgorithm<?> algo = TypedSPIRegistry.newInstance(
                PreciseShardingAlgorithm.class,
                "com.sharding.spi.builtin.ModShardingAlgorithm",
                props);

        assertNotNull(algo);
        assertTrue(algo instanceof ModShardingAlgorithm);
    }

    @Test
    void shouldThrowForUnknownType() {
        Properties props = new Properties();
        assertThrows(RuntimeException.class, () ->
                TypedSPIRegistry.newInstance(PreciseShardingAlgorithm.class, "UNKNOWN_TYPE", props));
    }

    @Test
    void shouldThrowForEmptyType() {
        assertThrows(RuntimeException.class, () ->
                TypedSPIRegistry.newInstance(PreciseShardingAlgorithm.class, "", null));
    }
}
