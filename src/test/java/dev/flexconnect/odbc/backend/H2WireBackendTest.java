package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.proto.AuthMaterial;
import dev.flexconnect.odbc.proto.Cell;
import dev.flexconnect.odbc.proto.CertificateAuth;
import dev.flexconnect.odbc.proto.CertificateStore;
import dev.flexconnect.odbc.proto.DescribeParamResponse;
import dev.flexconnect.odbc.proto.Diagnostic;
import dev.flexconnect.odbc.proto.FileCertificate;
import dev.flexconnect.odbc.proto.IntegratedAuth;
import dev.flexconnect.odbc.proto.GetInfoResponse;
import dev.flexconnect.odbc.proto.OAuth2Auth;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.OperationStatus;
import dev.flexconnect.odbc.proto.Page;
import dev.flexconnect.odbc.proto.Parameter;
import dev.flexconnect.odbc.proto.RefreshAuthResponse;
import dev.flexconnect.odbc.proto.Row;
import dev.flexconnect.odbc.proto.SetPosOperation;
import dev.flexconnect.odbc.proto.SetPosRequest;
import dev.flexconnect.odbc.proto.SetPosValue;
import dev.flexconnect.odbc.proto.StoreCertificate;
import dev.flexconnect.odbc.proto.TimestampValue;
import dev.flexconnect.odbc.proto.Value;
import dev.flexconnect.odbc.support.TestData;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The wire surface of {@link H2Backend} (ADR 0015 section 2, ADR 0012, ADR 0018
 * section 1). The dispatch, connection, cursor, static-snapshot, batch,
 * attribute, parameter, and information policy is H2's inherited wire layer;
 * H2 supplies the query rows. These are the wire behaviors the H2 sample keeps
 * byte-for-byte identical.
 */
class H2WireBackendTest {
    private static final String CATALOG = "flex_odbc_test";
    private static final String SCHEMA = "dbo";

    private record Connected(H2Backend backend, long connectionId) {}

    private static Connected connected() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        return new Connected(backend, connectionId);
    }

    @Test
    void acceptsTheIntegratedMarker() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();

        for (boolean allowUi : new boolean[] {false, true}) {
            OperationResponse reply = backend.connect(
                connectionId,
                "DSN=mock;Trusted_Connection=yes",
                AuthMaterial.newBuilder()
                    .setIntegrated(IntegratedAuth.newBuilder().setAllowUi(allowUi))
                    .build());

            assertTrue(reply.getSuccess(), reply.getErrorMessage());
        }
    }

    @Test
    void acceptsTheCertificateMarker() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();

        OperationResponse store = backend.connect(
            connectionId,
            "DSN=mock;CertificateThumbprint=0123456789abcdef0123456789abcdef01234567",
            AuthMaterial.newBuilder()
                .setCertificate(CertificateAuth.newBuilder()
                    .setStore(StoreCertificate.newBuilder()
                        .setStore(CertificateStore.CERTIFICATE_STORE_CURRENT_USER)
                        .setThumbprint(
                            "0123456789abcdef0123456789abcdef01234567")))
                .build());
        assertTrue(store.getSuccess(), store.getErrorMessage());
        assertEquals("store", backend.certificateSource(connectionId));

        OperationResponse file = backend.connect(
            connectionId,
            "DSN=mock;CertificateFile=C:\\flex-test\\client.pfx",
            AuthMaterial.newBuilder()
                .setCertificate(CertificateAuth.newBuilder()
                    .setFile(FileCertificate.newBuilder()
                        .setCertificateFile("C:\\flex-test\\client.pfx")))
                .build());
        assertTrue(file.getSuccess(), file.getErrorMessage());
        assertEquals("file", backend.certificateSource(connectionId));
    }

    private static List<Row> collectColumns(
            H2Backend backend,
            long connectionId,
            long statementId,
            OperationResponse first) {
        List<Row> rows = new ArrayList<>(first.getPage().getRowsList());
        boolean hasMore = first.getPage().getHasMore();
        while (hasMore) {
            OperationResponse next = backend.fetch(connectionId, statementId, 0);
            rows.addAll(next.getPage().getRowsList());
            hasMore = next.getPage().getHasMore();
        }
        return rows;
    }

    @Test
    void allocatesConnectsAndDisconnects() {
        Connected fixture = connected();

        assertTrue(fixture.backend().disconnect(fixture.connectionId()).getSuccess());
        assertTrue(fixture.backend().freeConnect(fixture.connectionId()).getSuccess());
    }

    @Test
    void rejectsFailingConnectionString() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();

        assertEquals("08001", backend.connect(connectionId, "  ").getSqlState());
        assertEquals("28000", backend.connect(connectionId, "DSN=FAIL").getSqlState());
    }

    @Test
    void rejectsUnknownConnections() {
        H2Backend backend = TestData.backend();

        assertEquals("HY000", backend.connect(99, "DSN=mock").getSqlState());
        assertEquals("08003", backend.disconnect(99).getSqlState());
    }

    @Test
    void validatesEnvironmentAttributes() {
        H2Backend backend = TestData.backend();

        assertTrue(backend.setEnvAttr(200, 3).getSuccess());
        assertEquals("HY024", backend.setEnvAttr(200, 99).getSqlState());
        assertEquals("HY092", backend.setEnvAttr(1234, 3).getSqlState());
    }

    @Test
    void execDirectReturnsTheFirstPage() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select customer_id from customers order by customer_id",
            0);

        assertTrue(response.getSuccess());
        assertEquals("customer_id", response.getResult().getColumns(0).getName());
        assertEquals(2, response.getPage().getRowsCount());
        assertTrue(response.getPage().getHasMore());
        assertEquals(1L, response.getPage().getRows(0).getCells(0).getValue().getInteger());
        assertEquals(2L, response.getPage().getRows(1).getCells(0).getValue().getInteger());
    }

    @Test
    void execDirectRoundTripsA38DigitDecimalInTheWideWireForm() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select cast(99999999999999999999999999999999999999 as decimal(38,0))"
                + " as wide_decimal",
            0);

        assertTrue(response.getSuccess(), response.getErrorMessage());
        assertEquals(3, response.getResult().getColumns(0).getTypeCode());
        assertEquals(38L, response.getResult().getColumns(0).getColumnSize());
        dev.flexconnect.odbc.proto.DecimalValue decimal = response.getPage()
            .getRows(0).getCells(0).getValue().getDecimalValue();
        assertFalse(decimal.getUnscaledBe().isEmpty(),
            "a value beyond 64 bits carries the wide unscaled_be form");
        assertEquals(
            new java.math.BigInteger("99999999999999999999999999999999999999"),
            dev.flexconnect.odbc.model.DecimalValue.fromUnscaledBe(
                decimal.getUnscaledBe().toByteArray()));
    }

    @Test
    void execDirectRejectsADecimalWiderThan38Digits() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select cast(100000000000000000000000000000000000000 as decimal(39,0))"
                + " as wide_decimal",
            0);

        assertFalse(response.getSuccess(), "a 39-digit decimal is out of range");
        assertEquals("22003", response.getSqlState());
    }

    @Test
    void staticExecuteRetainsABoundedSnapshotAndPagesByStartRow() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select customer_id from customers order by customer_id",
            List.of(),
            0,
            true,
            3);

        assertTrue(response.getSuccess());
        assertEquals(2, response.getPage().getRowsCount());
        assertEquals(1L, response.getPage().getFirstRow());
        assertEquals(3L, response.getPage().getRowCount());
        assertTrue(response.getPage().getHasMore());

        OperationResponse second = fixture.backend().fetch(fixture.connectionId(), 1, 0, 3);
        assertEquals(1, second.getPage().getRowsCount());
        assertEquals(3L, second.getPage().getFirstRow());
        assertEquals(3L, second.getPage().getRowCount());
        assertFalse(second.getPage().getHasMore());

        // A request past the end echoes the requested start.
        OperationResponse past = fixture.backend().fetch(fixture.connectionId(), 1, 0, 4);
        assertEquals(0, past.getPage().getRowsCount());
        assertEquals(4L, past.getPage().getFirstRow());
        assertEquals(3L, past.getPage().getRowCount());
    }

    @Test
    void setPosUpdatesAndRefreshesTheStaticSnapshot() {
        Connected fixture = connected();
        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select customer_id from customers order by customer_id",
            List.of(),
            0,
            true,
            0).getSuccess());

        SetPosRequest update = SetPosRequest.newBuilder()
            .setConnectionId(fixture.connectionId())
            .setStatementId(1)
            .setRowNumber(1)
            .setOperation(SetPosOperation.SET_POS_OPERATION_UPDATE)
            .addValues(SetPosValue.newBuilder()
                .setColumn(1)
                .setValue(Cell.newBuilder()
                    .setNull(false)
                    .setValue(Value.newBuilder().setInteger(42))))
            .build();
        assertTrue(fixture.backend().setPos(fixture.connectionId(), 1, update).getSuccess());

        SetPosRequest refresh = SetPosRequest.newBuilder()
            .setConnectionId(fixture.connectionId())
            .setStatementId(1)
            .setRowNumber(1)
            .setOperation(SetPosOperation.SET_POS_OPERATION_REFRESH)
            .build();
        OperationResponse refreshed = fixture.backend().setPos(fixture.connectionId(), 1, refresh);
        assertTrue(refreshed.getSuccess());
        assertEquals(
            42L, refreshed.getPage().getRows(0).getCells(0).getValue().getInteger());
    }

    @Test
    void catalogPagesReportTheSnapshotAndSliceByStartRow() {
        Connected fixture = connected();

        OperationResponse first = fixture.backend().getTables(
            fixture.connectionId(), 1, null, null, null, null, 1);
        assertEquals(1, first.getPage().getRowsCount());
        assertEquals(1L, first.getPage().getFirstRow());
        assertEquals(2L, first.getPage().getRowCount());
        assertTrue(first.getPage().getHasMore());

        OperationResponse second = fixture.backend().fetch(fixture.connectionId(), 1, 1, 2);
        assertEquals(1, second.getPage().getRowsCount());
        assertEquals(2L, second.getPage().getFirstRow());
        assertEquals(2L, second.getPage().getRowCount());
        assertFalse(second.getPage().getHasMore());
    }

    @Test
    void staticPagesCarryBookmarksAndFetchByBookmark() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select customer_id from customers order by customer_id",
            List.of(),
            2,
            true,
            0);
        assertTrue(response.getSuccess());
        assertEquals(1L, response.getPage().getFirstRow());
        assertEquals(1L, response.getPage().getRows(0).getBookmark());
        assertEquals(2L, response.getPage().getRows(1).getBookmark());

        // A bookmark fetch resolves the named row plus its offset.
        OperationResponse byBookmark =
            fixture.backend().fetch(fixture.connectionId(), 1, 2, 0, 2, 0);
        assertTrue(byBookmark.getSuccess());
        assertEquals(2L, byBookmark.getPage().getFirstRow());
        assertEquals(2L, byBookmark.getPage().getRows(0).getBookmark());

        OperationResponse offset =
            fixture.backend().fetch(fixture.connectionId(), 1, 2, 0, 1, 1);
        assertTrue(offset.getSuccess());
        assertEquals(2L, offset.getPage().getFirstRow());
        assertEquals(2L, offset.getPage().getRows(0).getBookmark());

        // A bookmark past the snapshot is the reference's invalid bookmark, and
        // its full record names the native error and the targeted row.
        OperationResponse past =
            fixture.backend().fetch(fixture.connectionId(), 1, 2, 0, 99, 0);
        assertFalse(past.getSuccess());
        assertEquals("HY111", past.getSqlState());
        assertEquals(1, past.getDiagnosticsCount());
        Diagnostic record = past.getDiagnostics(0);
        assertEquals("HY111", record.getSqlState());
        assertEquals(111, record.getNativeError());
        assertEquals(99L, record.getRowNumber());
        assertEquals(0, record.getColumnNumber());
    }

    private static Parameter integerParameter(long integer) {
        return Parameter.newBuilder()
            .setNumber(1)
            .setSqlType(4)
            .setValue(Cell.newBuilder()
                .setNull(false)
                .setValue(Value.newBuilder().setInteger(integer)))
            .build();
    }

    @Test
    void execDirectSubstitutesBoundParameters() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select name from customers where customer_id = ?",
            List.of(integerParameter(2)),
            0);

        assertTrue(response.getSuccess());
        assertEquals(1, response.getResult().getColumnsCount());
        assertEquals(1, response.getPage().getRowsCount());
        assertEquals("Bob", response.getPage().getRows(0).getCells(0).getValue().getText());
    }

    @Test
    void executeSubstitutesTheCurrentParameterValues() {
        Connected fixture = connected();
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "select name from customers where customer_id = ?").getSuccess());

        OperationResponse first = fixture.backend().execute(
            fixture.connectionId(), 1, List.of(integerParameter(1)), 0);
        assertEquals("Alice", first.getPage().getRows(0).getCells(0).getValue().getText());

        OperationResponse second = fixture.backend().execute(
            fixture.connectionId(), 1, List.of(integerParameter(2)), 0);
        assertEquals("Bob", second.getPage().getRows(0).getCells(0).getValue().getText());
    }

    private static Parameter outputParameter(int number, int sqlType) {
        return Parameter.newBuilder()
            .setNumber(number)
            .setSqlType(sqlType)
            .setInputOutputType(4)
            .build();
    }

    private static Parameter textParameter(int number, String text) {
        return Parameter.newBuilder()
            .setNumber(number)
            .setSqlType(12)
            .setValue(Cell.newBuilder()
                .setNull(false)
                .setValue(Value.newBuilder().setText(text)))
            .build();
    }

    private static Parameter timestampParameter(
            int number, int year, int month, int day, int hour, int minute, int second) {
        return Parameter.newBuilder()
            .setNumber(number)
            .setSqlType(93)
            .setValue(Cell.newBuilder()
                .setNull(false)
                .setValue(Value.newBuilder().setTimestamp(
                    TimestampValue.newBuilder()
                        .setYear(year)
                        .setMonth(month)
                        .setDay(day)
                        .setHour(hour)
                        .setMinute(minute)
                        .setSecond(second)
                        .setNanosecond(0))))
            .build();
    }

    @Test
    void boundValuePredicatesMatchTheFixtureCustomers() {
        Connected fixture = connected();

        OperationResponse byName = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select name from customers where name = ?",
            List.of(textParameter(1, "Alice")),
            0);
        assertTrue(byName.getSuccess(), byName.getSqlState());
        assertEquals("Alice", byName.getPage().getRows(0).getCells(0).getValue().getText());

        OperationResponse byTimestamp = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select name from customers where created_at = ?",
            List.of(timestampParameter(1, 2023, 1, 15, 10, 30, 0)),
            0);
        assertTrue(byTimestamp.getSuccess(), byTimestamp.getSqlState());
        assertEquals(
            "Alice", byTimestamp.getPage().getRows(0).getCells(0).getValue().getText());

        OperationResponse byDate = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select name from customers where cast(created_at as date) = ?",
            List.of(timestampParameter(1, 2023, 1, 15, 0, 0, 0)),
            0);
        assertTrue(byDate.getSuccess(), byDate.getSqlState());
        assertEquals("Alice", byDate.getPage().getRows(0).getCells(0).getValue().getText());

        OperationResponse noDate = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select name from customers where cast(created_at as date) = ?",
            List.of(timestampParameter(1, 2024, 1, 1, 0, 0, 0)),
            0);
        assertTrue(noDate.getSuccess(), noDate.getSqlState());
        assertEquals(0, noDate.getPage().getRowsCount());
    }

    @Test
    void echoProcedureReturnsInputPlusOneForInputOutputAndOutputOnlyBindings() {
        Connected fixture = connected();
        String create = "create procedure dbo.usp_parameter_echo @in int, @out int output as"
            + " begin set nocount on; set @out = @in + 1; end";
        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(), 1, create, 0).getSuccess());

        Parameter inputOutput = Parameter.newBuilder()
            .setNumber(2)
            .setSqlType(4)
            .setInputOutputType(2)
            .setValue(Cell.newBuilder()
                .setNull(false)
                .setValue(Value.newBuilder().setInteger(0)))
            .build();
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(), 1, "{call usp_parameter_echo(?, ?)}").getSuccess());
        OperationResponse inputOutputReply = fixture.backend().execute(
            fixture.connectionId(), 1, List.of(integerParameter(3), inputOutput), 0);
        assertTrue(inputOutputReply.getSuccess(), inputOutputReply.getSqlState());
        assertEquals(1, inputOutputReply.getOutputParametersCount());
        assertEquals(2, inputOutputReply.getOutputParameters(0).getNumber());
        assertEquals(
            4L, inputOutputReply.getOutputParameters(0).getValue().getValue().getInteger());

        OperationResponse outputOnlyReply = fixture.backend().execute(
            fixture.connectionId(),
            1,
            List.of(integerParameter(3), outputParameter(2, 4)),
            0);
        assertTrue(outputOnlyReply.getSuccess(), outputOnlyReply.getSqlState());
        assertEquals(1, outputOnlyReply.getOutputParametersCount());
        assertEquals(2, outputOnlyReply.getOutputParameters(0).getNumber());
        assertEquals(
            4L, outputOnlyReply.getOutputParameters(0).getValue().getValue().getInteger());

        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "drop procedure dbo.usp_parameter_echo",
            List.of(integerParameter(3), outputParameter(2, 4)),
            0).getSuccess());
    }

    @Test
    void execDirectAttachesDeterministicOutputParameters() {
        Connected fixture = connected();

        Parameter inputOutput = Parameter.newBuilder()
            .setNumber(1)
            .setSqlType(4)
            .setValue(Cell.newBuilder()
                .setNull(false)
                .setValue(Value.newBuilder().setInteger(1)))
            .setInputOutputType(2)
            .build();
        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select name from customers where customer_id = ?",
            List.of(inputOutput),
            0);

        assertTrue(response.getSuccess());
        assertEquals(
            "Alice", response.getPage().getRows(0).getCells(0).getValue().getText());
        assertEquals(1, response.getOutputParametersCount());
        assertEquals(1, response.getOutputParameters(0).getNumber());
        assertEquals(
            41L, response.getOutputParameters(0).getValue().getValue().getInteger());

        OperationResponse inputOnly = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select name from customers where customer_id = ?",
            List.of(integerParameter(2)),
            0);
        assertEquals(0, inputOnly.getOutputParametersCount());
    }

    @Test
    void outputOnlyBindingsAreNotSubstitutedAndOutputNullIsANullCell() {
        Connected fixture = connected();
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "select name from customers where customer_id = 1").getSuccess());

        OperationResponse response = fixture.backend().execute(
            fixture.connectionId(), 1, List.of(outputParameter(1, 12)), 0);
        assertTrue(response.getSuccess());
        assertEquals(1, response.getOutputParametersCount());
        assertEquals(
            "output-1", response.getOutputParameters(0).getValue().getValue().getText());

        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "select name from customers where customer_id = 1 -- OUTPUT_NULL").getSuccess());
        OperationResponse nulls = fixture.backend().execute(
            fixture.connectionId(), 1, List.of(outputParameter(1, 12)), 0);
        assertTrue(nulls.getSuccess());
        assertEquals(1, nulls.getOutputParametersCount());
        assertTrue(nulls.getOutputParameters(0).getValue().getNull());

        OperationResponse failed = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "not modeled",
            List.of(outputParameter(1, 12)),
            0);
        assertFalse(failed.getSuccess());
        assertEquals(0, failed.getOutputParametersCount());
    }

    @Test
    void markerCountMismatchIs07002() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select name from customers where customer_id = ?",
            0);

        assertFalse(response.getSuccess());
        assertEquals("07002", response.getSqlState());
    }

    @Test
    void pagesContinueUntilNoRowsRemain() {
        Connected fixture = connected();
        fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select customer_id from customers order by customer_id",
            0);

        assertEquals(2, fixture.backend().fetch(fixture.connectionId(), 1, 0)
            .getPage().getRowsCount());
        OperationResponse last = fixture.backend().fetch(fixture.connectionId(), 1, 0);
        assertEquals(2, last.getPage().getRowsCount());
        assertFalse(last.getPage().getHasMore());
        assertTrue(fixture.backend().fetch(fixture.connectionId(), 1, 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void execDirectReturnsNoRowsForAnEmptyResultSet() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select customer_id from customers where 1 = 0",
            0);

        assertTrue(response.getSuccess());
        assertEquals(1, response.getResult().getColumnsCount());
        assertTrue(response.getPage().getRowsList().isEmpty());
    }

    @Test
    void fetchReturnsAnEmptyPage() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().fetch(fixture.connectionId(), 1, 0);

        assertTrue(response.getSuccess());
        assertTrue(response.getPage().getRowsList().isEmpty());
    }

    @Test
    void fetchRequiresConnectedConnection() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();

        assertEquals("08003", backend.fetch(connectionId, 1, 0).getSqlState());
        assertEquals("08003", backend.fetch(99, 1, 0).getSqlState());
    }

    @Test
    void execDirectRequiresConnectedConnection() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();

        assertEquals("08003", backend.execDirect(connectionId, 1, "select 1", 0).getSqlState());
        assertEquals("08003", backend.execDirect(99, 1, "select 1", 0).getSqlState());
    }

    /** A text with no catalog entry reaches H2, so its failure is not HYC00. */
    private static void assertReachesH2Failure(OperationResponse reply) {
        assertFalse(reply.getSuccess());
        assertEquals(5, reply.getSqlState().length(), reply.getSqlState());
        assertNotEquals("HYC00", reply.getSqlState());
        assertFalse(reply.getErrorMessage().isEmpty(), "an H2 failure carries a diagnostic");
        assertNotEquals("IM001", reply.getSqlState());
        assertFalse(reply.hasResult(), "a failed execution returns no result");
    }

    @Test
    void execDirectRunsUnnormalizedTextOnH2() {
        Connected fixture = connected();
        // The host normalizer rewrites a bracketed identifier to a double-quoted
        // one; the catalog stores only that ANSI output (ADR 0017 §3). Built from
        // char constants so the source stays ASCII: `café😀` and `😀ab`.
        String cafeEmoji = "caf" + (char) 0x00E9 + (char) 0xD83D + (char) 0xDE00;
        String emojiAb = "" + (char) 0xD83D + (char) 0xDE00 + "ab";

        for (String alias : new String[] {cafeEmoji, emojiAb}) {
            OperationResponse normalized = fixture.backend().execDirect(
                fixture.connectionId(),
                1,
                "select name as \"" + alias + "\" from customers where 1 = 0",
                0);

            assertTrue(normalized.getSuccess(), normalized.getErrorMessage());
            assertEquals(1, normalized.getResult().getColumnsCount());
            assertEquals(alias, normalized.getResult().getColumns(0).getName());
            assertEquals(-9, normalized.getResult().getColumns(0).getTypeCode());
            assertEquals(64L, normalized.getResult().getColumns(0).getColumnSize());
            assertTrue(normalized.getPage().getRowsList().isEmpty());

            // The raw bracketed spelling is not a catalog key, so it executes on
            // H2 as received; H2 rejects `[...]` with its own SQLSTATE.
            assertReachesH2Failure(fixture.backend().execDirect(
                fixture.connectionId(),
                1,
                "select name as [" + alias + "] from customers where 1 = 0",
                0));
        }

        // `TOP` is not a catalog key, but H2 accepts it, so the fallback serves
        // JDBC-derived metadata: VARCHAR 12, not the catalog's WVARCHAR -9.
        OperationResponse top = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select top 1 name from customers order by customer_id",
            0);
        assertTrue(top.getSuccess(), top.getSqlState());
        assertEquals("name", top.getResult().getColumns(0).getName());
        assertEquals(12, top.getResult().getColumns(0).getTypeCode());
        assertEquals(64L, top.getResult().getColumns(0).getColumnSize());
        assertEquals(1, top.getPage().getRowsCount());
        assertEquals("Alice", top.getPage().getRows(0).getCells(0).getValue().getText());

        // A `{ fn convert(...) }` escape that reaches the backend unnormalized
        // is not a catalog key; H2 rejects the raw spelling with its SQLSTATE.
        assertReachesH2Failure(fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select { fn convert(customer_id, SQL_INTEGER) } from customers",
            0));
    }

    @Test
    void unknownTableReachesH2() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select * from nowhere",
            0);

        assertReachesH2Failure(response);
        assertEquals("42S02", response.getSqlState());
    }

    @Test
    void arbitrarySelectReturnsJdbcDerivedMetadata() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select customer_id as customer_ref, name as customer_name"
                + " from customers order by customer_id",
            0);

        assertTrue(response.getSuccess(), response.getSqlState());
        assertEquals(2, response.getResult().getColumnsCount());
        assertEquals("customer_ref", response.getResult().getColumns(0).getName());
        assertEquals(4, response.getResult().getColumns(0).getTypeCode());
        assertEquals(10L, response.getResult().getColumns(0).getColumnSize());
        assertEquals(0, response.getResult().getColumns(0).getDecimalDigits());
        assertFalse(response.getResult().getColumns(0).getNullable());
        assertEquals("customer_name", response.getResult().getColumns(1).getName());
        assertEquals(12, response.getResult().getColumns(1).getTypeCode());
        assertEquals(64L, response.getResult().getColumns(1).getColumnSize());
        assertEquals(0, response.getResult().getColumns(1).getDecimalDigits());
        assertFalse(response.getResult().getColumns(1).getNullable());
        assertEquals(2, response.getPage().getRowsCount());
        assertTrue(response.getPage().getHasMore());
        assertEquals(1L, response.getPage().getRows(0).getCells(0).getValue().getInteger());
        assertEquals("Alice", response.getPage().getRows(0)
            .getCells(1).getValue().getText());
    }

    @Test
    void arbitraryDmlReportsTheJdbcUpdateCount() {
        Connected fixture = connected();

        OperationResponse update = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "update customers set name = name where customer_id <= 4",
            0);
        assertTrue(update.getSuccess(), update.getSqlState());
        assertTrue(update.hasAffectedRows());
        assertEquals(4L, update.getAffectedRows());
        assertFalse(update.hasResult());
        assertFalse(update.hasPage());

        OperationResponse insert = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "insert into customers (customer_id, name, country, created_at,"
                + " credit_limit, active, rating) values (42, 'Zed', 'US',"
                + " timestamp '2024-01-01 00:00:00', 10.00, true, 1.0)",
            0);
        assertTrue(insert.getSuccess(), insert.getSqlState());
        assertTrue(insert.hasAffectedRows());
        assertEquals(1L, insert.getAffectedRows());

        // A zero-row DML reports an explicit zero count.
        OperationResponse zero = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "delete from customers where customer_id = 99",
            0);
        assertTrue(zero.getSuccess(), zero.getSqlState());
        assertTrue(zero.hasAffectedRows());
        assertEquals(0L, zero.getAffectedRows());
    }

    @Test
    void arbitraryDmlUnderNocountReportsUnavailableCount() {
        Connected fixture = connected();

        OperationResponse nocount = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "set nocount on",
            0);
        assertTrue(nocount.getSuccess(), nocount.getSqlState());

        OperationResponse update = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "update customers set name = name where customer_id <= 2",
            0);
        assertTrue(update.getSuccess(), update.getSqlState());
        assertTrue(update.hasAffectedRowsUnavailable());
        assertFalse(update.hasAffectedRows());
        assertFalse(update.hasResult());
        assertFalse(update.hasPage());
    }

    @Test
    void arbitraryDdlSucceedsWithoutACount() {
        Connected fixture = connected();

        OperationResponse ddl = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "create table arbitrary_ddl (id int not null, name varchar(20) null)",
            0);

        assertTrue(ddl.getSuccess(), ddl.getSqlState());
        assertFalse(ddl.hasAffectedRows());
        assertFalse(ddl.hasAffectedRowsUnavailable());
        assertFalse(ddl.hasResult());
        assertFalse(ddl.hasPage());
    }

    @Test
    void arbitraryBatchServesEachResultOnAdvance() {
        Connected fixture = connected();

        OperationResponse first = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select count(*) as n from customers;"
                + " update customers set name = name where customer_id <= 4;"
                + " create table arbitrary_batch (id int not null)",
            0);
        assertTrue(first.getSuccess(), first.getSqlState());
        assertEquals(1, first.getResult().getColumnsCount());
        assertEquals("n", first.getResult().getColumns(0).getName());
        assertEquals(-5, first.getResult().getColumns(0).getTypeCode());
        assertEquals(1, first.getPage().getRowsCount());
        assertEquals(6L, first.getPage().getRows(0).getCells(0).getValue().getInteger());

        OperationResponse second =
            fixture.backend().moreResults(fixture.connectionId(), 1, 0);
        assertTrue(second.getSuccess(), second.getSqlState());
        assertTrue(second.hasAffectedRows());
        assertEquals(4L, second.getAffectedRows());

        // The DDL item is a plain non-query: success with no count and no result.
        OperationResponse third =
            fixture.backend().moreResults(fixture.connectionId(), 1, 0);
        assertTrue(third.getSuccess(), third.getSqlState());
        assertFalse(third.hasAffectedRows());
        assertFalse(third.hasAffectedRowsUnavailable());
        assertFalse(third.hasResult());

        OperationResponse exhausted =
            fixture.backend().moreResults(fixture.connectionId(), 1, 0);
        assertFalse(exhausted.getSuccess());
        assertEquals(OperationStatus.OPERATION_STATUS_NO_DATA, exhausted.getStatus());
    }

    @Test
    void preparedUnknownSelectReturnsJdbcMetadata() {
        Connected fixture = connected();
        String sql = "select customer_id as customer_ref, name as customer_name"
            + " from customers order by customer_id";

        OperationResponse prepared = fixture.backend().prepare(
            fixture.connectionId(), 1, sql);
        assertTrue(prepared.getSuccess());
        // Prepare returns no metadata for unrecognised SQL and defers
        // validation to execute.
        assertFalse(prepared.hasResult());

        OperationResponse executed =
            fixture.backend().execute(fixture.connectionId(), 1, 0);
        assertTrue(executed.getSuccess(), executed.getSqlState());
        assertEquals(2, executed.getResult().getColumnsCount());
        assertEquals("customer_ref", executed.getResult().getColumns(0).getName());
        assertEquals(4, executed.getResult().getColumns(0).getTypeCode());
        assertEquals(10L, executed.getResult().getColumns(0).getColumnSize());
        assertEquals("customer_name", executed.getResult().getColumns(1).getName());
        assertEquals(12, executed.getResult().getColumns(1).getTypeCode());
        assertEquals(64L, executed.getResult().getColumns(1).getColumnSize());
        assertEquals(2, executed.getPage().getRowsCount());
        assertEquals("Alice", executed.getPage().getRows(0)
            .getCells(1).getValue().getText());
    }

    @Test
    void wireCallEscapeServesTheCatalogRows() {
        Connected fixture = connected();

        OperationResponse first = fixture.backend().execDirect(
            fixture.connectionId(), 1, "{call usp_customers}", 0);
        assertTrue(first.getSuccess(), first.getSqlState());
        assertEquals(2, first.getResult().getColumnsCount());
        assertEquals("customer_id", first.getResult().getColumns(0).getName());
        assertEquals(4, first.getResult().getColumns(0).getTypeCode());
        assertEquals(10L, first.getResult().getColumns(0).getColumnSize());
        assertEquals("name", first.getResult().getColumns(1).getName());
        assertEquals(-9, first.getResult().getColumns(1).getTypeCode());
        assertEquals(64L, first.getResult().getColumns(1).getColumnSize());
        assertEquals(2, first.getPage().getRowsCount());
        assertTrue(first.getPage().getHasMore());
        assertEquals(1L, first.getPage().getRows(0).getCells(0).getValue().getInteger());
        assertEquals("Alice", first.getPage().getRows(0)
            .getCells(1).getValue().getText());

        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, first);
        assertEquals(6, rows.size());
        assertEquals("Frank", rows.get(5).getCells(1).getValue().getText());
    }

    @Test
    void nonQuerySucceedsWithoutAResultOrPage() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "set nocount on",
            0);

        assertTrue(response.getSuccess());
        assertFalse(response.hasResult());
        assertFalse(response.hasPage());

        // A DDL non-query's count does not apply, so it carries no
        // unavailable-count flag.
        OperationResponse ddl = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "create table #row_count_temp (id int not null, name varchar(20) null)",
            0);
        assertTrue(ddl.getSuccess());
        assertFalse(ddl.hasAffectedRows());
        assertFalse(ddl.hasAffectedRowsUnavailable());
    }

    @Test
    void searchedDmlReportsItsAffectedRowCount() {
        Connected fixture = connected();

        OperationResponse update = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "update customers set name = name where customer_id <= 2",
            0);
        assertTrue(update.getSuccess());
        assertTrue(update.hasAffectedRows());
        assertEquals(2L, update.getAffectedRows());
        assertFalse(update.hasResult());
        assertFalse(update.hasPage());

        OperationResponse insert = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "insert into #row_count_temp (id, name) values (1, 'a')",
            0);
        assertTrue(insert.getSuccess());
        assertEquals(1L, insert.getAffectedRows());

        OperationResponse delete = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "delete from #row_count_temp where id <= 2",
            0);
        assertTrue(delete.getSuccess());
        assertEquals(2L, delete.getAffectedRows());

        // SET NOCOUNT ON suppresses the count for this connection only.
        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(), 1, "set nocount on", 0).getSuccess());
        OperationResponse suppressed = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "update customers set name = name where customer_id <= 2",
            0);
        assertTrue(suppressed.getSuccess());
        assertFalse(suppressed.hasAffectedRows());
        assertTrue(suppressed.hasAffectedRowsUnavailable());
    }

    @Test
    void zeroRowSearchedDmlIsNoData() {
        Connected fixture = connected();

        OperationResponse update = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "update #row_count_temp set name = name where id = 99",
            0);
        assertFalse(update.getSuccess());
        assertEquals(OperationStatus.OPERATION_STATUS_NO_DATA, update.getStatus());
        assertFalse(update.hasResult());
        assertFalse(update.hasPage());

        OperationResponse delete = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "delete from #row_count_temp where id = 99",
            0);
        assertFalse(delete.getSuccess());
        assertEquals(OperationStatus.OPERATION_STATUS_NO_DATA, delete.getStatus());
    }

    @Test
    void preparedSearchedDmlReportsItsAffectedRowCount() {
        Connected fixture = connected();
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "update customers set name = name where customer_id <= 2").getSuccess());

        OperationResponse executed = fixture.backend().execute(fixture.connectionId(), 1, 0);

        assertTrue(executed.getSuccess());
        assertTrue(executed.hasAffectedRows());
        assertEquals(2L, executed.getAffectedRows());
        assertFalse(executed.hasResult());
        assertFalse(executed.hasPage());
    }

    @Test
    void preparedSearchedDmlUnderNocountReportsAnUnavailableCount() {
        Connected fixture = connected();
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "update customers set name = name where customer_id <= 2").getSuccess());
        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(), 2, "set nocount on", 0).getSuccess());

        OperationResponse executed = fixture.backend().execute(fixture.connectionId(), 1, 0);

        assertTrue(executed.getSuccess());
        assertFalse(executed.hasAffectedRows());
        assertTrue(executed.hasAffectedRowsUnavailable());
        assertFalse(executed.hasResult());
        assertFalse(executed.hasPage());

        // A prepared DDL non-query does not set the flag.
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "create table #row_count_temp (id int not null, name varchar(20) null)").getSuccess());
        OperationResponse ddl = fixture.backend().execute(fixture.connectionId(), 1, 0);
        assertTrue(ddl.getSuccess());
        assertFalse(ddl.hasAffectedRows());
        assertFalse(ddl.hasAffectedRowsUnavailable());
    }

    @Test
    void queryCasesReturnTheExpectedShapes() {
        Connected fixture = connected();

        OperationResponse customers = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select customer_id, name, country, created_at, credit_limit, active, rating from customers order by customer_id",
            0);
        assertEquals(7, customers.getResult().getColumnsCount());
        assertEquals("name", customers.getResult().getColumns(1).getName());
        assertEquals(2, customers.getPage().getRowsCount());
        assertEquals("Alice", customers.getPage().getRows(0)
            .getCells(1).getValue().getText());
        assertEquals(500_000L, customers.getPage().getRows(0)
            .getCells(4).getValue().getDecimalValue().getUnscaled());
        assertEquals(2, customers.getPage().getRows(0)
            .getCells(4).getValue().getDecimalValue().getScale());
        assertTrue(customers.getPage().getRows(0).getCells(5).getValue().getBit());

        // The connection allows one active statement at a time.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());
        OperationResponse revenue = fixture.backend().execDirect(
            fixture.connectionId(),
            2,
            "select c.country, sum(o.revenue) as revenue from customers c join orders o on c.customer_id = o.customer_id group by c.country order by c.country",
            0);
        assertEquals("CA", revenue.getPage().getRows(0).getCells(0).getValue().getText());
        assertEquals(5_025L, revenue.getPage().getRows(0)
            .getCells(1).getValue().getDecimalValue().getUnscaled());
    }

    @Test
    void prepareReturnsTheCatalogMetadataForAKnownSelect() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "select customer_id, name from customers order by customer_id");

        assertTrue(response.getSuccess());
        assertEquals(2, response.getResult().getColumnsCount());
        assertEquals("customer_id", response.getResult().getColumns(0).getName());
        assertEquals("name", response.getResult().getColumns(1).getName());
        assertFalse(response.hasPage());
    }

    @Test
    void prepareSucceedsWithoutMetadataForNonQueryOrUnknownSql() {
        Connected fixture = connected();

        OperationResponse nonQuery = fixture.backend().prepare(
            fixture.connectionId(), 1, "set nocount on");
        assertTrue(nonQuery.getSuccess());
        assertFalse(nonQuery.hasResult());
        assertFalse(nonQuery.hasPage());

        OperationResponse unknown = fixture.backend().prepare(
            fixture.connectionId(), 2, "select * from missing_table");
        assertTrue(unknown.getSuccess());
        assertFalse(unknown.hasResult());
    }

    @Test
    void prepareClearsTheCatalogCursor() {
        Connected fixture = connected();
        assertTrue(fixture.backend().getTables(
            fixture.connectionId(), 1, null, null, null, null, 1).getSuccess());
        assertFalse(fixture.backend().fetch(
            fixture.connectionId(), 1, 0).getPage().getRowsList().isEmpty());

        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "select customer_id from customers order by customer_id").getSuccess());

        assertTrue(fixture.backend().fetch(
            fixture.connectionId(), 1, 0).getPage().getRowsList().isEmpty());
    }

    @Test
    void prepareRequiresConnectedConnection() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();

        assertEquals("08003", backend.prepare(connectionId, 1, "select 1").getSqlState());
        assertEquals("08003", backend.prepare(99, 1, "select 1").getSqlState());
    }

    @Test
    void describeParamReportsEachMarker() {
        Connected fixture = connected();
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "select customer_id from customers where customer_id = ? and name = ?").getSuccess());

        DescribeParamResponse first =
            fixture.backend().describeParam(fixture.connectionId(), 1, 1);
        assertTrue(first.getSuccess());
        assertEquals(12, first.getParameter().getDataType());
        assertEquals(10L, first.getParameter().getColumnSize());
        assertEquals(0, first.getParameter().getDecimalDigits());
        assertEquals(1, first.getParameter().getNullable());

        DescribeParamResponse second =
            fixture.backend().describeParam(fixture.connectionId(), 1, 2);
        assertTrue(second.getSuccess());
        assertEquals(20L, second.getParameter().getColumnSize());
    }

    @Test
    void describeParamRejectsAMissingStatementOrParameter() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();
        assertEquals("08003", backend.describeParam(connectionId, 1, 1).getSqlState());
        assertEquals("08003", backend.describeParam(99, 1, 1).getSqlState());

        assertTrue(backend.connect(connectionId, "DSN=mock").getSuccess());
        assertEquals("HY010", backend.describeParam(connectionId, 1, 1).getSqlState());

        assertTrue(backend.prepare(
            connectionId,
            1,
            "select customer_id from customers where customer_id = ?").getSuccess());
        assertEquals("07009", backend.describeParam(connectionId, 1, 0).getSqlState());
        assertEquals("07009", backend.describeParam(connectionId, 1, 2).getSqlState());
    }

    @Test
    void describeParamIgnoresAMarkerInsideAStringLiteral() {
        Connected fixture = connected();
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "select '?' from customers where customer_id = ?").getSuccess());

        assertTrue(fixture.backend().describeParam(fixture.connectionId(), 1, 1).getSuccess());
        assertEquals(
            "07009", fixture.backend().describeParam(fixture.connectionId(), 1, 2).getSqlState());
    }

    @Test
    void describeParamAnswersAfterASuccessfulDirectExecute() {
        Connected fixture = connected();
        // A prior prepare on the same statement must not answer the describe:
        // its two markers would otherwise make parameter 2 valid.
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "select customer_id from customers where customer_id = ? and name = ?").getSuccess());
        OperationResponse executed = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select name from customers where customer_id = ?",
            List.of(integerParameter(2)),
            0);
        assertTrue(executed.getSuccess(), executed.getSqlState());

        DescribeParamResponse first =
            fixture.backend().describeParam(fixture.connectionId(), 1, 1);
        assertTrue(first.getSuccess());
        assertEquals(10L, first.getParameter().getColumnSize());
        // The retained text is the original query, so its single marker
        // answers parameter 1 and a number past it is 07009.
        assertEquals(
            "07009", fixture.backend().describeParam(fixture.connectionId(), 1, 2).getSqlState());

        // Freeing the statement drops the retained direct-execute text.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());
        assertEquals(
            "HY010", fixture.backend().describeParam(fixture.connectionId(), 1, 1).getSqlState());
    }

    @Test
    void executeRunsThePreparedQuery() {
        Connected fixture = connected();
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "select customer_id, name from customers order by customer_id").getSuccess());

        OperationResponse response = fixture.backend().execute(fixture.connectionId(), 1, 0);

        assertTrue(response.getSuccess());
        assertEquals(2, response.getResult().getColumnsCount());
        assertEquals("customer_id", response.getResult().getColumns(0).getName());
        assertEquals(2, response.getPage().getRowsCount());
        assertTrue(response.getPage().getHasMore());
        assertEquals(1L, response.getPage().getRows(0).getCells(0).getValue().getInteger());
    }

    @Test
    void executeCanRunThePreparedQueryAgain() {
        Connected fixture = connected();
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "select customer_id from customers order by customer_id").getSuccess());

        assertTrue(fixture.backend().execute(fixture.connectionId(), 1, 0).getSuccess());
        OperationResponse second = fixture.backend().execute(fixture.connectionId(), 1, 0);

        assertTrue(second.getSuccess());
        assertEquals(2, second.getPage().getRowsCount());
        assertEquals(1L, second.getPage().getRows(0).getCells(0).getValue().getInteger());
    }

    @Test
    void executeSucceedsWithoutAResultForNonQueryOrEmptyStatement() {
        Connected fixture = connected();

        assertTrue(fixture.backend().prepare(
            fixture.connectionId(), 1, "set nocount on").getSuccess());
        OperationResponse nonQuery = fixture.backend().execute(fixture.connectionId(), 1, 0);
        assertTrue(nonQuery.getSuccess());
        assertFalse(nonQuery.hasResult());
        assertFalse(nonQuery.hasPage());
        // A non-query has no cursor, so it executes again.
        assertTrue(fixture.backend().execute(fixture.connectionId(), 1, 0).getSuccess());

        assertTrue(fixture.backend().prepare(
            fixture.connectionId(), 2, "").getSuccess());
        OperationResponse empty = fixture.backend().execute(fixture.connectionId(), 2, 0);
        assertTrue(empty.getSuccess());
        assertFalse(empty.hasResult());
        assertFalse(empty.hasPage());
    }

    @Test
    void execDirectClearsTheCatalogCursorForANonQuery() {
        Connected fixture = connected();
        assertTrue(fixture.backend().getTables(
            fixture.connectionId(), 1, null, null, null, null, 1).getSuccess());

        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(), 1, "set nocount on", 0).getSuccess());

        assertTrue(fixture.backend().fetch(
            fixture.connectionId(), 1, 0).getPage().getRowsList().isEmpty());
    }

    @Test
    void execDirectClearsThePreparedStatement() {
        Connected fixture = connected();
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(), 1, "set nocount on").getSuccess());
        // A direct execution replaces the prepared state, so a later execute
        // is HY010 even though a direct cursor is open.
        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select customer_id from customers order by customer_id",
            1).getSuccess());
        assertFalse(fixture.backend().fetch(
            fixture.connectionId(), 1, 0).getPage().getRowsList().isEmpty());

        assertEquals(
            "HY010", fixture.backend().execute(fixture.connectionId(), 1, 0).getSqlState());
    }

    @Test
    void executeRequiresAPreparedStatement() {
        Connected fixture = connected();

        assertEquals("HY010", fixture.backend()
            .execute(fixture.connectionId(), 1, 0).getSqlState());

        // Unknown SQL prepares and surfaces its deferred error at execute,
        // where the text reaches H2 and H2 reports its SQLSTATE.
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(), 1, "select * from missing_table").getSuccess());
        OperationResponse response = fixture.backend().execute(fixture.connectionId(), 1, 0);
        assertReachesH2Failure(response);
    }

    @Test
    void executeRequiresConnectedConnection() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();

        assertEquals("08003", backend.execute(connectionId, 1, 0).getSqlState());
        assertEquals("08003", backend.execute(99, 1, 0).getSqlState());
    }

    @Test
    void preparedStateIsDroppedByFreeStmtAndDisconnect() {
        Connected fixture = connected();

        assertTrue(fixture.backend().prepare(
            fixture.connectionId(), 1,
            "select customer_id from customers order by customer_id").getSuccess());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());
        assertEquals("HY010", fixture.backend()
            .execute(fixture.connectionId(), 1, 0).getSqlState());

        assertTrue(fixture.backend().prepare(
            fixture.connectionId(), 2, "set nocount on").getSuccess());
        assertTrue(fixture.backend().disconnect(fixture.connectionId()).getSuccess());
        assertTrue(fixture.backend().connect(fixture.connectionId(), "DSN=mock").getSuccess());
        assertEquals("HY010", fixture.backend()
            .execute(fixture.connectionId(), 2, 0).getSqlState());
    }

    @Test
    void freesAStatementAndItsCursor() {
        Connected fixture = connected();
        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(),
            7,
            "select customer_id from customers order by customer_id",
            0).getSuccess());

        OperationResponse response = fixture.backend().freeStmt(fixture.connectionId(), 7);

        assertTrue(response.getSuccess());
        assertEquals(fixture.connectionId(), response.getConnectionId());
        assertTrue(fixture.backend().fetch(fixture.connectionId(), 7, 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void oneStatementPerConnectionHasResultsPending() {
        Connected fixture = connected();
        String select = "select customer_id from customers order by customer_id";

        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(), 1, select, 0).getSuccess());
        // Re-executing the same statement replaces its own cursor.
        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(), 1, select, 0).getSuccess());

        // A second statement cannot open a cursor while the first holds the
        // connection, and the failed call leaves the second statement idle.
        OperationResponse busy = fixture.backend().execDirect(
            fixture.connectionId(), 2, select, 0);
        assertFalse(busy.getSuccess());
        assertEquals("HY000", busy.getSqlState());
        assertEquals(
            "Connection is busy with results for another hstmt",
            busy.getErrorMessage());
        assertTrue(fixture.backend().fetch(fixture.connectionId(), 2, 0)
            .getPage().getRowsList().isEmpty());

        // Freeing the first statement releases the connection.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());
        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(), 2, select, 0).getSuccess());
    }

    @Test
    void freeCursorReleasesTheSlotAndKeepsThePreparedState() {
        Connected fixture = connected();
        String select = "select customer_id from customers order by customer_id";

        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(), 1, select, 0).getSuccess());
        assertFalse(fixture.backend().execDirect(
            fixture.connectionId(), 2, select, 0).getSuccess());

        // A cursor close releases the connection so a second statement can
        // execute, without freeing the first statement.
        assertTrue(fixture.backend().freeCursor(fixture.connectionId(), 1).getSuccess());
        assertTrue(fixture.backend().execDirect(
            fixture.connectionId(), 2, select, 0).getSuccess());
        assertTrue(fixture.backend().freeCursor(fixture.connectionId(), 2).getSuccess());

        // Close is not free: a prepared statement survives a cursor close and
        // is executable again. The release is idempotent.
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(), 3, select).getSuccess());
        assertTrue(fixture.backend().execute(
            fixture.connectionId(), 3, 0).getSuccess());
        assertTrue(fixture.backend().freeCursor(fixture.connectionId(), 3).getSuccess());
        assertTrue(fixture.backend().execute(
            fixture.connectionId(), 3, 0).getSuccess());
        assertTrue(fixture.backend().freeCursor(fixture.connectionId(), 3).getSuccess());
    }

    @Test
    void getTablesReturnsTheSampleCatalog() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().getTables(
            fixture.connectionId(), 1, null, null, null, null, 0);

        assertTrue(response.getSuccess());
        assertEquals(5, response.getResult().getColumnsCount());
        assertEquals("TABLE_CAT", response.getResult().getColumns(0).getName());
        assertEquals("TABLE_SCHEM", response.getResult().getColumns(1).getName());
        assertEquals("TABLE_NAME", response.getResult().getColumns(2).getName());
        assertEquals("TABLE_TYPE", response.getResult().getColumns(3).getName());
        assertEquals("REMARKS", response.getResult().getColumns(4).getName());
        assertEquals(2, response.getPage().getRowsCount());
        assertFalse(response.getPage().getHasMore());
        assertEquals(CATALOG,
            response.getPage().getRows(0).getCells(0).getValue().getText());
        assertEquals(SCHEMA,
            response.getPage().getRows(0).getCells(1).getValue().getText());
        assertEquals("customers",
            response.getPage().getRows(0).getCells(2).getValue().getText());
        assertEquals("TABLE",
            response.getPage().getRows(0).getCells(3).getValue().getText());
        assertTrue(response.getPage().getRows(0).getCells(4).getNull());
        assertEquals("orders",
            response.getPage().getRows(1).getCells(2).getValue().getText());
    }

    @Test
    void getTablesAppliesThePatternAndValueListFilters() {
        Connected fixture = connected();

        OperationResponse exact = fixture.backend().getTables(
            fixture.connectionId(), 1, null, null, "customers", null, 0);
        assertEquals(1, exact.getPage().getRowsCount());
        assertEquals("customers",
            exact.getPage().getRows(0).getCells(2).getValue().getText());
        // The connection allows one active statement at a time.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());

        OperationResponse wildcard = fixture.backend().getTables(
            fixture.connectionId(), 2, null, null, "c%", null, 0);
        assertEquals(1, wildcard.getPage().getRowsCount());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 2).getSuccess());

        OperationResponse noMatch = fixture.backend().getTables(
            fixture.connectionId(), 3, null, null, "no_such_table_xyz", null, 0);
        assertTrue(noMatch.getSuccess());
        assertTrue(noMatch.getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 3).getSuccess());

        // An empty TableType applies no restriction in the sample backend.
        OperationResponse emptyType = fixture.backend().getTables(
            fixture.connectionId(), 4, null, null, null, "", 0);
        assertEquals(2, emptyType.getPage().getRowsCount());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 4).getSuccess());

        OperationResponse view = fixture.backend().getTables(
            fixture.connectionId(), 5, null, null, null, "'VIEW'", 0);
        assertTrue(view.getPage().getRowsList().isEmpty());
    }

    @Test
    void getTablesCatalogAndSchemaAreSearchPatterns() {
        Connected fixture = connected();

        OperationResponse exact = fixture.backend().getTables(
            fixture.connectionId(), 1, CATALOG, SCHEMA, null, null, 0);
        assertEquals(2, exact.getPage().getRowsCount());
        assertEquals(CATALOG,
            exact.getPage().getRows(0).getCells(0).getValue().getText());
        assertEquals(SCHEMA,
            exact.getPage().getRows(0).getCells(1).getValue().getText());
        // The connection allows one active statement at a time.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());

        OperationResponse patterns = fixture.backend().getTables(
            fixture.connectionId(), 2, "flex%", "d%", null, null, 0);
        assertEquals(2, patterns.getPage().getRowsCount());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 2).getSuccess());

        assertTrue(fixture.backend().getTables(
            fixture.connectionId(), 3, "other_catalog", null, null, null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 3).getSuccess());
        assertTrue(fixture.backend().getTables(
            fixture.connectionId(), 4, null, "other_schema", null, null, 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void getTablesTreatsAnEmptyFilterAsTheEmptyString() {
        Connected fixture = connected();

        OperationResponse emptyTable = fixture.backend().getTables(
            fixture.connectionId(), 1, null, null, "", null, 0);
        assertTrue(emptyTable.getPage().getRowsList().isEmpty());
        // The connection allows one active statement at a time.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());

        // A zero-length filter matches only an empty catalog or schema name;
        // the wildcard filter matches the sample's identity.
        assertTrue(fixture.backend().getTables(
            fixture.connectionId(), 2, "", null, null, null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 2).getSuccess());
        assertEquals(2, fixture.backend().getTables(
            fixture.connectionId(), 3, null, "%", null, null, 0)
            .getPage().getRowsCount());
    }

    @Test
    void getTablesPagesWithFetch() {
        Connected fixture = connected();

        OperationResponse first = fixture.backend().getTables(
            fixture.connectionId(), 1, null, null, null, null, 1);
        assertEquals(1, first.getPage().getRowsCount());
        assertTrue(first.getPage().getHasMore());

        OperationResponse second = fixture.backend().fetch(fixture.connectionId(), 1, 1);
        assertEquals(1, second.getPage().getRowsCount());
        assertFalse(second.getPage().getHasMore());
        assertTrue(fixture.backend().fetch(fixture.connectionId(), 1, 1)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void getTablesRequiresConnectedConnection() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();

        assertEquals("08003", backend.getTables(
            connectionId, 1, null, null, null, null, 0).getSqlState());
        assertEquals("08003", backend.getTables(
            99, 1, null, null, null, null, 0).getSqlState());
    }

    @Test
    void getTablesClearsThePreparedStatement() {
        Connected fixture = connected();
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "select customer_id from customers order by customer_id").getSuccess());

        assertTrue(fixture.backend().getTables(
            fixture.connectionId(), 1, null, null, null, null, 0).getSuccess());

        assertEquals("HY010",
            fixture.backend().execute(fixture.connectionId(), 1, 0).getSqlState());
    }

    @Test
    void getColumnsReturnsTheSampleCatalog() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().getColumns(
            fixture.connectionId(), 1, null, null, null, null, 0);

        assertTrue(response.getSuccess());
        assertEquals(18, response.getResult().getColumnsCount());
        assertEquals("TABLE_CAT", response.getResult().getColumns(0).getName());
        assertEquals("COLUMN_NAME", response.getResult().getColumns(3).getName());
        assertEquals("IS_NULLABLE", response.getResult().getColumns(17).getName());
        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, response);
        assertEquals(14, rows.size());
        assertEquals(CATALOG, rows.get(0).getCells(0).getValue().getText());
        assertEquals(SCHEMA, rows.get(0).getCells(1).getValue().getText());
        assertEquals("customers", rows.get(0).getCells(2).getValue().getText());
        assertEquals("customer_id", rows.get(0).getCells(3).getValue().getText());
        assertEquals(4, rows.get(0).getCells(4).getValue().getInteger());
        assertEquals("integer", rows.get(0).getCells(5).getValue().getText());
        assertEquals("NO", rows.get(0).getCells(17).getValue().getText());
    }

    @Test
    void getPrimaryKeysReturnsTheSampleKeys() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().getPrimaryKeys(
            fixture.connectionId(), 1, null, null, "customers", 0);

        assertTrue(response.getSuccess());
        assertEquals(6, response.getResult().getColumnsCount());
        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, response);
        assertEquals(1, rows.size());
        assertEquals(CATALOG, rows.get(0).getCells(0).getValue().getText());
        assertEquals(SCHEMA, rows.get(0).getCells(1).getValue().getText());
        assertEquals("customers", rows.get(0).getCells(2).getValue().getText());
        assertEquals("customer_id", rows.get(0).getCells(3).getValue().getText());
        assertEquals(1, rows.get(0).getCells(4).getValue().getInteger());
        assertEquals("PK_customers", rows.get(0).getCells(5).getValue().getText());
    }

    @Test
    void getPrimaryKeyTableIsLiteral() {
        Connected fixture = connected();

        assertTrue(fixture.backend().getPrimaryKeys(
            fixture.connectionId(), 1, null, null, "c%", 0).getPage().getRowsList().isEmpty());
        // The connection allows one active statement at a time.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());
        assertTrue(fixture.backend().getPrimaryKeys(
            fixture.connectionId(), 2, null, null, "", 0).getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 2).getSuccess());
        assertEquals(1, fixture.backend().getPrimaryKeys(
            fixture.connectionId(), 3, CATALOG, SCHEMA, "customers", 0)
            .getPage().getRowsCount());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 3).getSuccess());
        assertTrue(fixture.backend().getPrimaryKeys(
            fixture.connectionId(), 4, "flex%", null, "customers", 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 4).getSuccess());
        assertTrue(fixture.backend().getPrimaryKeys(
            fixture.connectionId(), 5, null, "d%", "customers", 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 5).getSuccess());
        assertTrue(fixture.backend().getPrimaryKeys(
            fixture.connectionId(), 6, "other_catalog", SCHEMA, "customers", 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 6).getSuccess());
        assertTrue(fixture.backend().getPrimaryKeys(
            fixture.connectionId(), 7, CATALOG, "other_schema", "customers", 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 7).getSuccess());
        assertTrue(fixture.backend().getPrimaryKeys(
            fixture.connectionId(), 8, "", null, "customers", 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void getStatisticsReturnsTheTableStatisticAndIndex() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().getStatistics(
            fixture.connectionId(), 1, null, null, "customers", 1, 0, 0);

        assertTrue(response.getSuccess());
        assertEquals(13, response.getResult().getColumnsCount());
        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, response);
        assertEquals(2, rows.size());
        assertEquals(0, rows.get(0).getCells(6).getValue().getInteger());
        assertEquals(6, rows.get(0).getCells(10).getValue().getInteger());
        assertEquals("PK_customers", rows.get(1).getCells(5).getValue().getText());
        assertEquals("customer_id", rows.get(1).getCells(8).getValue().getText());
    }

    @Test
    void getStatisticsTableIsLiteral() {
        Connected fixture = connected();

        assertTrue(fixture.backend().getStatistics(
            fixture.connectionId(), 1, null, null, "c%", 1, 0, 0).getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getStatistics(
            fixture.connectionId(), 2, null, null, "order_", 1, 0, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getStatistics(
            fixture.connectionId(), 3, null, null, "", 1, 0, 0).getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getStatistics(
            fixture.connectionId(), 4, "flex_odbc_test", null, "customers", 1, 0, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getStatistics(
            fixture.connectionId(), 5, null, "dbo", "customers", 1, 0, 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void getSpecialColumnsReturnsThePrimaryKeyColumn() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().getSpecialColumns(
            fixture.connectionId(), 1, null, null, "customers", 1, 0, 0, 0);

        assertTrue(response.getSuccess());
        assertEquals(8, response.getResult().getColumnsCount());
        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, response);
        assertEquals(1, rows.size());
        assertEquals(0, rows.get(0).getCells(0).getValue().getInteger());
        assertEquals("customer_id", rows.get(0).getCells(1).getValue().getText());
        assertEquals(4, rows.get(0).getCells(2).getValue().getInteger());
        assertEquals("INTEGER", rows.get(0).getCells(3).getValue().getText());
        assertEquals(10, rows.get(0).getCells(4).getValue().getInteger());
        assertEquals(4, rows.get(0).getCells(5).getValue().getInteger());
        assertEquals(0, rows.get(0).getCells(6).getValue().getInteger());
        assertEquals(1, rows.get(0).getCells(7).getValue().getInteger());
    }

    @Test
    void getSpecialColumnsRowverAndOtherScopesAreEmpty() {
        Connected fixture = connected();

        assertTrue(fixture.backend().getSpecialColumns(
            fixture.connectionId(), 1, null, null, "customers", 2, 0, 0, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getSpecialColumns(
            fixture.connectionId(), 2, null, null, "customers", 1, 1, 0, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getSpecialColumns(
            fixture.connectionId(), 3, null, null, "c%", 1, 0, 0, 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void getProceduresReturnsTheSampleCatalog() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().getProcedures(
            fixture.connectionId(), 1, null, "d%", "usp_%", 0);

        assertTrue(response.getSuccess());
        assertEquals(8, response.getResult().getColumnsCount());
        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, response);
        assertEquals(2, rows.size());
        assertEquals("dbo", rows.get(0).getCells(1).getValue().getText());
        assertEquals("usp_customers", rows.get(0).getCells(2).getValue().getText());
        assertEquals(2, rows.get(0).getCells(7).getValue().getInteger());
    }

    @Test
    void getProceduresCatalogIsLiteral() {
        Connected fixture = connected();

        assertTrue(fixture.backend().getProcedures(
            fixture.connectionId(), 1, "flex_odbc_test", null, null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getProcedures(
            fixture.connectionId(), 2, "fl%", null, null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getProcedures(
            fixture.connectionId(), 3, "", null, null, 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void getProceduresSchemaAndProcArePatterns() {
        Connected fixture = connected();

        assertEquals(1, fixture.backend().getProcedures(
            fixture.connectionId(), 1, null, null, "usp_customer_", 0)
            .getPage().getRowsList().size());
        assertTrue(fixture.backend().getProcedures(
            fixture.connectionId(), 2, null, null, "no_such_proc_xyz", 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getProcedures(
            fixture.connectionId(), 3, null, null, "", 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void getTablePrivilegesReturnsTheSampleCatalog() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().getTablePrivileges(
            fixture.connectionId(), 1, null, "d%", "customer_", 0);

        assertTrue(response.getSuccess());
        assertEquals(7, response.getResult().getColumnsCount());
        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, response);
        assertEquals(5, rows.size());
        assertTrue(rows.get(0).getCells(0).getNull());
        assertEquals("dbo", rows.get(0).getCells(1).getValue().getText());
        assertEquals("customers", rows.get(0).getCells(2).getValue().getText());
        assertEquals("dbo", rows.get(0).getCells(3).getValue().getText());
        assertEquals("dbo", rows.get(0).getCells(4).getValue().getText());
        assertEquals("DELETE", rows.get(0).getCells(5).getValue().getText());
        assertEquals("YES", rows.get(0).getCells(6).getValue().getText());
    }

    @Test
    void getTablePrivilegesCatalogIsLiteral() {
        Connected fixture = connected();

        assertTrue(fixture.backend().getTablePrivileges(
            fixture.connectionId(), 1, "flex_odbc_test", null, null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getTablePrivileges(
            fixture.connectionId(), 2, "fl%", null, null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getTablePrivileges(
            fixture.connectionId(), 3, "", null, null, 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void getTablePrivilegesSchemaAndTableArePatterns() {
        Connected fixture = connected();

        assertEquals(5, collectColumns(
            fixture.backend(), fixture.connectionId(), 1,
            fixture.backend().getTablePrivileges(
                fixture.connectionId(), 1, null, null, "custom%", 0)).size());
        assertTrue(fixture.backend().getTablePrivileges(
            fixture.connectionId(), 2, null, null, "no_such_table_xyz", 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getTablePrivileges(
            fixture.connectionId(), 3, null, null, "", 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void getColumnPrivilegesReturnsTheSampleCatalog() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().getColumnPrivileges(
            fixture.connectionId(), 1, null, "dbo", "customers", "name", 0);

        assertTrue(response.getSuccess());
        assertEquals(8, response.getResult().getColumnsCount());
        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, response);
        assertEquals(4, rows.size());
        assertTrue(rows.get(0).getCells(0).getNull());
        assertEquals("dbo", rows.get(0).getCells(1).getValue().getText());
        assertEquals("customers", rows.get(0).getCells(2).getValue().getText());
        assertEquals("name", rows.get(0).getCells(3).getValue().getText());
        assertEquals("dbo", rows.get(0).getCells(4).getValue().getText());
        assertEquals("dbo", rows.get(0).getCells(5).getValue().getText());
        assertEquals("INSERT", rows.get(0).getCells(6).getValue().getText());
        assertEquals("YES", rows.get(0).getCells(7).getValue().getText());

        // The connection allows one active statement at a time.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());
        // Rows are ordered by TABLE_CAT, TABLE_SCHEM, TABLE_NAME, COLUMN_NAME,
        // PRIVILEGE: active/INSERT first, rating/UPDATE last.
        List<Row> all = collectColumns(
            fixture.backend(), fixture.connectionId(), 2,
            fixture.backend().getColumnPrivileges(
                fixture.connectionId(), 2, null, null, "customers", null, 0));
        assertEquals(28, all.size());
        assertEquals("active", all.get(0).getCells(3).getValue().getText());
        assertEquals("INSERT", all.get(0).getCells(6).getValue().getText());
        assertEquals("rating", all.get(27).getCells(3).getValue().getText());
        assertEquals("UPDATE", all.get(27).getCells(6).getValue().getText());
    }

    @Test
    void getColumnPrivilegesNamesAreLiteralAndColumnIsAPattern() {
        Connected fixture = connected();

        assertTrue(fixture.backend().getColumnPrivileges(
            fixture.connectionId(), 1, "fl%", null, "customers", null, 0)
            .getPage().getRowsList().isEmpty());
        // The connection allows one active statement at a time.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());
        assertTrue(fixture.backend().getColumnPrivileges(
            fixture.connectionId(), 2, null, "d%", "customers", null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 2).getSuccess());
        assertTrue(fixture.backend().getColumnPrivileges(
            fixture.connectionId(), 3, null, null, "custom%", null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 3).getSuccess());
        assertEquals(4, collectColumns(
            fixture.backend(), fixture.connectionId(), 4,
            fixture.backend().getColumnPrivileges(
                fixture.connectionId(), 4, null, null, "customers", "cust%", 0)).size());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 4).getSuccess());
        assertTrue(fixture.backend().getColumnPrivileges(
            fixture.connectionId(), 5, null, null, "customers", "", 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void getProcedureColumnsReturnsTheSampleCatalog() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().getProcedureColumns(
            fixture.connectionId(), 1, null, "d%", "usp_%", "@RETURN%", 0);

        assertTrue(response.getSuccess());
        assertEquals(19, response.getResult().getColumnsCount());
        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, response);
        assertEquals(2, rows.size());
        assertEquals("dbo", rows.get(0).getCells(1).getValue().getText());
        assertEquals("usp_customers", rows.get(0).getCells(2).getValue().getText());
        assertEquals("@RETURN_VALUE", rows.get(0).getCells(3).getValue().getText());
        assertEquals(5, rows.get(0).getCells(4).getValue().getInteger());
    }

    @Test
    void getProcedureColumnsCatalogIsLiteral() {
        Connected fixture = connected();

        assertTrue(fixture.backend().getProcedureColumns(
            fixture.connectionId(), 1, "flex_odbc_test", null, null, null, 0)
            .getPage().getRowsList().isEmpty());
        // The connection allows one active statement at a time.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());
        assertTrue(fixture.backend().getProcedureColumns(
            fixture.connectionId(), 2, "fl%", null, null, null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 2).getSuccess());
        // The empty literal denotes procedures without a catalog, which is
        // every sample procedure.
        OperationResponse response = fixture.backend().getProcedureColumns(
            fixture.connectionId(), 3, "", null, null, null, 0);
        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 3, response);
        assertEquals(2, rows.size());
        assertEquals("usp_customers", rows.get(0).getCells(2).getValue().getText());
        assertEquals("usp_orders", rows.get(1).getCells(2).getValue().getText());
    }

    @Test
    void getProcedureColumnsSchemaProcAndColumnArePatterns() {
        Connected fixture = connected();

        assertEquals(1, fixture.backend().getProcedureColumns(
            fixture.connectionId(), 1, null, null, "usp_customer_", null, 0)
            .getPage().getRowsList().size());
        assertTrue(fixture.backend().getProcedureColumns(
            fixture.connectionId(), 2, null, null, "no_such_proc_xyz", null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getProcedureColumns(
            fixture.connectionId(), 3, null, null, null, "no_such_column_xyz", 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().getProcedureColumns(
            fixture.connectionId(), 4, null, null, "", null, 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void getForeignKeysReturnsTheSamplePair() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().getForeignKeys(
            fixture.connectionId(), 1, null, null, "customers", null, null, null, 0);

        assertTrue(response.getSuccess());
        assertEquals(14, response.getResult().getColumnsCount());
        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, response);
        assertEquals(1, rows.size());
        assertEquals(CATALOG, rows.get(0).getCells(0).getValue().getText());
        assertEquals(SCHEMA, rows.get(0).getCells(1).getValue().getText());
        assertEquals("customers", rows.get(0).getCells(2).getValue().getText());
        assertEquals("customer_id", rows.get(0).getCells(3).getValue().getText());
        assertEquals(CATALOG, rows.get(0).getCells(4).getValue().getText());
        assertEquals(SCHEMA, rows.get(0).getCells(5).getValue().getText());
        assertEquals("orders", rows.get(0).getCells(6).getValue().getText());
        assertEquals("customer_id", rows.get(0).getCells(7).getValue().getText());
        assertEquals(1, rows.get(0).getCells(8).getValue().getInteger());
        assertEquals(1, rows.get(0).getCells(9).getValue().getInteger());
        assertEquals(1, rows.get(0).getCells(10).getValue().getInteger());
        assertEquals("FK_orders_customers", rows.get(0).getCells(11).getValue().getText());
        assertEquals("PK_customers", rows.get(0).getCells(12).getValue().getText());
        assertEquals(7, rows.get(0).getCells(13).getValue().getInteger());
    }

    @Test
    void getForeignKeyTableIsLiteralAndModeSelecting() {
        Connected fixture = connected();

        assertEquals(1, fixture.backend().getForeignKeys(
            fixture.connectionId(), 1, null, null, null, null, null, "orders", 0)
            .getPage().getRowsCount());
        // The connection allows one active statement at a time.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());
        assertEquals(1, fixture.backend().getForeignKeys(
            fixture.connectionId(), 2, null, null, "customers", null, null, null, 0)
            .getPage().getRowsCount());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 2).getSuccess());
        assertTrue(fixture.backend().getForeignKeys(
            fixture.connectionId(), 3, null, null, "c%", null, null, null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 3).getSuccess());
        assertEquals(1, fixture.backend().getForeignKeys(
            fixture.connectionId(), 4, null, null, null, null, SCHEMA, "orders", 0)
            .getPage().getRowsCount());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 4).getSuccess());
        assertEquals(1, fixture.backend().getForeignKeys(
            fixture.connectionId(), 5, CATALOG, SCHEMA, "customers", null, null, null, 0)
            .getPage().getRowsCount());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 5).getSuccess());
        assertEquals(1, fixture.backend().getForeignKeys(
            fixture.connectionId(), 6, null, null, null, CATALOG, SCHEMA, "orders", 0)
            .getPage().getRowsCount());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 6).getSuccess());
        assertTrue(fixture.backend().getForeignKeys(
            fixture.connectionId(), 7, "flex%", null, "customers", null, null, null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 7).getSuccess());
        assertTrue(fixture.backend().getForeignKeys(
            fixture.connectionId(), 8, null, "d%", "customers", null, null, null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 8).getSuccess());
        assertTrue(fixture.backend().getForeignKeys(
            fixture.connectionId(), 9, "other_catalog", SCHEMA, "customers",
            null, null, null, 0).getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 9).getSuccess());
        assertTrue(fixture.backend().getForeignKeys(
            fixture.connectionId(), 10, null, null, "orders", null, null, "customers", 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void threePartCatalogQualifiedSqlExecutes() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select customer_id from \"flex_odbc_test\".\"dbo\".\"customers\""
                + " order by customer_id",
            0);

        assertTrue(response.getSuccess(), response.getErrorMessage());
        assertEquals("customer_id", response.getResult().getColumns(0).getName());
        assertEquals(2, response.getPage().getRowsCount());
        assertEquals(1L,
            response.getPage().getRows(0).getCells(0).getValue().getInteger());
    }

    /**
     * Every decimal cell on the wire carries its column descriptor's
     * decimal_digits. The host normalizer turns the captured
     * {@code sum({ fn convert("quantity", SQL_FLOAT) })} into
     * {@code sum(cast("quantity" as double precision))}, which H2 reports as a
     * DECIMAL aggregate whose value has a negative scale (10 as {@code 1E+1})
     * while the descriptor's decimal_digits is 0. The sample must rescale the
     * value exactly, without rounding.
     */
    @Test
    void decimalCellsCarryTheColumnDecimalDigits() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select \"ITBL\".\"country\","
                + " sum(\"revenue\") as \"C1\","
                + " sum(cast(\"quantity\" as double precision)) as \"C2\""
                + " from \"flex_odbc_test\".\"dbo\".\"orders\" as \"OTBL\""
                + " left outer join \"flex_odbc_test\".\"dbo\".\"customers\" as \"ITBL\""
                + " on (\"OTBL\".\"customer_id\" = \"ITBL\".\"customer_id\")"
                + " group by \"ITBL\".\"country\" order by \"ITBL\".\"country\"",
            0);

        assertTrue(response.getSuccess(),
            response.getSqlState() + " " + response.getErrorMessage());
        var columns = response.getResult().getColumnsList();
        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, response);
        for (int index = 0; index < columns.size(); index++) {
            var column = columns.get(index);
            if (column.getTypeCode() != 3) {
                continue;
            }
            assertTrue(column.getDecimalDigits() >= 0,
                column.getName() + " decimal_digits " + column.getDecimalDigits());
            for (var row : rows) {
                var cell = row.getCells(index);
                assertFalse(cell.getNull(), column.getName() + " is NULL");
                assertEquals(column.getDecimalDigits(),
                    cell.getValue().getDecimalValue().getScale(),
                    column.getName() + " wire decimal scale");
            }
        }

        // The normalization is exact: CA 5, DE 10, FR 2, US 6.
        assertEquals(4, rows.size());
        assertEquals(List.of("CA", "DE", "FR", "US"),
            rows.stream().map(row -> row.getCells(0).getValue().getText()).toList());
        assertEquals(0, columns.get(2).getDecimalDigits());
        assertEquals(List.of(5L, 10L, 2L, 6L),
            rows.stream()
                .map(row -> row.getCells(2).getValue().getDecimalValue().getUnscaled())
                .toList());
        assertEquals(2, columns.get(1).getDecimalDigits());
    }

    @Test
    void fractionalDecimalAggregateWidensTheColumnScale() {
        Connected fixture = connected();

        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select sum(cast(\"revenue\" as double precision)) as \"C1\""
                + " from \"flex_odbc_test\".\"dbo\".\"orders\"",
            0);

        assertTrue(response.getSuccess(),
            response.getSqlState() + " " + response.getErrorMessage());
        var columns = response.getResult().getColumnsList();
        List<Row> rows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, response);
        for (int index = 0; index < columns.size(); index++) {
            var column = columns.get(index);
            if (column.getTypeCode() != 3) {
                continue;
            }
            assertTrue(column.getDecimalDigits() >= 0
                    && column.getDecimalDigits() <= 38,
                column.getName() + " decimal_digits " + column.getDecimalDigits());
            for (var row : rows) {
                var cell = row.getCells(index);
                assertFalse(cell.getNull(), column.getName() + " is NULL");
                assertEquals(column.getDecimalDigits(),
                    cell.getValue().getDecimalValue().getScale(),
                    column.getName() + " wire decimal scale");
            }
        }

        // The DECIMAL(10,2) revenue aggregate scaled by 2 is exactly 850.25,
        // wider than H2's reported metadata scale of 0.
        assertEquals(1, rows.size());
        assertEquals(3, columns.get(0).getTypeCode());
        assertEquals(2, columns.get(0).getDecimalDigits());
        var total = rows.get(0).getCells(0).getValue().getDecimalValue();
        assertEquals(85025L, total.getUnscaled());
        assertEquals(2, total.getScale());
    }

    @Test
    void getColumnsAppliesTheTableAndColumnFilters() {
        Connected fixture = connected();

        OperationResponse table = fixture.backend().getColumns(
            fixture.connectionId(), 1, null, null, "customers", null, 0);
        assertEquals(7, collectColumns(
            fixture.backend(), fixture.connectionId(), 1, table).size());
        // The connection allows one active statement at a time.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());

        OperationResponse wildcard = fixture.backend().getColumns(
            fixture.connectionId(), 2, null, null, "c%", null, 0);
        assertEquals(7, collectColumns(
            fixture.backend(), fixture.connectionId(), 2, wildcard).size());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 2).getSuccess());

        OperationResponse column = fixture.backend().getColumns(
            fixture.connectionId(), 3, null, null, "customers", "name", 0);
        List<Row> columnRows = collectColumns(
            fixture.backend(), fixture.connectionId(), 3, column);
        assertEquals(1, columnRows.size());
        assertEquals("name", columnRows.get(0).getCells(3).getValue().getText());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 3).getSuccess());

        OperationResponse infix = fixture.backend().getColumns(
            fixture.connectionId(), 4, null, null, "customers", "%e%", 0);
        assertEquals(5, collectColumns(
            fixture.backend(), fixture.connectionId(), 4, infix).size());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 4).getSuccess());

        OperationResponse noMatch = fixture.backend().getColumns(
            fixture.connectionId(), 5, null, null, "no_such_table_xyz", null, 0);
        assertTrue(noMatch.getSuccess());
        assertTrue(noMatch.getPage().getRowsList().isEmpty());
    }

    @Test
    void getColumnsCatalogIsLiteralAndSchemaIsAPattern() {
        Connected fixture = connected();

        OperationResponse exact = fixture.backend().getColumns(
            fixture.connectionId(), 1, CATALOG, SCHEMA, null, null, 0);
        List<Row> exactRows = collectColumns(
            fixture.backend(), fixture.connectionId(), 1, exact);
        assertEquals(14, exactRows.size());
        assertEquals(CATALOG, exactRows.get(0).getCells(0).getValue().getText());
        assertEquals(SCHEMA, exactRows.get(0).getCells(1).getValue().getText());
        // The connection allows one active statement at a time.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());

        OperationResponse schemaPattern = fixture.backend().getColumns(
            fixture.connectionId(), 2, null, "d%", null, null, 0);
        assertEquals(14, collectColumns(
            fixture.backend(), fixture.connectionId(), 2, schemaPattern).size());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 2).getSuccess());

        assertTrue(fixture.backend().getColumns(
            fixture.connectionId(), 3, "flex%", null, null, null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 3).getSuccess());
        assertTrue(fixture.backend().getColumns(
            fixture.connectionId(), 4, null, "other_schema", null, null, 0)
            .getPage().getRowsList().isEmpty());
    }

    @Test
    void getColumnsTreatsAnEmptyFilterAsTheEmptyString() {
        Connected fixture = connected();

        assertTrue(fixture.backend().getColumns(
            fixture.connectionId(), 1, null, null, "", null, 0)
            .getPage().getRowsList().isEmpty());
        // The connection allows one active statement at a time.
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 1).getSuccess());
        assertTrue(fixture.backend().getColumns(
            fixture.connectionId(), 2, null, null, "customers", "", 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 2).getSuccess());

        // A zero-length catalog matches only an empty catalog name; the
        // schema filter is a search pattern, so "%" matches the identity.
        assertTrue(fixture.backend().getColumns(
            fixture.connectionId(), 3, "", null, null, null, 0)
            .getPage().getRowsList().isEmpty());
        assertTrue(fixture.backend().freeStmt(fixture.connectionId(), 3).getSuccess());
        OperationResponse wildcardSchema = fixture.backend().getColumns(
            fixture.connectionId(), 4, null, "%", null, null, 0);
        assertEquals(14, collectColumns(
            fixture.backend(), fixture.connectionId(), 4, wildcardSchema).size());
    }

    @Test
    void getColumnsPagesWithFetch() {
        Connected fixture = connected();

        OperationResponse first = fixture.backend().getColumns(
            fixture.connectionId(), 1, null, null, null, null, 1);
        assertEquals(1, first.getPage().getRowsCount());
        assertTrue(first.getPage().getHasMore());

        OperationResponse second = fixture.backend().fetch(fixture.connectionId(), 1, 1);
        assertEquals(1, second.getPage().getRowsCount());
        assertTrue(second.getPage().getHasMore());
        assertTrue(fixture.backend().fetch(fixture.connectionId(), 1, 0)
            .getPage().getHasMore());
    }

    @Test
    void getColumnsRequiresConnectedConnection() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();

        assertEquals("08003", backend.getColumns(
            connectionId, 1, null, null, null, null, 0).getSqlState());
        assertEquals("08003", backend.getColumns(
            99, 1, null, null, null, null, 0).getSqlState());
    }

    @Test
    void getColumnsClearsThePreparedAndTableState() {
        Connected fixture = connected();
        assertTrue(fixture.backend().prepare(
            fixture.connectionId(),
            1,
            "select customer_id from customers order by customer_id").getSuccess());
        assertTrue(fixture.backend().getTables(
            fixture.connectionId(), 1, null, null, null, null, 1).getSuccess());

        OperationResponse response = fixture.backend().getColumns(
            fixture.connectionId(), 1, null, null, null, null, 0);
        assertTrue(response.getSuccess());

        assertEquals("HY010",
            fixture.backend().execute(fixture.connectionId(), 1, 0).getSqlState());
        // The table cursor was replaced by the column cursor.
        assertEquals(14, collectColumns(
            fixture.backend(), fixture.connectionId(), 1, response).size());
    }

    @Test
    void answersConnectionInformation() {
        Connected fixture = connected();

        GetInfoResponse name = fixture.backend().getInfo(fixture.connectionId(), 17);
        assertTrue(name.getSuccess());
        assertFalse(name.getText().isEmpty());

        GetInfoResponse version = fixture.backend().getInfo(fixture.connectionId(), 18);
        assertTrue(version.getSuccess());
        assertFalse(version.getText().isEmpty());

        assertEquals("HYC00", fixture.backend().getInfo(fixture.connectionId(), 9999).getSqlState());
    }

    @Test
    void getInfoRequiresConnectedConnection() {
        H2Backend backend = TestData.backend();
        long connectionId = backend.allocConnect().getConnectionId();

        assertEquals("08003", backend.getInfo(connectionId, 17).getSqlState());
        assertEquals("08003", backend.getInfo(99, 17).getSqlState());
    }

    @Test
    void pageDefaultsToTwoRows() {
        Connected fixture = connected();
        OperationResponse response = fixture.backend().execDirect(
            fixture.connectionId(),
            1,
            "select customer_id from customers order by customer_id",
            1);
        Page page = response.getPage();

        assertEquals(1, page.getRowsCount());
        assertTrue(page.getHasMore());
    }

    private static OAuth2Auth oauth2(String token, String tokenType) {
        return OAuth2Auth.newBuilder()
            .setAccessToken(token)
            .setTokenType(tokenType)
            .setExpiresAtUnixSeconds(1800)
            .setScope("read")
            .setIssuer("issuer")
            .build();
    }

    @Test
    void refreshAuthAcceptsValidMaterial() {
        Connected fixture = connected();
        H2Backend backend = fixture.backend();
        long connectionId = fixture.connectionId();

        RefreshAuthResponse first =
            backend.refreshAuth(connectionId, oauth2("first", "Bearer"));
        assertTrue(first.getSuccess());
        assertTrue(first.getSqlState().isEmpty());
        assertTrue(first.getErrorMessage().isEmpty());

        RefreshAuthResponse second =
            backend.refreshAuth(connectionId, oauth2("second", "bearer"));
        assertTrue(second.getSuccess());
    }

    @Test
    void refreshAuthRejectsAnUnknownClosedOrFreedConnection() {
        Connected fixture = connected();
        H2Backend backend = fixture.backend();
        long connectionId = fixture.connectionId();

        assertEquals("08003",
            backend.refreshAuth(99, oauth2("token", "Bearer")).getSqlState());
        assertTrue(backend.disconnect(connectionId).getSuccess());
        assertEquals("08003",
            backend.refreshAuth(connectionId, oauth2("token", "Bearer")).getSqlState());

        long other = backend.allocConnect().getConnectionId();
        assertTrue(backend.connect(other, "DSN=mock").getSuccess());
        assertTrue(backend.freeConnect(other).getSuccess());
        assertEquals("08003",
            backend.refreshAuth(other, oauth2("token", "Bearer")).getSqlState());
    }

    @Test
    void refreshAuthRejectsMalformedMaterial() {
        Connected fixture = connected();
        H2Backend backend = fixture.backend();
        long connectionId = fixture.connectionId();
        assertTrue(backend.refreshAuth(connectionId, oauth2("kept", "Bearer")).getSuccess());

        OAuth2Auth[] malformed = {
            null,
            oauth2("", "Bearer"),
            oauth2("replacement", ""),
            oauth2("replacement", "Basic"),
        };
        for (OAuth2Auth auth : malformed) {
            RefreshAuthResponse reply = backend.refreshAuth(connectionId, auth);
            assertFalse(reply.getSuccess());
            assertEquals("HY000", reply.getSqlState());
        }
    }

    @Test
    void anAlreadyCancelledTokenReturnsHy008WithNoPage() {
        Connected fixture = connected();
        H2Backend backend = fixture.backend();
        backend.setCancel(() -> true);

        OperationResponse reply = backend.execDirect(
            fixture.connectionId(), 1,
            "select customer_id from customers order by customer_id", 1000);

        assertFalse(reply.getSuccess());
        assertEquals("HY008", reply.getSqlState());
        assertEquals("the operation was cancelled", reply.getErrorMessage());
        assertEquals(OperationStatus.OPERATION_STATUS_ERROR, reply.getStatus());
        assertFalse(reply.hasResult(), "a cancelled call returns no result");
        assertFalse(reply.hasPage(), "a cancelled call returns no page");
    }
}
