package com.sharding.api;

import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.net.URL;
import java.sql.Array;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Date;
import java.sql.NClob;
import java.sql.Ref;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.RowId;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.SQLXML;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.Calendar;
import java.util.Iterator;
import java.util.Map;

/**
 * ShardingResultSet — 分片结果集，内联归并逻辑
 *
 * <p>包装 {@link MergeEngine} 归并后的行迭代器，
 * 对外暴露标准 JDBC ResultSet 接口。
 * 游标前进时从迭代器取下一行，列值缓存在 currentRow 数组中。</p>
 *
 * @author spec
 * @since 2026-07-21
 */
public final class ShardingResultSet implements ResultSet {

    private final Iterator<Object[]> rows;
    private final String[] columnNames;
    private Object[] currentRow;
    private boolean closed = false;
    private boolean wasNull = false;

    public ShardingResultSet(Iterator<Object[]> rows, String[] columnNames) {
        this.rows = rows;
        this.columnNames = columnNames == null ? new String[0] : columnNames;
    }

    @Override
    public boolean next() throws SQLException {
        checkNotClosed();
        if (rows.hasNext()) {
            currentRow = rows.next();
            return true;
        }
        currentRow = null;
        return false;
    }

    @Override
    public void close() {
        closed = true;
        currentRow = null;
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    // ===== 值获取方法 =====

    private Object getColumn(int columnIndex) throws SQLException {
        checkNotClosed();
        if (currentRow == null) {
            throw new SQLException("游标未定位到有效行");
        }
        if (columnIndex < 1 || columnIndex > currentRow.length) {
            throw new SQLException("列索引超出范围: " + columnIndex);
        }
        Object value = currentRow[columnIndex - 1];
        wasNull = (value == null);
        return value;
    }

    @Override public String getString(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        return val == null ? null : val.toString();
    }

    @Override public boolean getBoolean(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        if (val == null) return false;
        if (val instanceof Boolean) return (Boolean) val;
        if (val instanceof Number) return ((Number) val).intValue() != 0;
        return Boolean.parseBoolean(val.toString());
    }

    @Override public byte getByte(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        return val == null ? 0 : ((Number) val).byteValue();
    }

    @Override public short getShort(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        return val == null ? 0 : ((Number) val).shortValue();
    }

    @Override public int getInt(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        return val == null ? 0 : ((Number) val).intValue();
    }

    @Override public long getLong(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        return val == null ? 0 : ((Number) val).longValue();
    }

    @Override public float getFloat(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        return val == null ? 0 : ((Number) val).floatValue();
    }

    @Override public double getDouble(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        return val == null ? 0 : ((Number) val).doubleValue();
    }

    @Override public BigDecimal getBigDecimal(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        if (val == null) return null;
        if (val instanceof BigDecimal) return (BigDecimal) val;
        return new BigDecimal(val.toString());
    }

    @Override public byte[] getBytes(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        return (byte[]) val;
    }

    @Override public Date getDate(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        if (val == null) return null;
        if (val instanceof Date) return (Date) val;
        return Date.valueOf(val.toString());
    }

    @Override public Time getTime(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        if (val == null) return null;
        if (val instanceof Time) return (Time) val;
        return Time.valueOf(val.toString());
    }

    @Override public Timestamp getTimestamp(int columnIndex) throws SQLException {
        Object val = getColumn(columnIndex);
        if (val == null) return null;
        if (val instanceof Timestamp) return (Timestamp) val;
        return Timestamp.valueOf(val.toString());
    }

    @Override public Object getObject(int columnIndex) throws SQLException {
        return getColumn(columnIndex);
    }

    @Override public String getString(String columnLabel) throws SQLException {
        return getString(findColumn(columnLabel));
    }

    @Override public boolean getBoolean(String columnLabel) throws SQLException {
        return getBoolean(findColumn(columnLabel));
    }

    @Override public byte getByte(String columnLabel) throws SQLException {
        return getByte(findColumn(columnLabel));
    }

    @Override public short getShort(String columnLabel) throws SQLException {
        return getShort(findColumn(columnLabel));
    }

    @Override public int getInt(String columnLabel) throws SQLException {
        return getInt(findColumn(columnLabel));
    }

    @Override public long getLong(String columnLabel) throws SQLException {
        return getLong(findColumn(columnLabel));
    }

    @Override public float getFloat(String columnLabel) throws SQLException {
        return getFloat(findColumn(columnLabel));
    }

    @Override public double getDouble(String columnLabel) throws SQLException {
        return getDouble(findColumn(columnLabel));
    }

    @Override public BigDecimal getBigDecimal(String columnLabel) throws SQLException {
        return getBigDecimal(findColumn(columnLabel));
    }

    @Override public byte[] getBytes(String columnLabel) throws SQLException {
        return getBytes(findColumn(columnLabel));
    }

    @Override public Date getDate(String columnLabel) throws SQLException {
        return getDate(findColumn(columnLabel));
    }

    @Override public Time getTime(String columnLabel) throws SQLException {
        return getTime(findColumn(columnLabel));
    }

    @Override public Timestamp getTimestamp(String columnLabel) throws SQLException {
        return getTimestamp(findColumn(columnLabel));
    }

    @Override public Object getObject(String columnLabel) throws SQLException {
        return getObject(findColumn(columnLabel));
    }

    @Override
    public int findColumn(String columnLabel) throws SQLException {
        checkNotClosed();
        for (int i = 0; i < columnNames.length; i++) {
            if (columnNames[i] != null && columnNames[i].equalsIgnoreCase(columnLabel)) {
                return i + 1;
            }
        }
        throw new SQLException("未找到列: " + columnLabel);
    }

    @Override public boolean wasNull() { return wasNull; }

    // ===== 以下方法提供默认实现或抛出 UnsupportedOperationException =====

    @Override public ResultSetMetaData getMetaData() { return null; }
    @Override public SQLWarning getWarnings() { return null; }
    @Override public void clearWarnings() { }
    @Override public String getCursorName() { return null; }
    @Override public InputStream getAsciiStream(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public InputStream getUnicodeStream(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public InputStream getBinaryStream(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public InputStream getAsciiStream(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public InputStream getUnicodeStream(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public InputStream getBinaryStream(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public BigDecimal getBigDecimal(int columnIndex, int scale) { throw new UnsupportedOperationException(); }
    @Override public BigDecimal getBigDecimal(String columnLabel, int scale) { throw new UnsupportedOperationException(); }
    @Override public Reader getCharacterStream(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public Reader getCharacterStream(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public Object getObject(int columnIndex, Map<String, Class<?>> map) { throw new UnsupportedOperationException(); }
    @Override public Ref getRef(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public Blob getBlob(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public Clob getClob(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public Array getArray(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public Object getObject(String columnLabel, Map<String, Class<?>> map) { throw new UnsupportedOperationException(); }
    @Override public Ref getRef(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public Blob getBlob(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public Clob getClob(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public Array getArray(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public Date getDate(int columnIndex, Calendar cal) { throw new UnsupportedOperationException(); }
    @Override public Date getDate(String columnLabel, Calendar cal) { throw new UnsupportedOperationException(); }
    @Override public Time getTime(int columnIndex, Calendar cal) { throw new UnsupportedOperationException(); }
    @Override public Time getTime(String columnLabel, Calendar cal) { throw new UnsupportedOperationException(); }
    @Override public Timestamp getTimestamp(int columnIndex, Calendar cal) { throw new UnsupportedOperationException(); }
    @Override public Timestamp getTimestamp(String columnLabel, Calendar cal) { throw new UnsupportedOperationException(); }
    @Override public URL getURL(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public URL getURL(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public RowId getRowId(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public RowId getRowId(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public NClob getNClob(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public NClob getNClob(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public SQLXML getSQLXML(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public SQLXML getSQLXML(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public String getNString(int columnIndex) throws SQLException { return getString(columnIndex); }
    @Override public String getNString(String columnLabel) throws SQLException { return getString(columnLabel); }
    @Override public Reader getNCharacterStream(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public Reader getNCharacterStream(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public <T> T getObject(int columnIndex, Class<T> type) { throw new UnsupportedOperationException(); }
    @Override public <T> T getObject(String columnLabel, Class<T> type) { throw new UnsupportedOperationException(); }
    @Override public int getType() { return ResultSet.TYPE_FORWARD_ONLY; }
    @Override public int getConcurrency() { return ResultSet.CONCUR_READ_ONLY; }
    @Override public int getFetchDirection() { return ResultSet.FETCH_FORWARD; }
    @Override public void setFetchDirection(int direction) { }
    @Override public int getFetchSize() { return 0; }
    @Override public void setFetchSize(int rows) { }
    @Override public Statement getStatement() { return null; }
    @Override public int getRow() { return 0; }
    @Override public boolean isBeforeFirst() { return false; }
    @Override public boolean isAfterLast() { return currentRow == null; }
    @Override public boolean isFirst() { return false; }
    @Override public boolean isLast() { return false; }
    @Override public void beforeFirst() { throw new UnsupportedOperationException(); }
    @Override public void afterLast() { throw new UnsupportedOperationException(); }
    @Override public boolean first() { throw new UnsupportedOperationException(); }
    @Override public boolean last() { throw new UnsupportedOperationException(); }
    @Override public boolean absolute(int row) { throw new UnsupportedOperationException(); }
    @Override public boolean relative(int rows) { throw new UnsupportedOperationException(); }
    @Override public boolean previous() { throw new UnsupportedOperationException(); }
    @Override public int getHoldability() { return ResultSet.HOLD_CURSORS_OVER_COMMIT; }
    @Override public boolean rowUpdated() { return false; }
    @Override public boolean rowInserted() { return false; }
    @Override public boolean rowDeleted() { return false; }
    @Override public void updateNull(int columnIndex) { throw new UnsupportedOperationException(); }
    @Override public void updateBoolean(int columnIndex, boolean x) { throw new UnsupportedOperationException(); }
    @Override public void updateByte(int columnIndex, byte x) { throw new UnsupportedOperationException(); }
    @Override public void updateShort(int columnIndex, short x) { throw new UnsupportedOperationException(); }
    @Override public void updateInt(int columnIndex, int x) { throw new UnsupportedOperationException(); }
    @Override public void updateLong(int columnIndex, long x) { throw new UnsupportedOperationException(); }
    @Override public void updateFloat(int columnIndex, float x) { throw new UnsupportedOperationException(); }
    @Override public void updateDouble(int columnIndex, double x) { throw new UnsupportedOperationException(); }
    @Override public void updateBigDecimal(int columnIndex, BigDecimal x) { throw new UnsupportedOperationException(); }
    @Override public void updateString(int columnIndex, String x) { throw new UnsupportedOperationException(); }
    @Override public void updateBytes(int columnIndex, byte[] x) { throw new UnsupportedOperationException(); }
    @Override public void updateDate(int columnIndex, Date x) { throw new UnsupportedOperationException(); }
    @Override public void updateTime(int columnIndex, Time x) { throw new UnsupportedOperationException(); }
    @Override public void updateTimestamp(int columnIndex, Timestamp x) { throw new UnsupportedOperationException(); }
    @Override public void updateAsciiStream(int columnIndex, InputStream x, int length) { throw new UnsupportedOperationException(); }
    @Override public void updateBinaryStream(int columnIndex, InputStream x, int length) { throw new UnsupportedOperationException(); }
    @Override public void updateCharacterStream(int columnIndex, Reader x, int length) { throw new UnsupportedOperationException(); }
    @Override public void updateObject(int columnIndex, Object x, int scaleOrLength) { throw new UnsupportedOperationException(); }
    @Override public void updateObject(int columnIndex, Object x) { throw new UnsupportedOperationException(); }
    @Override public void updateNull(String columnLabel) { throw new UnsupportedOperationException(); }
    @Override public void updateBoolean(String columnLabel, boolean x) { throw new UnsupportedOperationException(); }
    @Override public void updateByte(String columnLabel, byte x) { throw new UnsupportedOperationException(); }
    @Override public void updateShort(String columnLabel, short x) { throw new UnsupportedOperationException(); }
    @Override public void updateInt(String columnLabel, int x) { throw new UnsupportedOperationException(); }
    @Override public void updateLong(String columnLabel, long x) { throw new UnsupportedOperationException(); }
    @Override public void updateFloat(String columnLabel, float x) { throw new UnsupportedOperationException(); }
    @Override public void updateDouble(String columnLabel, double x) { throw new UnsupportedOperationException(); }
    @Override public void updateBigDecimal(String columnLabel, BigDecimal x) { throw new UnsupportedOperationException(); }
    @Override public void updateString(String columnLabel, String x) { throw new UnsupportedOperationException(); }
    @Override public void updateBytes(String columnLabel, byte[] x) { throw new UnsupportedOperationException(); }
    @Override public void updateDate(String columnLabel, Date x) { throw new UnsupportedOperationException(); }
    @Override public void updateTime(String columnLabel, Time x) { throw new UnsupportedOperationException(); }
    @Override public void updateTimestamp(String columnLabel, Timestamp x) { throw new UnsupportedOperationException(); }
    @Override public void updateAsciiStream(String columnLabel, InputStream x, int length) { throw new UnsupportedOperationException(); }
    @Override public void updateBinaryStream(String columnLabel, InputStream x, int length) { throw new UnsupportedOperationException(); }
    @Override public void updateCharacterStream(String columnLabel, Reader reader, int length) { throw new UnsupportedOperationException(); }
    @Override public void updateObject(String columnLabel, Object x, int scaleOrLength) { throw new UnsupportedOperationException(); }
    @Override public void updateObject(String columnLabel, Object x) { throw new UnsupportedOperationException(); }
    @Override public void insertRow() { throw new UnsupportedOperationException(); }
    @Override public void updateRow() { throw new UnsupportedOperationException(); }
    @Override public void deleteRow() { throw new UnsupportedOperationException(); }
    @Override public void refreshRow() { throw new UnsupportedOperationException(); }
    @Override public void cancelRowUpdates() { throw new UnsupportedOperationException(); }
    @Override public void moveToInsertRow() { throw new UnsupportedOperationException(); }
    @Override public void moveToCurrentRow() { throw new UnsupportedOperationException(); }
    @Override public void updateRef(int columnIndex, Ref x) { throw new UnsupportedOperationException(); }
    @Override public void updateRef(String columnLabel, Ref x) { throw new UnsupportedOperationException(); }
    @Override public void updateBlob(int columnIndex, Blob x) { throw new UnsupportedOperationException(); }
    @Override public void updateBlob(String columnLabel, Blob x) { throw new UnsupportedOperationException(); }
    @Override public void updateClob(int columnIndex, Clob x) { throw new UnsupportedOperationException(); }
    @Override public void updateClob(String columnLabel, Clob x) { throw new UnsupportedOperationException(); }
    @Override public void updateArray(int columnIndex, Array x) { throw new UnsupportedOperationException(); }
    @Override public void updateArray(String columnLabel, Array x) { throw new UnsupportedOperationException(); }
    @Override public void updateRowId(int columnIndex, RowId x) { throw new UnsupportedOperationException(); }
    @Override public void updateRowId(String columnLabel, RowId x) { throw new UnsupportedOperationException(); }
    @Override public void updateNString(int columnIndex, String nString) { throw new UnsupportedOperationException(); }
    @Override public void updateNString(String columnLabel, String nString) { throw new UnsupportedOperationException(); }
    @Override public void updateNClob(int columnIndex, NClob nClob) { throw new UnsupportedOperationException(); }
    @Override public void updateNClob(String columnLabel, NClob nClob) { throw new UnsupportedOperationException(); }
    @Override public void updateSQLXML(int columnIndex, SQLXML xmlObject) { throw new UnsupportedOperationException(); }
    @Override public void updateSQLXML(String columnLabel, SQLXML xmlObject) { throw new UnsupportedOperationException(); }
    @Override public void updateNCharacterStream(int columnIndex, Reader x, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateNCharacterStream(String columnLabel, Reader reader, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateAsciiStream(int columnIndex, InputStream x, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateBinaryStream(int columnIndex, InputStream x, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateCharacterStream(int columnIndex, Reader x, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateAsciiStream(String columnLabel, InputStream x, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateBinaryStream(String columnLabel, InputStream x, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateCharacterStream(String columnLabel, Reader reader, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateBlob(int columnIndex, InputStream inputStream, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateBlob(String columnLabel, InputStream inputStream, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateClob(int columnIndex, Reader reader, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateClob(String columnLabel, Reader reader, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateNClob(int columnIndex, Reader reader, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateNClob(String columnLabel, Reader reader, long length) { throw new UnsupportedOperationException(); }
    @Override public void updateNCharacterStream(int columnIndex, Reader x) { throw new UnsupportedOperationException(); }
    @Override public void updateNCharacterStream(String columnLabel, Reader reader) { throw new UnsupportedOperationException(); }
    @Override public void updateAsciiStream(int columnIndex, InputStream x) { throw new UnsupportedOperationException(); }
    @Override public void updateBinaryStream(int columnIndex, InputStream x) { throw new UnsupportedOperationException(); }
    @Override public void updateCharacterStream(int columnIndex, Reader x) { throw new UnsupportedOperationException(); }
    @Override public void updateAsciiStream(String columnLabel, InputStream x) { throw new UnsupportedOperationException(); }
    @Override public void updateBinaryStream(String columnLabel, InputStream x) { throw new UnsupportedOperationException(); }
    @Override public void updateCharacterStream(String columnLabel, Reader reader) { throw new UnsupportedOperationException(); }
    @Override public void updateBlob(int columnIndex, InputStream inputStream) { throw new UnsupportedOperationException(); }
    @Override public void updateBlob(String columnLabel, InputStream inputStream) { throw new UnsupportedOperationException(); }
    @Override public void updateClob(int columnIndex, Reader reader) { throw new UnsupportedOperationException(); }
    @Override public void updateClob(String columnLabel, Reader reader) { throw new UnsupportedOperationException(); }
    @Override public void updateNClob(int columnIndex, Reader reader) { throw new UnsupportedOperationException(); }
    @Override public void updateNClob(String columnLabel, Reader reader) { throw new UnsupportedOperationException(); }
    @Override public <T> T unwrap(Class<T> iface) throws SQLException { throw new SQLException("Not a wrapper"); }
    @Override public boolean isWrapperFor(Class<?> iface) { return false; }

    private void checkNotClosed() throws SQLException {
        if (closed) {
            throw new SQLException("ResultSet 已关闭");
        }
    }
}
