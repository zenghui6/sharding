package com.sharding.engine.merge;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * 归并引擎 — 多路 ResultSet 归并
 *
 * <p>两种归并模式：
 * <ul>
 *   <li>流式归并（STREAM）：当 SQL 包含 ORDER BY 时，
 *       使用 PriorityQueue 对多个已排序的 ResultSet 做多路归并排序。</li>
 *   <li>迭代归并（ITERATION）：当 SQL 无 ORDER BY 时，
 *       顺序拼接各分片结果。</li>
 * </ul>
 * 分页通过 skip + take 计数器实现：
 * 先跳过 offset 行，再返回 rowCount 行。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class MergeEngine {

    /** 待归并的 ResultSet 列表 */
    private final List<ResultSet> resultSets;

    /** 归并上下文（排序 + 分页信息） */
    private final MergeContext context;

    public MergeEngine(List<ResultSet> resultSets, MergeContext context) {
        this.resultSets = resultSets;
        this.context = context;
    }

    /**
     * 创建归并后的行迭代器
     *
     * @return 行迭代器，每行是一个 Object[]（列值数组）
     * @throws SQLException 读取 ResultSet 时出错
     */
    public Iterator<Object[]> merge() throws SQLException {
        if (resultSets.isEmpty()) {
            return Collections.emptyIterator();
        }

        Iterator<Object[]> iterator;
        if (context.getMergeStrategy() == MergeStrategy.STREAM) {
            iterator = streamMerge();
        } else {
            iterator = iterationMerge();
        }

        // 应用分页：skip + take
        return applyPagination(iterator);
    }

    /**
     * 流式归并 — 使用 PriorityQueue 多路归并排序
     *
     * <p>每个 ResultSet 已按 ORDER BY 排序。
     * 取每个 ResultSet 的第一行放入优先队列，
     * 每次弹出最小行后，从该行所属的 ResultSet 取下一行入队。</p>
     */
    private Iterator<Object[]> streamMerge() throws SQLException {
        // 构建 ORDER BY 列的索引列表
        List<Integer> orderByIndexes = resolveColumnIndexes(resultSets.get(0),
                context.getOrderItems());

        // 比较器：按 ORDER BY 列比较
        Comparator<ResultSetRow> comparator = (a, b) -> {
            for (int i = 0; i < orderByIndexes.size(); i++) {
                int colIndex = orderByIndexes.get(i);
                MergeContext.OrderItem orderItem = context.getOrderItems().get(i);
                @SuppressWarnings("unchecked")
                Comparable<Object> valA = (Comparable<Object>) a.getValue(colIndex);
                @SuppressWarnings("unchecked")
                Comparable<Object> valB = (Comparable<Object>) b.getValue(colIndex);

                int cmp;
                if (valA == null && valB == null) {
                    cmp = 0;
                } else if (valA == null) {
                    cmp = -1;
                } else if (valB == null) {
                    cmp = 1;
                } else {
                    cmp = valA.compareTo(valB);
                }
                if (!orderItem.isAscending()) {
                    cmp = -cmp;
                }
                if (cmp != 0) {
                    return cmp;
                }
            }
            return 0;
        };

        PriorityQueue<ResultSetRow> queue = new PriorityQueue<>(comparator);

        // 初始化：取每个 ResultSet 的第一行入队
        for (int i = 0; i < resultSets.size(); i++) {
            ResultSet rs = resultSets.get(i);
            if (rs.next()) {
                queue.offer(new ResultSetRow(rs, i));
            }
        }

        return new Iterator<Object[]>() {
            @Override
            public boolean hasNext() {
                return !queue.isEmpty();
            }

            @Override
            public Object[] next() {
                ResultSetRow row = queue.poll();
                assert row != null;
                Object[] values = row.getValues();

                // 从同一 ResultSet 取下一行入队
                try {
                    ResultSet rs = row.getResultSet();
                    if (rs.next()) {
                        queue.offer(new ResultSetRow(rs, row.getSourceIndex()));
                    }
                } catch (SQLException e) {
                    throw new RuntimeException(e);
                }

                return values;
            }
        };
    }

    /**
     * 迭代归并 — 顺序拼接各分片结果
     */
    private Iterator<Object[]> iterationMerge() throws SQLException {
        List<Object[]> allRows = new ArrayList<>();
        for (ResultSet rs : resultSets) {
            while (rs.next()) {
                allRows.add(readRow(rs));
            }
        }
        return allRows.iterator();
    }

    /**
     * 应用分页 — skip offset 行，take rowCount 行
     */
    private Iterator<Object[]> applyPagination(Iterator<Object[]> iterator) {
        long skip = context.getOffset();
        long take = context.getRowCount();

        // 跳过 offset 行
        for (long i = 0; i < skip && iterator.hasNext(); i++) {
            iterator.next();
        }

        // 如果没有 LIMIT rowCount，直接返回
        if (take <= 0) {
            return iterator;
        }

        // 取 rowCount 行
        List<Object[]> result = new ArrayList<>();
        for (long i = 0; i < take && iterator.hasNext(); i++) {
            result.add(iterator.next());
        }
        return result.iterator();
    }

    /**
     * 解析 ORDER BY 列在 ResultSet 中的索引
     */
    private List<Integer> resolveColumnIndexes(ResultSet rs, List<MergeContext.OrderItem> orderItems)
            throws SQLException {
        List<Integer> indexes = new ArrayList<>();
        int columnCount = rs.getMetaData().getColumnCount();

        for (MergeContext.OrderItem item : orderItems) {
            int index = -1;
            for (int i = 1; i <= columnCount; i++) {
                String colName = rs.getMetaData().getColumnLabel(i);
                if (colName == null) {
                    colName = rs.getMetaData().getColumnName(i);
                }
                if (item.getColumn().equalsIgnoreCase(colName)) {
                    index = i;
                    break;
                }
            }
            if (index == -1) {
                throw new SQLException("ORDER BY 列 [" + item.getColumn() + "] 未在结果集中找到");
            }
            indexes.add(index);
        }
        return indexes;
    }

    /**
     * 读取 ResultSet 当前行所有列的值
     */
    private Object[] readRow(ResultSet rs) throws SQLException {
        int count = rs.getMetaData().getColumnCount();
        Object[] values = new Object[count];
        for (int i = 1; i <= count; i++) {
            values[i - 1] = rs.getObject(i);
        }
        return values;
    }

    /**
     * ResultSet 行包装器 — 缓存列值用于比较
     */
    private static final class ResultSetRow {
        private final Object[] values;
        private final int sourceIndex;
        private final ResultSet resultSet;

        ResultSetRow(ResultSet rs, int sourceIndex) throws SQLException {
            this.resultSet = rs;
            this.sourceIndex = sourceIndex;
            int count = rs.getMetaData().getColumnCount();
            this.values = new Object[count];
            for (int i = 1; i <= count; i++) {
                this.values[i - 1] = rs.getObject(i);
            }
        }

        Object getValue(int columnIndex) {
            return values[columnIndex - 1];
        }

        Object[] getValues() {
            return values;
        }

        ResultSet getResultSet() {
            return resultSet;
        }

        int getSourceIndex() {
            return sourceIndex;
        }
    }
}
