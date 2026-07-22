package com.sharding.spi.builtin;

import com.sharding.exception.ClockBackwardsException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SnowflakeKeyGenerator 单元测试
 */
class SnowflakeKeyGeneratorTest {

    private SnowflakeKeyGenerator keyGenerator;

    @BeforeEach
    void setUp() {
        keyGenerator = new SnowflakeKeyGenerator();
        Properties props = new Properties();
        props.setProperty("worker-id", "1");
        keyGenerator.init(props);
    }

    @Test
    void shouldGenerateUniqueIds() {
        Set<Long> ids = new HashSet<>();
        int count = 10000;
        for (int i = 0; i < count; i++) {
            Long id = keyGenerator.generateKey();
            assertTrue(ids.add(id), "生成重复 ID: " + id);
        }
        assertEquals(count, ids.size());
    }

    @Test
    void shouldBeTrendIncreasing() {
        long id1 = keyGenerator.generateKey();
        long id2 = keyGenerator.generateKey();
        assertTrue(id2 > id1, "ID 应趋势递增: " + id1 + " → " + id2);
    }

    @Test
    void shouldBeUniqueInConcurrent() throws InterruptedException {
        int threadCount = 10;
        int idsPerThread = 1000;
        Set<Long> ids = new HashSet<>();
        CountDownLatch latch = new CountDownLatch(threadCount);
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);

        for (int i = 0; i < threadCount; i++) {
            pool.submit(() -> {
                try {
                    for (int j = 0; j < idsPerThread; j++) {
                        synchronized (ids) {
                            ids.add(keyGenerator.generateKey());
                        }
                    }
                } finally {
                    latch.countDown();
                }
            });
        }

        latch.await();
        pool.shutdown();

        assertEquals(threadCount * idsPerThread, ids.size(), "并发生成的 ID 应全部唯一");
    }

    @Test
    void shouldThrowWhenWorkerIdOutOfRange() {
        SnowflakeKeyGenerator gen = new SnowflakeKeyGenerator();
        Properties props = new Properties();
        props.setProperty("worker-id", "1024"); // max is 1023
        assertThrows(IllegalArgumentException.class, () -> gen.init(props));
    }

    @Test
    void shouldThrowWhenWorkerIdNotConfigured() {
        SnowflakeKeyGenerator gen = new SnowflakeKeyGenerator();
        assertThrows(IllegalArgumentException.class, () -> gen.init(new Properties()));
    }

    @Test
    void shouldReturnType() {
        assertEquals("SNOWFLAKE", keyGenerator.getType());
    }
}
