package com.sharding.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * InlineExpressionParser 单元测试
 */
class InlineExpressionParserTest {

    @Test
    void shouldExpandSingleRange() {
        List<String> result = InlineExpressionParser.expand("ds_${0..3}");
        assertEquals(4, result.size());
        assertEquals("ds_0", result.get(0));
        assertEquals("ds_1", result.get(1));
        assertEquals("ds_2", result.get(2));
        assertEquals("ds_3", result.get(3));
    }

    @Test
    void shouldExpandTwoRanges() {
        List<String> result = InlineExpressionParser.expand("ds_${0..1}.t_order_${0..3}");
        assertEquals(8, result.size());
        assertEquals("ds_0.t_order_0", result.get(0));
        assertEquals("ds_0.t_order_1", result.get(1));
        assertEquals("ds_0.t_order_2", result.get(2));
        assertEquals("ds_0.t_order_3", result.get(3));
        assertEquals("ds_1.t_order_0", result.get(4));
        assertEquals("ds_1.t_order_1", result.get(5));
        assertEquals("ds_1.t_order_2", result.get(6));
        assertEquals("ds_1.t_order_3", result.get(7));
    }

    @Test
    void shouldReturnSingleValueForNoPlaceholder() {
        List<String> result = InlineExpressionParser.expand("ds_0.t_order_0");
        assertEquals(1, result.size());
        assertEquals("ds_0.t_order_0", result.get(0));
    }

    @Test
    void shouldHandleEmptyString() {
        List<String> result = InlineExpressionParser.expand("");
        assertTrue(result.isEmpty());
    }
}
