package com.sharding.config;

import groovy.lang.GroovyShell;

import java.util.ArrayList;
import java.util.List;

/**
 * 行表达式解析器 — 展开 Groovy 风格的 ${...} 表达式
 *
 * <p>如 "ds_${0..1}.t_order_${0..3}" 展开为：
 * ds_0.t_order_0, ds_0.t_order_1, ds_0.t_order_2, ds_0.t_order_3,
 * ds_1.t_order_0, ds_1.t_order_1, ds_1.t_order_2, ds_1.t_order_3</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class InlineExpressionParser {

    private InlineExpressionParser() {
    }

    /**
     * 展开行表达式
     *
     * @param expression 行表达式，如 "ds_${0..1}.t_order_${0..3}"
     * @return 展开后的字符串列表
     */
    public static List<String> expand(String expression) {
        if (expression == null || expression.isEmpty()) {
            return new ArrayList<>();
        }
        // 将表达式转换为 Groovy GString 并求值
        // ds_${0..1}.t_order_${0..3} → "ds_${0..1}.t_order_${0..3}"
        // Groovy 的 0..1 是范围，会展开为 0,1
        // GString 插值会将 ${0..1} 替换为展开后的值列表
        // 但 GroovyShell 不会自动展开，需要用 .collect{} 或 cross product

        // 找到所有 ${...} 表达式
        List<String> segments = splitByPlaceholder(expression);
        return expandCombinations(segments);
    }

    /**
     * 将表达式按 ${...} 占位符分割
     *
     * 如 "ds_${0..1}.t_order_${0..3}" → ["ds_", "${0..1}", ".t_order_", "${0..3}"]
     */
    private static List<String> splitByPlaceholder(String expression) {
        List<String> segments = new ArrayList<>();
        int start = 0;
        int depth = 0;
        StringBuilder current = new StringBuilder();

        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == '$' && i + 1 < expression.length() && expression.charAt(i + 1) == '{') {
                if (current.length() > 0) {
                    segments.add(current.toString());
                    current = new StringBuilder();
                }
                // 找到匹配的 }
                int j = i + 2;
                while (j < expression.length() && expression.charAt(j) != '}') {
                    j++;
                }
                segments.add(expression.substring(i, j + 1)); // ${...}
                i = j;
            } else {
                current.append(c);
            }
        }
        if (current.length() > 0) {
            segments.add(current.toString());
        }
        return segments;
    }

    /**
     * 递归展开所有占位符的组合
     */
    private static List<String> expandCombinations(List<String> segments) {
        List<String> result = new ArrayList<>();
        result.add("");
        for (String segment : segments) {
            if (segment.startsWith("${") && segment.endsWith("}")) {
                // 这是一个占位符，需要展开
                String groovyExpr = segment.substring(2, segment.length() - 1);
                List<String> expanded = evaluateGroovyRange(groovyExpr);
                List<String> newResult = new ArrayList<>();
                for (String prefix : result) {
                    for (String value : expanded) {
                        newResult.add(prefix + value);
                    }
                }
                result = newResult;
            } else {
                // 普通文本，直接追加
                List<String> newResult = new ArrayList<>();
                for (String prefix : result) {
                    newResult.add(prefix + segment);
                }
                result = newResult;
            }
        }
        return result;
    }

    /**
     * 用 Groovy 求值范围表达式
     *
     * 如 "0..3" → [0, 1, 2, 3]
     * 如 "0..1" → [0, 1]
     */
    @SuppressWarnings("unchecked")
    private static List<String> evaluateGroovyRange(String expression) {
        GroovyShell shell = new GroovyShell();
        Object result = shell.evaluate("(" + expression + ").toList()");
        List<String> values = new ArrayList<>();
        if (result instanceof List) {
            for (Object item : (List<Object>) result) {
                values.add(item.toString());
            }
        } else {
            values.add(result.toString());
        }
        return values;
    }
}
