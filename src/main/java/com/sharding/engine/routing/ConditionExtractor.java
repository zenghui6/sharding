package com.sharding.engine.routing;

import com.alibaba.druid.sql.ast.SQLExpr;
import com.alibaba.druid.sql.ast.expr.SQLBetweenExpr;
import com.alibaba.druid.sql.ast.expr.SQLBinaryOpExpr;
import com.alibaba.druid.sql.ast.expr.SQLBinaryOperator;
import com.alibaba.druid.sql.ast.expr.SQLCharExpr;
import com.alibaba.druid.sql.ast.expr.SQLIdentifierExpr;
import com.alibaba.druid.sql.ast.expr.SQLInListExpr;
import com.alibaba.druid.sql.ast.expr.SQLIntegerExpr;
import com.alibaba.druid.sql.ast.expr.SQLPropertyExpr;
import com.alibaba.druid.sql.ast.expr.SQLValuableExpr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * WHERE 条件提取器 — 从 Druid AST 中提取分片键条件
 *
 * <p>遍历 WHERE 子句的 AST，找出形如 column = value、column IN (...)、
 * column BETWEEN ... AND ... 的条件，按列名分组返回。
 * 仅处理 AND 连接的条件，OR 不展开。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class ConditionExtractor {

    private ConditionExtractor() {
    }

    /**
     * 条件类型
     */
    public enum Operator {
        EQ, IN, BETWEEN, GT, LT, GE, LE
    }

    /**
     * 单个条件
     */
    public static final class Condition {
        private final String column;
        private final Operator operator;
        private final Object value;
        private final Collection<Object> values;
        private final Object lower;
        private final Object upper;

        private Condition(String column, Operator operator, Object value,
                          Collection<Object> values, Object lower, Object upper) {
            this.column = column;
            this.operator = operator;
            this.value = value;
            this.values = values;
            this.lower = lower;
            this.upper = upper;
        }

        static Condition eq(String column, Object value) {
            return new Condition(column, Operator.EQ, value, null, null, null);
        }

        static Condition in(String column, Collection<Object> values) {
            return new Condition(column, Operator.IN, null, values, null, null);
        }

        static Condition between(String column, Object lower, Object upper) {
            return new Condition(column, Operator.BETWEEN, null, null, lower, upper);
        }

        static Condition comparison(String column, Operator op, Object value) {
            return new Condition(column, op, value, null, null, null);
        }

        public String getColumn() { return column; }
        public Operator getOperator() { return operator; }
        public Object getValue() { return value; }
        public Collection<Object> getValues() {
            return values == null ? Collections.emptyList() : values;
        }
        public Object getLower() { return lower; }
        public Object getUpper() { return upper; }

        public boolean isPrecise() {
            return operator == Operator.EQ || operator == Operator.IN;
        }

        public boolean isRange() {
            return operator == Operator.BETWEEN
                    || operator == Operator.GT
                    || operator == Operator.LT
                    || operator == Operator.GE
                    || operator == Operator.LE;
        }
    }

    /**
     * 从 WHERE 表达式中提取所有条件，按列名分组
     *
     * @param where WHERE 子句的 AST（可为 null）
     * @return 列名 → 条件列表
     */
    public static Map<String, List<Condition>> extract(SQLExpr where) {
        Map<String, List<Condition>> conditions = new HashMap<>();
        if (where != null) {
            walk(where, conditions);
        }
        return conditions;
    }

    /**
     * 递归遍历 AST 节点
     */
    private static void walk(SQLExpr expr, Map<String, List<Condition>> conditions) {
        if (expr instanceof SQLBinaryOpExpr) {
            SQLBinaryOpExpr binary = (SQLBinaryOpExpr) expr;
            SQLBinaryOperator op = binary.getOperator();

            if (op == SQLBinaryOperator.BooleanAnd) {
                // AND 连接：递归处理两侧
                walk(binary.getLeft(), conditions);
                walk(binary.getRight(), conditions);
            } else if (op == SQLBinaryOperator.Equality) {
                // column = value
                addComparisonCondition(binary, conditions, Operator.EQ);
            } else if (op == SQLBinaryOperator.GreaterThan) {
                addComparisonCondition(binary, conditions, Operator.GT);
            } else if (op == SQLBinaryOperator.LessThan) {
                addComparisonCondition(binary, conditions, Operator.LT);
            } else if (op == SQLBinaryOperator.GreaterThanOrEqual) {
                addComparisonCondition(binary, conditions, Operator.GE);
            } else if (op == SQLBinaryOperator.LessThanOrEqual) {
                addComparisonCondition(binary, conditions, Operator.LE);
            }
        } else if (expr instanceof SQLInListExpr) {
            SQLInListExpr inList = (SQLInListExpr) expr;
            String column = extractColumnName(inList.getExpr());
            if (column != null) {
                List<Object> values = new ArrayList<>();
                for (SQLExpr item : inList.getTargetList()) {
                    Object val = extractValue(item);
                    if (val != null) {
                        values.add(val);
                    }
                }
                conditions.computeIfAbsent(column, k -> new ArrayList<>())
                        .add(Condition.in(column, values));
            }
        } else if (expr instanceof SQLBetweenExpr) {
            SQLBetweenExpr between = (SQLBetweenExpr) expr;
            String column = extractColumnName(between.getTestExpr());
            if (column != null) {
                Object lower = extractValue(between.getBeginExpr());
                Object upper = extractValue(between.getEndExpr());
                conditions.computeIfAbsent(column, k -> new ArrayList<>())
                        .add(Condition.between(column, lower, upper));
            }
        }
    }

    /**
     * 处理比较操作（=, >, <, >=, <=）
     */
    private static void addComparisonCondition(SQLBinaryOpExpr binary,
                                                Map<String, List<Condition>> conditions,
                                                Operator operator) {
        String column = extractColumnName(binary.getLeft());
        if (column == null) {
            // 尝试右侧（可能 column 在右边）
            column = extractColumnName(binary.getRight());
            if (column == null) {
                return;
            }
            // 翻转操作符
            Object value = extractValue(binary.getLeft());
            if (value != null) {
                Operator flipped = flipOperator(operator);
                conditions.computeIfAbsent(column, k -> new ArrayList<>())
                        .add(Condition.comparison(column, flipped, value));
            }
            return;
        }
        Object value = extractValue(binary.getRight());
        if (value != null) {
            conditions.computeIfAbsent(column, k -> new ArrayList<>())
                    .add(Condition.comparison(column, operator, value));
        }
    }

    private static Operator flipOperator(Operator op) {
        switch (op) {
            case GT: return Operator.LT;
            case LT: return Operator.GT;
            case GE: return Operator.LE;
            case LE: return Operator.GE;
            default: return op;
        }
    }

    /**
     * 从 AST 节点提取列名
     *
     * @return 列名（小写），不是列则返回 null
     */
    static String extractColumnName(SQLExpr expr) {
        if (expr instanceof SQLIdentifierExpr) {
            return ((SQLIdentifierExpr) expr).getName().toLowerCase();
        }
        if (expr instanceof SQLPropertyExpr) {
            // table.column 格式，只取列名
            return ((SQLPropertyExpr) expr).getName().toLowerCase();
        }
        return null;
    }

    /**
     * 从 AST 节点提取字面值
     *
     * @return 值，不是字面值则返回 null
     */
    @SuppressWarnings("unchecked")
    static <T> T extractValue(SQLExpr expr) {
        // SQLIntegerExpr 必须在 SQLValuableExpr 之前检查，
        // 确保整数始终返回 Long（避免 Integer/Long 类型不匹配）
        if (expr instanceof SQLIntegerExpr) {
            Number num = ((SQLIntegerExpr) expr).getNumber();
            return (T) Long.valueOf(num.longValue());
        }
        if (expr instanceof SQLValuableExpr) {
            return (T) ((SQLValuableExpr) expr).getValue();
        }
        if (expr instanceof SQLCharExpr) {
            return (T) ((SQLCharExpr) expr).getText();
        }
        return null;
    }
}
