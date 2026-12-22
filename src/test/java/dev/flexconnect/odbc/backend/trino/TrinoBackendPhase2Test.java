package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.backend.TrinoBackend;
import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.Cell;
import dev.flexconnect.odbc.proto.DescribeParamResponse;
import dev.flexconnect.odbc.proto.EnumerateResponse;
import dev.flexconnect.odbc.proto.EnumerateScope;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.OperationStatus;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.Value;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ParameterMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrinoBackendPhase2Test {
    private static final String CONNECTION_STRING = "Server=localhost;Catalog=memory;Schema=default;UID=u";

    private static final class FakeDb {
        final List<String> executed = new ArrayList<>();
        final List<Object> bound = new ArrayList<>();
        final List<Integer> boundTypes = new ArrayList<>();
        final Map<String, Supplier<ResultSet>> results = new HashMap<>();
        final Map<String, Object[]> statementArgs = new HashMap<>();
        String catalog = "memory";
        boolean readOnly;
        boolean setReadOnlyCalled;
        Supplier<ResultSet> defaultResult;
        Supplier<ResultSet> preparedQueryResult;
        ParameterMetaData parameterMetaData;
        String lastTablesCatalog;
        String lastTablesSchema;
        String lastTablesTable;
        String[] lastTablesTypes;
        String lastColumnsCatalog;
        String lastColumnsSchema;
        String lastColumnsTable;
        String lastColumnsColumn;
        Supplier<ResultSet> tablesResult;
        Supplier<ResultSet> columnsResult;
        Supplier<ResultSet> catalogsResult;
        Supplier<ResultSet> schemasResult;

        FakeDb() {
            ResultSetMetaData meta = FakeJdbc.meta(new FakeJdbc.ColumnDef(
                "v", Types.VARCHAR, "varchar(20)", 20, 0, ResultSetMetaData.columnNullable));
            defaultResult = () -> FakeJdbc.resultSet(
                meta, List.<Object[]>of(new Object[] {"a"}));
            parameterMetaData = parameterMetaData(
                new int[] {4}, new String[] {"integer"}, new int[] {10}, new int[] {0},
                new int[] {2});
        }

        Connection connection() {
            return FakeJdbc.proxy(Connection.class, FakeJdbc.handlers()
                .on("createStatement", (proxy, args) -> statement())
                .on("prepareStatement", (proxy, args) -> preparedStatement((String) args[0]))
                .on("getMetaData", (proxy, args) -> metaData())
                .on("getCatalog", (proxy, args) -> catalog)
                .on("setCatalog", (proxy, args) -> {
                    catalog = (String) args[0];
                    return null;
                })
                .on("setReadOnly", (proxy, args) -> {
                    readOnly = (Boolean) args[0];
                    setReadOnlyCalled = true;
                    return null;
                })
                .on("close", (proxy, args) -> null)
                .on("isClosed", (proxy, args) -> false)
                .build());
        }

        private DatabaseMetaData metaData() {
            return FakeJdbc.proxy(DatabaseMetaData.class, FakeJdbc.handlers()
                .on("getDatabaseProductVersion", (p, a) -> "483")
                .on("getTables", (p, a) -> {
                    lastTablesCatalog = (String) a[0];
                    lastTablesSchema = (String) a[1];
                    lastTablesTable = (String) a[2];
                    lastTablesTypes = (String[]) a[3];
                    return tablesResult != null ? tablesResult.get() : emptyResult();
                })
                .on("getColumns", (p, a) -> {
                    lastColumnsCatalog = (String) a[0];
                    lastColumnsSchema = (String) a[1];
                    lastColumnsTable = (String) a[2];
                    lastColumnsColumn = (String) a[3];
                    return columnsResult != null ? columnsResult.get() : emptyResult();
                })
                .on("getCatalogs", (p, a) ->
                    catalogsResult != null ? catalogsResult.get() : emptyResult())
                .on("getSchemas", (p, a) -> {
                    if (a.length == 0) {
                        return schemasResult != null ? schemasResult.get() : emptyResult();
                    }
                    statementArgs.put("getSchemas", a);
                    return schemasResult != null ? schemasResult.get() : emptyResult();
                })
                .build());
        }

        private ResultSet emptyResult() {
            ResultSetMetaData meta = FakeJdbc.meta(new FakeJdbc.ColumnDef(
                "v", Types.VARCHAR, "varchar", 0, 0, ResultSetMetaData.columnNullable));
            return FakeJdbc.resultSet(meta, List.of());
        }

        private Statement statement() {
            ResultSet[] current = new ResultSet[1];
            return FakeJdbc.proxy(Statement.class, FakeJdbc.handlers()
                .on("execute", (p, a) -> {
                    String sql = (String) a[0];
                    executed.add(sql);
                    Supplier<ResultSet> supplier = results.get(sql);
                    current[0] = supplier == null ? null : supplier.get();
                    return current[0] != null;
                })
                .on("executeQuery", (p, a) -> {
                    String sql = (String) a[0];
                    executed.add(sql);
                    Supplier<ResultSet> supplier = results.get(sql);
                    return supplier == null ? emptyResult() : supplier.get();
                })
                .on("getResultSet", (p, a) -> current[0])
                .on("getUpdateCount", (p, a) -> -1)
                .on("setMaxRows", (p, a) -> null)
                .on("cancel", (p, a) -> null)
                .on("close", (p, a) -> null)
                .build());
        }

        private PreparedStatement preparedStatement(String sql) {
            executed.add(sql);
            ResultSet[] current = new ResultSet[1];
            return FakeJdbc.proxy(PreparedStatement.class, FakeJdbc.handlers()
                .on("execute", (p, a) -> {
                    Supplier<ResultSet> supplier = results.get(sql);
                    current[0] = supplier == null ? defaultResult.get() : supplier.get();
                    return true;
                })
                .on("executeQuery", (p, a) -> {
                    if (preparedQueryResult != null) {
                        current[0] = preparedQueryResult.get();
                    } else {
                        Supplier<ResultSet> supplier = results.get(sql);
                        current[0] = supplier == null ? emptyResult() : supplier.get();
                    }
                    return current[0];
                })
                .on("getResultSet", (p, a) -> current[0])
                .on("getUpdateCount", (p, a) -> -1)
                .on("setMaxRows", (p, a) -> null)
                .on("setInt", (p, a) -> recordBound(a[1], null))
                .on("setLong", (p, a) -> recordBound(a[1], null))
                .on("setShort", (p, a) -> recordBound(a[1], null))
                .on("setByte", (p, a) -> recordBound(a[1], null))
                .on("setDouble", (p, a) -> recordBound(a[1], null))
                .on("setBoolean", (p, a) -> recordBound(a[1], null))
                .on("setString", (p, a) -> recordBound(a[1], null))
                .on("setBigDecimal", (p, a) -> recordBound(a[1], null))
                .on("setBytes", (p, a) -> recordBound(a[1], null))
                .on("setTime", (p, a) -> recordBound(a[1], null))
                .on("setNull", (p, a) -> recordBound(null, null))
                .on("setObject", (p, a) -> {
                    Object type = a.length > 2 ? a[2] : null;
                    return recordBound(a[1], type);
                })
                .on("getParameterMetaData", (p, a) -> parameterMetaData)
                .on("cancel", (p, a) -> null)
                .on("close", (p, a) -> null)
                .build());
        }

        private Object recordBound(Object value, Object type) {
            bound.add(value);
            boundTypes.add(type instanceof Integer integer ? integer : null);
            return null;
        }
    }

    private static ParameterMetaData parameterMetaData(
            int[] types, String[] names, int[] precisions, int[] scales, int[] nullables) {
        return FakeJdbc.proxy(ParameterMetaData.class, FakeJdbc.handlers()
            .on("getParameterCount", (p, a) -> types.length)
            .on("getParameterType", (p, a) -> types[(int) a[0] - 1])
            .on("getParameterTypeName", (p, a) -> names[(int) a[0] - 1])
            .on("getPrecision", (p, a) -> precisions[(int) a[0] - 1])
            .on("getScale", (p, a) -> scales[(int) a[0] - 1])
            .on("isNullable", (p, a) -> nullables[(int) a[0] - 1])
            .build());
    }

    private static Session connect(FakeDb db) {
        TrinoBackend backend = new TrinoBackend((url, properties) -> db.connection());
        long id = backend.allocConnect().getConnectionId();
        OperationResponse connect = backend.connect(id, CONNECTION_STRING, null);
        assertTrue(connect.getSuccess(), connect.getErrorMessage());
        return new Session(backend, id);
    }

    private record Session(TrinoBackend backend, long id) {
    }

    private static Parameter intParameter(int number, long value) {
        return Parameter.newBuilder()
            .setNumber(number)
            .setSqlType(4)
            .setValue(Cell.newBuilder().setValue(Value.newBuilder().setInteger(value)))
            .build();
    }

    @Test
    void describeParamMapsTrinoParameterMetadata() {
        FakeDb db = new FakeDb();
        db.parameterMetaData = parameterMetaData(
            new int[] {4, 12, 3},
            new String[] {"integer", "varchar", "decimal(10,2)"},
            new int[] {10, 2147483647, 10},
            new int[] {0, 0, 2},
            new int[] {2, 1, 2});
        Session session = connect(db);
        assertTrue(session.backend().prepare(
            session.id(), 1, "select ? as a, ? as b, ? as c").getSuccess());

        DescribeParamResponse first = session.backend().describeParam(session.id(), 1, 1);
        assertTrue(first.getSuccess(), first.getErrorMessage());
        assertEquals(4, first.getParameter().getDataType());
        assertEquals(10L, first.getParameter().getColumnSize());
        assertEquals(0, first.getParameter().getDecimalDigits());
        assertEquals(2, first.getParameter().getNullable());

        DescribeParamResponse second = session.backend().describeParam(session.id(), 1, 2);
        assertTrue(second.getSuccess());
        assertEquals(12, second.getParameter().getDataType());
        assertEquals(256L, second.getParameter().getColumnSize());
        assertEquals(1, second.getParameter().getNullable());

        DescribeParamResponse third = session.backend().describeParam(session.id(), 1, 3);
        assertTrue(third.getSuccess());
        assertEquals(3, third.getParameter().getDataType());
        assertEquals(10L, third.getParameter().getColumnSize());
        assertEquals(2, third.getParameter().getDecimalDigits());

        assertEquals("07009",
            session.backend().describeParam(session.id(), 1, 4).getSqlState());
        assertEquals("07009",
            session.backend().describeParam(session.id(), 1, 0).getSqlState());
        assertEquals("HY010",
            session.backend().describeParam(session.id(), 2, 1).getSqlState());
    }

    @Test
    void parameterCountMismatchIs07002() {
        FakeDb db = new FakeDb();
        Session session = connect(db);
        OperationResponse missing = session.backend().execDirect(
            session.id(), 1, "select ? as a, ? as b", List.of(intParameter(1, 1)),
            10, 0, false, 0);
        assertFalse(missing.getSuccess());
        assertEquals("07002", missing.getSqlState());
        assertTrue(db.executed.isEmpty());

        OperationResponse extra = session.backend().execDirect(
            session.id(), 1, "select ? as a",
            List.of(intParameter(1, 1), intParameter(2, 2)), 10, 0, false, 0);
        assertEquals("07002", extra.getSqlState());
    }

    @Test
    void outputParameterIsHyc00() {
        FakeDb db = new FakeDb();
        Session session = connect(db);
        Parameter output = Parameter.newBuilder()
            .setNumber(1)
            .setSqlType(4)
            .setInputOutputType(4)
            .build();
        OperationResponse reply = session.backend().execDirect(
            session.id(), 1, "select ?", List.of(output), 10, 0, false, 0);
        assertFalse(reply.getSuccess());
        assertEquals("HYC00", reply.getSqlState());
    }

    @Test
    void bindsTemporalAndTinyintParametersWithTypedSetters() {
        FakeDb db = new FakeDb();
        Session session = connect(db);
        Parameter time = Parameter.newBuilder()
            .setNumber(1)
            .setSqlType(92)
            .setValue(Cell.newBuilder().setValue(Value.newBuilder()
                .setTime(dev.flexconnect.odbc.proto.TimeValue.newBuilder()
                    .setHour(12).setMinute(34).setSecond(56).setNanosecond(789_123_456))))
            .build();
        Parameter timestamp = Parameter.newBuilder()
            .setNumber(2)
            .setSqlType(93)
            .setValue(Cell.newBuilder().setValue(Value.newBuilder()
                .setTimestamp(dev.flexconnect.odbc.proto.TimestampValue.newBuilder()
                    .setYear(2024).setMonth(1).setDay(2)
                    .setHour(3).setMinute(4).setSecond(5).setNanosecond(123_456_789))))
            .build();
        Parameter tinyint = Parameter.newBuilder()
            .setNumber(3)
            .setSqlType(-6)
            .setValue(Cell.newBuilder().setValue(Value.newBuilder().setInteger(200)))
            .build();
        Parameter nullParam = Parameter.newBuilder()
            .setNumber(4)
            .setSqlType(12)
            .setValue(Cell.newBuilder().setNull(true))
            .build();
        OperationResponse reply = session.backend().execDirect(
            session.id(), 1, "select ?, ?, ?, ?",
            List.of(time, timestamp, tinyint, nullParam), 10, 0, false, 0);
        assertTrue(reply.getSuccess(), reply.getErrorMessage());
        assertEquals(LocalTime.of(12, 34, 56, 789_123_456), db.bound.get(0));
        assertEquals(Types.TIME, db.boundTypes.get(0));
        assertEquals(LocalDateTime.of(2024, 1, 2, 3, 4, 5, 123_456_789), db.bound.get(1));
        assertEquals(Types.TIMESTAMP, db.boundTypes.get(1));
        assertEquals((short) 200, db.bound.get(2));
        assertNull(db.bound.get(3));
    }

    @Test
    void batchExecutesStatementsInOrderAndSlicesParameters() {
        FakeDb db = new FakeDb();
        ResultSetMetaData meta = FakeJdbc.meta(new FakeJdbc.ColumnDef(
            "a", Types.INTEGER, "integer", 10, 0, ResultSetMetaData.columnNoNulls));
        db.results.put("select ? as a", () -> FakeJdbc.resultSet(
            meta, List.<Object[]>of(new Object[] {10})));
        db.results.put("select ? as b", () -> FakeJdbc.resultSet(
            meta, List.<Object[]>of(new Object[] {20})));
        Session session = connect(db);

        OperationResponse first = session.backend().execDirect(
            session.id(), 1, "select ? as a; select ? as b",
            List.of(intParameter(1, 10), intParameter(2, 20)), 10, 0, false, 0);
        assertTrue(first.getSuccess(), first.getErrorMessage());
        assertEquals(10L, first.getPage().getRows(0).getCells(0).getValue().getInteger());
        assertEquals(List.of(10), db.bound);

        OperationResponse second = session.backend().moreResults(session.id(), 1, 10, 0);
        assertTrue(second.getSuccess(), second.getErrorMessage());
        assertEquals(20L, second.getPage().getRows(0).getCells(0).getValue().getInteger());
        assertEquals(List.of(10, 20), db.bound);
        assertEquals(OperationStatus.OPERATION_STATUS_NO_DATA,
            session.backend().moreResults(session.id(), 1, 10, 0).getStatus());
    }

    @Test
    void preparedBatchKeepsPreparedTextAcrossMoreResults() {
        FakeDb db = new FakeDb();
        ResultSetMetaData meta = FakeJdbc.meta(new FakeJdbc.ColumnDef(
            "a", Types.INTEGER, "integer", 10, 0, ResultSetMetaData.columnNoNulls));
        db.results.put("select 1 as a", () -> FakeJdbc.resultSet(
            meta, List.<Object[]>of(new Object[] {1})));
        db.results.put("select 2 as a", () -> FakeJdbc.resultSet(
            meta, List.<Object[]>of(new Object[] {2})));
        Session session = connect(db);
        assertTrue(session.backend().prepare(
            session.id(), 1, "select 1 as a; select 2 as a").getSuccess());
        OperationResponse first = session.backend().execute(
            session.id(), 1, List.of(), 10, 0, false, 0);
        assertTrue(first.getSuccess(), first.getErrorMessage());
        OperationResponse second = session.backend().moreResults(session.id(), 1, 10, 0);
        assertTrue(second.getSuccess(), second.getErrorMessage());
        assertEquals(2L, second.getPage().getRows(0).getCells(0).getValue().getInteger());
    }

    @Test
    void escapeTranslationAndUnsupportedEscapes() {
        FakeDb db = new FakeDb();
        Session session = connect(db);
        OperationResponse like = session.backend().execDirect(
            session.id(), 1,
            "select name from customers where name like 'a%' {escape '\\'}",
            List.of(), 10, 0, false, 0);
        assertTrue(like.getSuccess(), like.getErrorMessage());
        assertEquals(
            "select name from customers where name like 'a%' ESCAPE '\\'",
            db.executed.get(0));

        OperationResponse call = session.backend().execDirect(
            session.id(), 1, "{call my_proc(?)}", List.of(), 10, 0, false, 0);
        assertEquals("HYC00", call.getSqlState());
        OperationResponse guid = session.backend().execDirect(
            session.id(), 1, "select {guid 'x'}", List.of(), 10, 0, false, 0);
        assertEquals("HYC00", guid.getSqlState());
        assertEquals(1, db.executed.size());
    }

    @Test
    void getTablesMapsRowsAndAppliesFilters() throws Exception {
        FakeDb db = new FakeDb();
        db.tablesResult = () -> FakeJdbc.resultSet(
            FakeJdbc.meta(
                new FakeJdbc.ColumnDef("TABLE_CAT", Types.VARCHAR, "varchar", 0, 0,
                    ResultSetMetaData.columnNullable),
                new FakeJdbc.ColumnDef("TABLE_SCHEM", Types.VARCHAR, "varchar", 0, 0,
                    ResultSetMetaData.columnNullable),
                new FakeJdbc.ColumnDef("TABLE_NAME", Types.VARCHAR, "varchar", 0, 0,
                    ResultSetMetaData.columnNullable),
                new FakeJdbc.ColumnDef("TABLE_TYPE", Types.VARCHAR, "varchar", 0, 0,
                    ResultSetMetaData.columnNullable),
                new FakeJdbc.ColumnDef("REMARKS", Types.VARCHAR, "varchar", 0, 0,
                    ResultSetMetaData.columnNullable)),
            List.of(
                new Object[] {"memory", "default", "customers", "BASE TABLE", null},
                new Object[] {"memory", "default", "orders_view", "VIEW", "notes"}));
        Session session = connect(db);
        OperationResponse reply = session.backend().getTables(
            session.id(), 1, "memory", "def%", "cust%", "TABLE,VIEW", 10, 4096);
        assertTrue(reply.getSuccess(), reply.getErrorMessage());
        assertEquals(5, reply.getResult().getColumnsCount());
        assertEquals(2, reply.getPage().getRowsCount());
        assertEquals(1L, reply.getPage().getFirstRow());
        assertEquals(2L, reply.getPage().getRowCount());
        assertEquals("memory", reply.getPage().getRows(0).getCells(0).getValue().getText());
        assertEquals("TABLE", reply.getPage().getRows(0).getCells(3).getValue().getText());
        assertEquals("VIEW", reply.getPage().getRows(1).getCells(3).getValue().getText());
        assertEquals("notes", reply.getPage().getRows(1).getCells(4).getValue().getText());
        assertEquals("memory", db.lastTablesCatalog);
        assertEquals("def%", db.lastTablesSchema);
        assertEquals("cust%", db.lastTablesTable);
        assertEquals(
            List.of("TABLE", "BASE TABLE", "VIEW", "MATERIALIZED VIEW"),
            List.of(db.lastTablesTypes));
    }

    @Test
    void metadataIdTreatsNamesAsCaseInsensitiveLiterals() {
        FakeDb db = new FakeDb();
        Session session = connect(db);
        assertTrue(session.backend().setAttribute(
            session.id(), 1, 10014, 1L).getSuccess());
        OperationResponse reply = session.backend().getTables(
            session.id(), 1, "MEMORY", "Default", "My_Table%", null, 10, 0);
        assertTrue(reply.getSuccess(), reply.getErrorMessage());
        assertEquals("memory", db.lastTablesCatalog);
        assertEquals("default", db.lastTablesSchema);
        assertEquals("my\\_table\\%", db.lastTablesTable);

        AttributeResponse get = session.backend().getAttribute(session.id(), 1, 10014);
        assertTrue(get.getSuccess());
        assertEquals(1L, get.getInteger());
        assertEquals("HY024", session.backend().setAttribute(
            session.id(), 1, 10014, 2L).getSqlState());

        OperationResponse nullCatalog = session.backend().getTables(
            session.id(), 1, null, "default", "t", null, 10, 0);
        assertEquals("HY009", nullCatalog.getSqlState());
    }

    @Test
    void getColumnsMapsJdbcMetadataToOdbcTypes() throws Exception {
        FakeDb db = new FakeDb();
        ResultSetMetaData meta = FakeJdbc.meta(
            new FakeJdbc.ColumnDef("TABLE_CAT", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("TABLE_SCHEM", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("TABLE_NAME", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("COLUMN_NAME", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("DATA_TYPE", Types.INTEGER, "integer", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("TYPE_NAME", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("COLUMN_SIZE", Types.INTEGER, "integer", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("BUFFER_LENGTH", Types.INTEGER, "integer", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("DECIMAL_DIGITS", Types.INTEGER, "integer", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("NUM_PREC_RADIX", Types.INTEGER, "integer", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("NULLABLE", Types.INTEGER, "integer", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("REMARKS", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("COLUMN_DEF", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("SQL_DATA_TYPE", Types.INTEGER, "integer", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("SQL_DATETIME_SUB", Types.INTEGER, "integer", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("CHAR_OCTET_LENGTH", Types.INTEGER, "integer", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("ORDINAL_POSITION", Types.INTEGER, "integer", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("IS_NULLABLE", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable));
        db.columnsResult = () -> FakeJdbc.resultSet(meta, List.of(
            columnRow("b", 16, "boolean", null, null, 1, 1),
            columnRow("ti", -6, "tinyint", 3, null, 1, 2),
            columnRow("vcu", 12, "varchar", 2147483647, null, 1, 3),
            columnRow("dec", 3, "decimal(38,10)", 38, 10, 1, 4),
            columnRow("ts", 93, "timestamp(3)", 25, 3, 0, 5),
            columnRow("arr", 2003, "array(integer)", null, null, 1, 6),
            columnRow("u", 2000, "uuid", null, null, 1, 7),
            columnRow("j", 2000, "json", null, null, 1, 8)));
        Session session = connect(db);
        OperationResponse reply = session.backend().getColumns(
            session.id(), 1, "memory", "default", "t", null, 10, 4096);
        assertTrue(reply.getSuccess(), reply.getErrorMessage());
        assertEquals(18, reply.getResult().getColumnsCount());
        assertEquals(8, reply.getPage().getRowsCount());
        assertEquals(8L, reply.getPage().getRowCount());

        assertEquals(-7L, cellLong(reply, 0, 4));
        assertEquals("bit", cellText(reply, 0, 5));
        assertEquals(1L, cellLong(reply, 0, 6));
        assertEquals(10L, cellLong(reply, 0, 9));

        assertEquals(5L, cellLong(reply, 1, 4));
        assertEquals("smallint", cellText(reply, 1, 5));

        assertEquals(256L, cellLong(reply, 2, 6));
        assertEquals(256L, cellLong(reply, 2, 15));

        assertEquals(3L, cellLong(reply, 3, 4));
        assertEquals(10L, cellLong(reply, 3, 8));
        assertEquals(38L, cellLong(reply, 3, 6));

        assertEquals(93L, cellLong(reply, 4, 4));
        assertEquals(23L, cellLong(reply, 4, 6));
        assertEquals(3L, cellLong(reply, 4, 8));
        assertEquals(9L, cellLong(reply, 4, 13));
        assertEquals(3L, cellLong(reply, 4, 14));
        assertEquals("NO", cellText(reply, 4, 17));

        assertEquals(-1L, cellLong(reply, 5, 4));
        assertEquals("longvarchar", cellText(reply, 5, 5));
        assertEquals(-1L, cellLong(reply, 7, 4));
        assertEquals("longvarchar", cellText(reply, 7, 5));

        assertEquals(1L, cellLong(reply, 6, 4));
        assertEquals("char", cellText(reply, 6, 5));
        assertEquals(36L, cellLong(reply, 6, 6));
    }

    private static Object[] columnRow(
            String name, int dataType, String typeName, Integer precision, Integer scale,
            int nullable, int ordinal) {
        return new Object[] {
            "memory", "default", "t", name, dataType, typeName, precision, 0, scale, 10,
            nullable, null, null, null, null, null, ordinal, nullable == 1 ? "YES" : "NO"};
    }

    @Test
    void getTablesSpecialEnumerationForms() throws Exception {
        FakeDb db = new FakeDb();
        db.catalogsResult = () -> FakeJdbc.resultSet(
            FakeJdbc.meta(new FakeJdbc.ColumnDef("TABLE_CAT", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable)),
            List.<Object[]>of(new Object[] {"memory"}, new Object[] {"system"}));
        db.schemasResult = () -> FakeJdbc.resultSet(
            FakeJdbc.meta(
                new FakeJdbc.ColumnDef("TABLE_SCHEM", Types.VARCHAR, "varchar", 0, 0,
                    ResultSetMetaData.columnNullable),
                new FakeJdbc.ColumnDef("TABLE_CATALOG", Types.VARCHAR, "varchar", 0, 0,
                    ResultSetMetaData.columnNullable)),
            List.of(new Object[] {"default", "memory"},
                new Object[] {"information_schema", "memory"}));
        Session session = connect(db);

        OperationResponse catalogs = session.backend().getTables(
            session.id(), 1, "%", "", "", null, 10, 0);
        assertTrue(catalogs.getSuccess(), catalogs.getErrorMessage());
        assertEquals(2, catalogs.getPage().getRowsCount());
        assertEquals("memory", catalogs.getPage().getRows(0).getCells(0).getValue().getText());
        assertTrue(catalogs.getPage().getRows(0).getCells(1).getNull());

        OperationResponse schemas = session.backend().getTables(
            session.id(), 1, "memory", "", "", null, 10, 0);
        assertTrue(schemas.getSuccess(), schemas.getErrorMessage());
        assertEquals(2, schemas.getPage().getRowsCount());
        assertEquals("memory", schemas.getPage().getRows(0).getCells(0).getValue().getText());
        assertEquals("default", schemas.getPage().getRows(0).getCells(1).getValue().getText());
        assertEquals("memory", db.statementArgs.get("getSchemas")[0]);

        OperationResponse types = session.backend().getTables(
            session.id(), 1, "", "", "", "%", 10, 0);
        assertTrue(types.getSuccess(), types.getErrorMessage());
        assertEquals(3, types.getPage().getRowsCount());
        assertEquals("SYSTEM TABLE",
            types.getPage().getRows(0).getCells(3).getValue().getText());
    }

    @Test
    void emptyCatalogsReturnTheFullSchema() {
        FakeDb db = new FakeDb();
        Session session = connect(db);
        int[] expectedColumns = {6, 14, 13, 8, 8, 19, 7, 8};
        for (int index = 0; index < expectedColumns.length; index++) {
            long statementId = index + 1;
            OperationResponse reply = switch (index) {
                case 0 -> session.backend().getPrimaryKeys(
                    session.id(), statementId, "memory", "default", "t", 10, 0);
                case 1 -> session.backend().getForeignKeys(
                    session.id(), statementId, "memory", "default", "t",
                    "memory", "default", "t2", 10, 0);
                case 2 -> session.backend().getStatistics(
                    session.id(), statementId, "memory", "default", "t", 0, 0, 10, 0);
                case 3 -> session.backend().getSpecialColumns(
                    session.id(), statementId, "memory", "default", "t", 1, 0, 1, 10, 0);
                case 4 -> session.backend().getProcedures(
                    session.id(), statementId, "memory", "default", null, 10, 0);
                case 5 -> session.backend().getProcedureColumns(
                    session.id(), statementId, "memory", "default", null, null, 10, 0);
                case 6 -> session.backend().getTablePrivileges(
                    session.id(), statementId, "memory", "default", "t", 10, 0);
                default -> session.backend().getColumnPrivileges(
                    session.id(), statementId, "memory", "default", "t", null, 10, 0);
            };
            assertTrue(reply.getSuccess(), "case " + index + ": " + reply.getErrorMessage());
            assertEquals(expectedColumns[index], reply.getResult().getColumnsCount(),
                "case " + index);
            assertEquals(0, reply.getPage().getRowsCount(), "case " + index);
            assertEquals(0L, reply.getPage().getRowCount(), "case " + index);
        }
    }

    @Test
    void tablePrivilegesQueryInformationSchema() {
        FakeDb db = new FakeDb();
        ResultSetMetaData meta = FakeJdbc.meta(
            new FakeJdbc.ColumnDef("table_catalog", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("table_schema", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("table_name", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("grantor", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("grantee", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("privilege_type", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable),
            new FakeJdbc.ColumnDef("is_grantable", Types.VARCHAR, "varchar", 0, 0,
                ResultSetMetaData.columnNullable));
        db.preparedQueryResult = () -> FakeJdbc.resultSet(meta, List.<Object[]>of(
            new Object[] {"memory", "default", "customers", "admin", "alice", "SELECT", "YES"}));
        Session session = connect(db);
        OperationResponse reply = session.backend().getTablePrivileges(
            session.id(), 1, null, "def%", "cust%", 10, 4096);
        assertTrue(reply.getSuccess(), reply.getErrorMessage());
        assertEquals(7, reply.getResult().getColumnsCount());
        assertEquals(1, reply.getPage().getRowsCount());
        assertEquals("memory", cellText(reply, 0, 0));
        assertEquals("customers", cellText(reply, 0, 2));
        assertEquals("alice", cellText(reply, 0, 4));
        assertEquals("SELECT", cellText(reply, 0, 5));
        assertEquals("YES", cellText(reply, 0, 6));
        assertTrue(db.executed.get(0).contains("table_privileges"), db.executed.get(0));
        assertTrue(db.executed.get(0).contains("\"memory\".information_schema"),
            db.executed.get(0));
        assertEquals(List.of("def%", "cust%"), db.bound);
    }

    @Test
    void getTypeInfoFiltersAndHonorsOdbcVersion() {
        FakeDb db = new FakeDb();
        Session session = connect(db);
        OperationResponse all = session.backend().getTypeInfo(
            session.id(), 1, 0, 5, 0);
        assertTrue(all.getSuccess(), all.getErrorMessage());
        assertEquals(19, all.getResult().getColumnsCount());
        assertEquals(5, all.getPage().getRowsCount());
        assertEquals(15L, all.getPage().getRowCount());
        assertTrue(all.getPage().getHasMore());

        OperationResponse rest = session.backend().fetch(
            session.id(), 1, 20, 4096, 0, 0, 0);
        assertTrue(rest.getSuccess(), rest.getErrorMessage());
        assertEquals(10, rest.getPage().getRowsCount());
        assertEquals(6L, rest.getPage().getFirstRow());
        assertFalse(rest.getPage().getHasMore());

        OperationResponse integer = session.backend().getTypeInfo(
            session.id(), 2, 4, 10, 0);
        assertTrue(integer.getSuccess());
        assertEquals(1, integer.getPage().getRowsCount());
        assertEquals("integer", integer.getPage().getRows(0).getCells(0).getValue().getText());

        OperationResponse empty = session.backend().getTypeInfo(
            session.id(), 3, 2, 10, 0);
        assertTrue(empty.getSuccess());
        assertEquals(0, empty.getPage().getRowsCount());

        OperationResponse invalid = session.backend().getTypeInfo(
            session.id(), 4, 999, 10, 0);
        assertFalse(invalid.getSuccess());
        assertEquals("HY004", invalid.getSqlState());

        assertTrue(session.backend().setEnvAttr(200, 2).getSuccess());
        OperationResponse odbc2 = session.backend().getTypeInfo(
            session.id(), 5, 9, 10, 0);
        assertTrue(odbc2.getSuccess());
        assertEquals(1, odbc2.getPage().getRowsCount());
        assertEquals("date", odbc2.getPage().getRows(0).getCells(0).getValue().getText());
    }

    @Test
    void enumerateCatalogsAndSchemas() {
        FakeDb db = new FakeDb();
        ResultSetMetaData meta = FakeJdbc.meta(new FakeJdbc.ColumnDef(
            "Catalog", Types.VARCHAR, "varchar", 0, 0, ResultSetMetaData.columnNoNulls));
        db.results.put("SHOW CATALOGS", () -> FakeJdbc.resultSet(meta, List.of(
            new Object[] {"tpch"}, new Object[] {"memory"}, new Object[] {"MEMORY"},
            new Object[] {"jmx"})));
        db.results.put("SHOW SCHEMAS FROM \"memory\"", () -> FakeJdbc.resultSet(
            FakeJdbc.meta(new FakeJdbc.ColumnDef(
                "Schema", Types.VARCHAR, "varchar", 0, 0, ResultSetMetaData.columnNoNulls)),
            List.of(new Object[] {"information_schema"}, new Object[] {"default"})));
        Session session = connect(db);

        EnumerateResponse databases = session.backend().enumerate(
            session.id(), EnumerateScope.ENUMERATE_SCOPE_DATABASES, 2);
        assertTrue(databases.getSupported());
        assertTrue(databases.getSuccess());
        assertEquals(List.of("jmx", "memory"), databases.getNamesList());
        assertTrue(databases.getTruncated());

        EnumerateResponse allDatabases = session.backend().enumerate(
            session.id(), EnumerateScope.ENUMERATE_SCOPE_DATABASES, 0);
        assertEquals(List.of("jmx", "memory", "tpch"), allDatabases.getNamesList());
        assertFalse(allDatabases.getTruncated());

        EnumerateResponse schemas = session.backend().enumerate(
            session.id(), EnumerateScope.ENUMERATE_SCOPE_SCHEMAS, 0);
        assertTrue(schemas.getSuccess());
        assertEquals(List.of("default", "information_schema"), schemas.getNamesList());
        assertFalse(schemas.getTruncated());

        db.catalog = null;
        EnumerateResponse noCatalog = session.backend().enumerate(
            session.id(), EnumerateScope.ENUMERATE_SCOPE_SCHEMAS, 0);
        assertTrue(noCatalog.getSupported());
        assertTrue(noCatalog.getSuccess());
        assertEquals(0, noCatalog.getNamesCount());

        EnumerateResponse unknown = session.backend().enumerate(
            session.id(), EnumerateScope.ENUMERATE_SCOPE_UNSPECIFIED, 0);
        assertFalse(unknown.getSupported());
    }

    @Test
    void connectionAttributesTrackCatalogAndAccessMode() {
        FakeDb db = new FakeDb();
        db.catalog = null;
        Session session = connect(db);
        AttributeResponse emptyCatalog = session.backend().getConnectionAttribute(session.id(), 109);
        assertTrue(emptyCatalog.getSuccess());
        assertEquals("", emptyCatalog.getText());

        assertTrue(session.backend().setConnectionAttribute(
            session.id(), 101, 1L, null).getSuccess());
        assertTrue(db.setReadOnlyCalled);
        assertTrue(db.readOnly);

        assertTrue(session.backend().setConnectionAttribute(
            session.id(), 109, null, "tpch").getSuccess());
        assertEquals("tpch", db.catalog);
        assertEquals("tpch",
            session.backend().getConnectionAttribute(session.id(), 109).getText());
    }

    private static long cellLong(OperationResponse reply, int row, int column) {
        return reply.getPage().getRows(row).getCells(column).getValue().getInteger();
    }

    private static String cellText(OperationResponse reply, int row, int column) {
        return reply.getPage().getRows(row).getCells(column).getValue().getText();
    }
}
