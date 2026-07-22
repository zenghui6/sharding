package com.sharding.spi.builtin;

import com.sharding.config.DataNode;
import com.sharding.spi.PreciseShardingAlgorithm;
import com.sharding.spi.ShardingValue.Precise;
import groovy.lang.Binding;
import groovy.lang.GroovyShell;

import java.util.Collection;
import java.util.Properties;

/**
 * 行表达式分片算法 — 用 Groovy 表达式计算目标分片
 *
 * <p>配置 props 中需指定 algorithm-expression，如：
 * "t_order_${user_id % 4}"。表达式中的变量名即分片键列名。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public class InlineShardingAlgorithm implements PreciseShardingAlgorithm<Comparable<?>> {

    private String algorithmExpression;

    @Override
    public String getType() {
        return "INLINE";
    }

    @Override
    public void init(Properties props) {
        algorithmExpression = props.getProperty("algorithm-expression");
        if (algorithmExpression == null) {
            throw new IllegalArgumentException("INLINE 算法需要配置 algorithm-expression 属性");
        }
    }

    @Override
    public String doSharding(Collection<DataNode> availableTargets, Precise<Comparable<?>> shardingValue) {
        Binding binding = new Binding();
        binding.setVariable(shardingValue.getColumn(), shardingValue.getValue());
        GroovyShell shell = new GroovyShell(binding);
        // 如果表达式不是以引号开头，包裹成 GString 以支持 ${} 插值
        String expression = algorithmExpression.trim();
        if (!expression.startsWith("\"") && !expression.startsWith("'")) {
            expression = "\"" + expression + "\"";
        }
        Object result = shell.evaluate(expression);
        return result.toString();
    }
}
