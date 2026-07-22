package com.sharding.hint;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HintManager 单元测试
 */
class HintManagerTest {

    @AfterEach
    void tearDown() {
        HintManager manager = HintManager.get();
        if (manager != null) {
            manager.close();
        }
    }

    @Test
    void shouldStoreAndRetrieveHintValue() {
        HintManager manager = HintManager.getInstance();
        manager.addHintValue("t_order", 1L, 3L);

        assertEquals(2, manager.getHintValues("t_order").size());
        assertTrue(manager.getHintValues("t_order").contains(1L));
        assertTrue(manager.getHintValues("t_order").contains(3L));
    }

    @Test
    void shouldReturnEmptyForNonexistentTable() {
        HintManager manager = HintManager.getInstance();
        assertTrue(manager.getHintValues("nonexistent").isEmpty());
    }

    @Test
    void shouldBeThreadLocal() throws InterruptedException {
        HintManager.getInstance().addHintValue("t_order", 100L);

        Thread t = new Thread(() -> {
            // 新线程中 HintManager 应为空
            assertNull(HintManager.get());
            assertTrue(HintManager.getInstance().getHintValues("t_order").isEmpty());
        });
        t.start();
        t.join();

        // 主线程的值仍在
        assertEquals(1, HintManager.get().getHintValues("t_order").size());
    }

    @Test
    void shouldClearAfterClose() {
        HintManager manager = HintManager.getInstance();
        manager.addHintValue("t_order", 1L);
        manager.close();

        assertNull(HintManager.get());
    }
}
