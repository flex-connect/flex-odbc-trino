package dev.flexconnect.odbc.backend;

import dev.flexconnect.odbc.backend.seam.BackendException;
import dev.flexconnect.odbc.backend.seam.Connection;
import dev.flexconnect.odbc.backend.seam.ConnectionFactory;
import dev.flexconnect.odbc.backend.seam.InfoValue;
import dev.flexconnect.odbc.backend.seam.QueryResult;
import dev.flexconnect.odbc.backend.seam.Statement;
import dev.flexconnect.odbc.data.CsvDataSource;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.model.CatalogPageProvider;
import dev.flexconnect.odbc.model.ColumnCatalog;
import dev.flexconnect.odbc.model.ColumnFilters;
import dev.flexconnect.odbc.model.ColumnPrivilegeFilters;
import dev.flexconnect.odbc.model.ColumnPrivilegesCatalog;
import dev.flexconnect.odbc.model.ColumnSpec;
import dev.flexconnect.odbc.model.Customer;
import dev.flexconnect.odbc.model.DataCell;
import dev.flexconnect.odbc.model.DataPage;
import dev.flexconnect.odbc.model.DataRow;
import dev.flexconnect.odbc.model.DateValue;
import dev.flexconnect.odbc.model.DecimalValue;
import dev.flexconnect.odbc.model.EscapeCatalog;
import dev.flexconnect.odbc.model.ForeignKeyCatalog;
import dev.flexconnect.odbc.model.ForeignKeyFilters;
import dev.flexconnect.odbc.model.Order;
import dev.flexconnect.odbc.model.PagePolicy;
import dev.flexconnect.odbc.model.PrimaryKeyCatalog;
import dev.flexconnect.odbc.model.PrimaryKeyFilters;
import dev.flexconnect.odbc.model.ProcedureColumnsCatalog;
import dev.flexconnect.odbc.model.ProcedureColumnsFilters;
import dev.flexconnect.odbc.model.ProceduresCatalog;
import dev.flexconnect.odbc.model.ProceduresFilters;
import dev.flexconnect.odbc.model.QueryCatalog;
import dev.flexconnect.odbc.model.QueryNormalizer;
import dev.flexconnect.odbc.model.ResultSchema;
import dev.flexconnect.odbc.model.RowCursor;
import dev.flexconnect.odbc.model.SampleData;
import dev.flexconnect.odbc.model.SpecialColumnFilters;
import dev.flexconnect.odbc.model.SpecialColumnsCatalog;
import dev.flexconnect.odbc.model.StatisticsCatalog;
import dev.flexconnect.odbc.model.StatisticsFilters;
import dev.flexconnect.odbc.model.TableCatalog;
import dev.flexconnect.odbc.model.TableFilters;
import dev.flexconnect.odbc.model.TablePrivilegeFilters;
import dev.flexconnect.odbc.model.TablePrivilegesCatalog;
import dev.flexconnect.odbc.model.TimeValue;
import dev.flexconnect.odbc.model.TimestampValue;
import dev.flexconnect.odbc.proto.OperationResponse;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * The sample's backend: a named in-memory H2 database seeded once from the CSV
 * fixture (ADR 0015 section 2, ADR 0018 sections 1, 3, 5, and 7). It implements
 * the sample {@link ConnectionFactory} seam and, through {@link WireBackend},
 * the wire {@code SidecarBackend} surface the gRPC router dispatches on; both
 * surfaces read the one H2 database. The connection is held for the instance's
 * life; {@link #close()} drops the database. JDBC lives only in this class.
 *
 * <p>The backend executes the host-normalized ANSI text exactly as received.
 * A recognised catalog query keeps its checked-in catalog descriptor, and
 * every catalog function reads the catalog model. Ordinary SQL with no catalog
 * entry executes on H2 and describes its result set from
 * {@code ResultSetMetaData}; it never uses {@code DatabaseMetaData} or
 * {@code INFORMATION_SCHEMA}.
 */
public final class H2Backend extends WireBackend implements ConnectionFactory {
    private static final String NAME_PREFIX = "flex_odbc_";
    private static final String USER = "sa";
    private static final String PASSWORD = "";
    private static final String SAMPLE_NAME = "flex-odbc H2 sample";
    private static final String SAMPLE_VERSION = "0.1.0";
    private static final AtomicLong NEXT_NAME = new AtomicLong();

    private final String url;
    private final List<Customer> customers;
    private java.sql.Connection connection;

    private H2Backend(String url, java.sql.Connection connection, List<Customer> customers) {
        super();
        this.url = url;
        this.connection = connection;
        this.customers = List.copyOf(customers);
    }

    /** Load the fixture named by {@code FLEX_ODBC_SAMPLE_DATA} into a new database. */
    public static H2Backend loadFromEnvironment() {
        return build(CsvDataSource.loadFromEnvironment());
    }

    /** Load the fixture in {@code directory} into a new database. */
    public static H2Backend load(Path directory) {
        return build(CsvDataSource.load(directory));
    }

    /** The JDBC URL of this instance's database. */
    public String url() {
        return url;
    }

    /**
     * Open a fresh seam connection over the held JDBC connection. The
     * connection string is accepted and ignored; no second JDBC connection is
     * opened.
     */
    @Override
    public Connection connect(String connectionString) throws BackendException {
        java.sql.Connection current = connection;
        if (current == null) {
            throw new BackendException("08003", "the database is closed");
        }
        return new SeamConnection(current, customers);
    }

    /** Close the connection, dropping the in-memory database; idempotent. */
    public void close() {
        java.sql.Connection current = connection;
        if (current == null) {
            return;
        }
        connection = null;
        try {
            current.close();
        } catch (SQLException ex) {
            throw new IllegalStateException("failed to close " + url, ex);
        }
    }

    /** Free the wire environment and drop the database; {@link #close()} is idempotent. */
    @Override
    public OperationResponse freeEnv() {
        OperationResponse response = super.freeEnv();
        close();
        return response;
    }

    /** The DBMS name this backend reports for wire {@code getInfo} type 17. */
    @Override
    protected String sampleName() {
        return SAMPLE_NAME;
    }

    private static H2Backend build(SampleData data) {
        // IGNORE_CATALOGS lets the three-part catalog-qualified sample text
        // resolve against the unique in-memory database name; the database
        // keeps its flex_odbc_<n> name.
        String url = "jdbc:h2:mem:" + NAME_PREFIX + NEXT_NAME.incrementAndGet()
            + ";DATABASE_TO_LOWER=TRUE"
            + ";IGNORE_CATALOGS=TRUE";
        java.sql.Connection connection;
        try {
            connection = DriverManager.getConnection(url, USER, PASSWORD);
        } catch (SQLException ex) {
            throw new IllegalStateException("failed to open " + url, ex);
        }
        try {
            createSchema(connection);
            seedCustomers(connection, data.customers());
            seedOrders(connection, data.orders());
            setDefaultSchema(connection);
            createAliases(connection);
        } catch (SQLException ex) {
            closeQuietly(connection);
            throw new IllegalStateException("failed to seed " + url, ex);
        }
        return new H2Backend(url, connection, data.customers());
    }

    private static void createSchema(java.sql.Connection connection) throws SQLException {
        try (java.sql.Statement statement = connection.createStatement()) {
            statement.execute("create schema dbo");
            statement.execute("create table dbo.customers ("
                + "customer_id INTEGER NOT NULL, "
                + "name VARCHAR(64) NOT NULL, "
                + "country VARCHAR(2) NOT NULL, "
                + "created_at TIMESTAMP(3) NOT NULL, "
                + "credit_limit DECIMAL(10,2) NOT NULL, "
                + "active BOOLEAN NOT NULL, "
                + "rating DOUBLE PRECISION NOT NULL)");
            statement.execute("create table dbo.orders ("
                + "order_id INTEGER NOT NULL, "
                + "customer_id INTEGER NOT NULL, "
                + "revenue DECIMAL(10,2) NOT NULL, "
                + "order_ts TIMESTAMP(3) NOT NULL, "
                + "discount_rate DOUBLE PRECISION NOT NULL, "
                + "quantity INTEGER NOT NULL, "
                + "paid BOOLEAN NOT NULL)");
        }
    }

    /** Make {@code dbo} the held connection's default schema so unqualified
     * catalog text resolves. */
    private static void setDefaultSchema(java.sql.Connection connection) throws SQLException {
        try (java.sql.Statement statement = connection.createStatement()) {
            statement.execute("set schema dbo");
        }
    }

    /** Register the two sample stored procedures as H2 {@code CREATE ALIAS}
     * routines so {@code {call ...}} has a deterministic model. */
    private static void createAliases(java.sql.Connection connection) throws SQLException {
        String className = H2Backend.class.getName();
        try (java.sql.Statement statement = connection.createStatement()) {
            statement.execute("create alias dbo.usp_customers for \""
                + className + ".uspCustomers\"");
            statement.execute("create alias dbo.usp_orders for \""
                + className + ".uspOrders\"");
        }
    }

    /** The fixture customer count the {@code dbo.usp_customers} alias returns. */
    public static int uspCustomers() {
        return 6;
    }

    /** The fixture order count the {@code dbo.usp_orders} alias returns. */
    public static int uspOrders() {
        return 7;
    }

    private static void seedCustomers(java.sql.Connection connection, List<Customer> customers)
            throws SQLException {
        String sql = "insert into dbo.customers (customer_id, name, country, created_at,"
            + " credit_limit, active, rating) values (?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (Customer customer : customers) {
                statement.setInt(1, (int) customer.customerId());
                statement.setString(2, customer.name());
                statement.setString(3, customer.country());
                statement.setObject(4, toLocalDateTime(customer.createdAt()));
                statement.setBigDecimal(5, toBigDecimal(customer.creditLimit()));
                statement.setBoolean(6, customer.active());
                statement.setDouble(7, customer.rating());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private static void seedOrders(java.sql.Connection connection, List<Order> orders)
            throws SQLException {
        String sql = "insert into dbo.orders (order_id, customer_id, revenue, order_ts,"
            + " discount_rate, quantity, paid) values (?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (Order order : orders) {
                statement.setInt(1, (int) order.orderId());
                statement.setInt(2, (int) order.customerId());
                statement.setBigDecimal(3, toBigDecimal(order.revenue()));
                statement.setObject(4, toLocalDateTime(order.orderTs()));
                statement.setDouble(5, order.discountRate());
                statement.setInt(6, (int) order.quantity());
                statement.setBoolean(7, order.paid());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private static BigDecimal toBigDecimal(DecimalValue value) {
        return new BigDecimal(value.unscaled(), value.scale());
    }

    private static LocalDateTime toLocalDateTime(TimestampValue value) {
        return LocalDateTime.of(
            value.year(),
            value.month(),
            value.day(),
            value.hour(),
            value.minute(),
            value.second(),
            value.nanosecond());
    }

    private static void closeQuietly(java.sql.Connection connection) {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // The seed failure is the error worth reporting.
        }
    }

    /** Close a JDBC result set, ignoring a close failure. */
    private static void closeQuietly(ResultSet rows) {
        if (rows == null) {
            return;
        }
        try {
            rows.close();
        } catch (SQLException ignored) {
            // The derivation failure is the error worth reporting.
        }
    }

    /** Map a JDBC failure to the seam's checked failure channel. */
    private static BackendException backendException(SQLException error) {
        String state = error.getSQLState();
        String sqlState = state != null && state.length() == 5 ? state : "HY000";
        String message = error.getMessage();
        return new BackendException(sqlState, message == null ? error.toString() : message);
    }

    /** Whether the normalized text is an ODBC escape the catalog layer owns. */
    private static boolean isEscapeShaped(String normalized) {
        return normalized.contains("{call")
            || normalized.contains("{escape")
            || normalized.contains("{guid");
    }

    /** Whether the normalized text opens with a searched-DML keyword. */
    private static boolean isSearchedDmlText(String normalized) {
        int space = normalized.indexOf(' ');
        String keyword = space < 0 ? normalized : normalized.substring(0, space);
        return keyword.equals("insert")
            || keyword.equals("update")
            || keyword.equals("delete")
            || keyword.equals("merge");
    }

    /**
     * Derive a result descriptor from JDBC metadata for the arbitrary path.
     * H2 reports JDBC precision and scale; the wire carries the concise ODBC
     * type, column size, and decimal digits. An unmapped JDBC type has no
     * representable ODBC code and fails with {@code HY000}.
     */
    private static ResultSchema deriveSchema(ResultSet rows)
            throws SQLException, BackendException {
        ResultSetMetaData meta = rows.getMetaData();
        int count = meta.getColumnCount();
        List<ColumnSpec> columns = new ArrayList<>(count);
        for (int index = 1; index <= count; index++) {
            WireShape shape = wireShape(
                meta.getColumnType(index),
                meta.getPrecision(index),
                meta.getScale(index));
            columns.add(new ColumnSpec(
                meta.getColumnLabel(index),
                shape.typeCode(),
                shape.columnSize(),
                shape.decimalDigits(),
                odbcNullability(meta.isNullable(index))));
        }
        return new ResultSchema(columns);
    }

    /**
     * Map the JDBC nullability to the ODBC tri-state. H2 cannot always
     * determine a result column's nullability, so any value other than the two
     * known JDBC states is reported as unknown.
     */
    static int odbcNullability(int jdbcNullability) {
        return switch (jdbcNullability) {
            case ResultSetMetaData.columnNoNulls -> ColumnSpec.NO_NULLS;
            case ResultSetMetaData.columnNullable -> ColumnSpec.NULLABLE;
            case ResultSetMetaData.columnNullableUnknown -> ColumnSpec.NULLABLE_UNKNOWN;
            default -> ColumnSpec.NULLABLE_UNKNOWN;
        };
    }

    /**
     * Map a {@code java.sql.Types} code and its JDBC precision/scale to the
     * concise ODBC wire shape. Exact numeric sizes are the JDBC precision;
     * character and binary sizes are the declared length; approximate
     * numerics and datetimes use the ODBC column size.
     */
    private static WireShape wireShape(int jdbcType, int precision, int scale)
            throws BackendException {
        int fraction = Math.max(0, Math.min(38, scale));
        long size = precision;
        return switch (jdbcType) {
            case Types.DECIMAL, Types.NUMERIC -> new WireShape(3, size, fraction);
            case Types.INTEGER -> new WireShape(4, 10, 0);
            // H2 TINYINT is signed; SQL_TINYINT (-6) is unsigned and the host
            // validates it as 0..=255, so the signed value keeps SMALLINT.
            case Types.SMALLINT, Types.TINYINT -> new WireShape(5, 5, 0);
            case Types.BIGINT -> new WireShape(-5, 19, 0);
            case Types.REAL -> new WireShape(7, 24, 0);
            case Types.FLOAT, Types.DOUBLE -> new WireShape(6, 53, 0);
            case Types.BIT, Types.BOOLEAN -> new WireShape(-7, 1, 0);
            case Types.CHAR -> new WireShape(1, size, 0);
            case Types.VARCHAR -> new WireShape(12, size, 0);
            case Types.LONGVARCHAR -> new WireShape(-1, size, 0);
            case Types.BINARY -> new WireShape(-2, size, 0);
            case Types.VARBINARY -> new WireShape(-3, size, 0);
            case Types.LONGVARBINARY -> new WireShape(-4, size, 0);
            case Types.DATE -> new WireShape(91, 10, 0);
            case Types.TIME -> new WireShape(
                92, 8 + (fraction > 0 ? fraction + 1 : 0), fraction);
            case Types.TIMESTAMP -> new WireShape(
                93, 19 + (fraction > 0 ? fraction + 1 : 0), fraction);
            case Types.NCHAR -> new WireShape(-8, size, 0);
            case Types.NVARCHAR -> new WireShape(-9, size, 0);
            case Types.LONGNVARCHAR -> new WireShape(-10, size, 0);
            default -> throw new BackendException(
                "HY000", "unsupported result type " + jdbcType);
        };
    }

    /** Concise ODBC wire shape for one JDBC column. */
    private record WireShape(int typeCode, long columnSize, int decimalDigits) {
    }

    /** Map one JDBC value by the catalog column's type code. */
    private static DataCell toCell(ColumnSpec column, Object value) throws BackendException {
        if (value == null) {
            return DataCell.NULL;
        }
        switch (column.typeCode()) {
            case 4:
            case 5:
            case -5:
            case -6:
                return DataCell.integer(((Number) value).longValue());
            case 2:
            case 3:
                BigDecimal decimal = (BigDecimal) value;
                int digits = column.decimalDigits();
                BigDecimal normalized;
                try {
                    normalized = decimal.setScale(digits, RoundingMode.UNNECESSARY);
                } catch (ArithmeticException error) {
                    throw new BackendException("HY000",
                        "decimal value " + decimal + " does not fit scale " + digits);
                }
                // The wire and the model hold DECIMAL(38); a wider value is
                // rejected, never truncated.
                if (normalized.precision() > 38) {
                    throw new BackendException("22003",
                        "decimal value " + decimal + " exceeds DECIMAL(38)");
                }
                return DataCell.decimal(new DecimalValue(
                    normalized.unscaledValue(), normalized.scale()));
            case 6:
            case 7:
            case 8:
                return DataCell.real(((Number) value).doubleValue());
            case -7:
                return DataCell.bit((Boolean) value);
            case -9:
            case 12:
            case 1:
            case -1:
                return DataCell.text(value.toString());
            case 93:
                return DataCell.timestamp(toTimestamp(value));
            case 91:
                return DataCell.date(toDate(value));
            case 92:
                return DataCell.time(toTime(value));
            case -2:
            case -3:
            case -11:
                return DataCell.binary((byte[]) value);
            default:
                throw new BackendException("HY000", "unsupported result type " + column.typeCode());
        }
    }

    private static TimestampValue toTimestamp(Object value) throws BackendException {
        if (value instanceof LocalDateTime local) {
            return new TimestampValue(
                local.getYear(),
                local.getMonthValue(),
                local.getDayOfMonth(),
                local.getHour(),
                local.getMinute(),
                local.getSecond(),
                local.getNano());
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return toTimestamp(timestamp.toLocalDateTime());
        }
        throw new BackendException("HY000", "unsupported timestamp value");
    }

    private static DateValue toDate(Object value) throws BackendException {
        if (value instanceof LocalDate local) {
            return new DateValue(local.getYear(), local.getMonthValue(), local.getDayOfMonth());
        }
        if (value instanceof java.sql.Date date) {
            return toDate(date.toLocalDate());
        }
        throw new BackendException("HY000", "unsupported date value");
    }

    private static TimeValue toTime(Object value) throws BackendException {
        if (value instanceof LocalTime local) {
            return new TimeValue(
                local.getHour(), local.getMinute(), local.getSecond(), local.getNano());
        }
        if (value instanceof java.sql.Time time) {
            return toTime(time.toLocalTime());
        }
        throw new BackendException("HY000", "unsupported time value");
    }

    /** A seam connection over the instance's held JDBC connection. */
    private static final class SeamConnection implements Connection {
        private final java.sql.Connection jdbcConnection;
        private final List<Customer> customers;
        private final List<SeamStatement> statements = new ArrayList<>();
        private boolean closed;

        SeamConnection(java.sql.Connection jdbcConnection, List<Customer> customers) {
            this.jdbcConnection = jdbcConnection;
            this.customers = customers;
        }

        @Override
        public Statement createStatement() {
            try {
                SeamStatement statement =
                    new SeamStatement(jdbcConnection.createStatement(), customers);
                statements.add(statement);
                return statement;
            } catch (SQLException error) {
                throw new IllegalStateException("failed to create a statement", error);
            }
        }

        @Override
        public InfoValue info(int infoType) throws BackendException {
            return switch (infoType) {
                case 17 -> new InfoValue.Text(SAMPLE_NAME);
                case 18 -> new InfoValue.Text(SAMPLE_VERSION);
                default -> throw new BackendException(
                    "HYC00", "unsupported information type");
            };
        }

        @Override
        public List<String> schemas() throws BackendException {
            try (ResultSet rows = jdbcConnection.getMetaData().getSchemas()) {
                List<String> names = new ArrayList<>();
                while (rows.next()) {
                    names.add(rows.getString("TABLE_SCHEM"));
                }
                return names;
            } catch (SQLException error) {
                throw backendException(error);
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            for (SeamStatement statement : List.copyOf(statements)) {
                statement.close();
            }
            statements.clear();
        }
    }

    /** A seam statement over one JDBC statement on the held connection. */
    private static final class SeamStatement implements Statement {
        private final java.sql.Statement jdbcStatement;
        private final List<Customer> customers;
        private ResultSchema schema = ResultSchema.empty();
        // The live query cursor, or null when there is none or it is exhausted.
        private ResultSet resultSet;
        private ResultSchema cursorSchema;
        // Rows read from the live result set but not yet delivered, kept so a
        // cancelled page leaves the cursor unchanged.
        private final List<DataRow> pendingRows = new ArrayList<>();
        // The live catalog, escape, or date-catalog cursor, or null when there
        // is none or it is exhausted.
        private RowCursor catalogCursor;
        private boolean closed;

        SeamStatement(java.sql.Statement jdbcStatement, List<Customer> customers) {
            this.jdbcStatement = jdbcStatement;
            this.customers = customers;
        }

        @Override
        public QueryResult execute(String sql, int maxRows) throws BackendException {
            return execute(sql, maxRows, CancelToken.never());
        }

        @Override
        public QueryResult execute(String sql, int maxRows, CancelToken cancel)
                throws BackendException {
            if (cancel.isCancelled()) {
                return null;
            }
            String normalized = QueryNormalizer.normalize(sql);
            EscapeCatalog.Selection escape = EscapeCatalog.lookup(normalized);
            if (escape != null) {
                closeCursors();
                schema = escape.schema();
                RowCursor cursor = new RowCursor(new CatalogPageProvider(escape::rows));
                DataPage page = cursor.tryTakePage(maxRows, cancel);
                if (page == null) {
                    cursor.close();
                    return null;
                }
                if (page.hasMore()) {
                    catalogCursor = cursor;
                } else {
                    cursor.close();
                }
                return new QueryResult(schema, page);
            }
            QueryCatalog.Spec spec = QueryCatalog.lookup(normalized);
            if (spec != null) {
                return executeCatalog(sql, spec, maxRows, cancel);
            }
            // The escape layer owns escape-shaped text: an unrecognised
            // `{call}`/`{escape}`/`{guid}` spelling never reaches H2. Only
            // ordinary SQL falls through to the arbitrary path.
            if (isEscapeShaped(normalized)) {
                throw new BackendException("HYC00", "unknown query");
            }
            return executeArbitrary(sql, normalized, maxRows, cancel);
        }

        /** Execute a recognised catalog query and keep its catalog descriptor. */
        private QueryResult executeCatalog(
                String sql, QueryCatalog.Spec spec, int maxRows, CancelToken cancel)
                throws BackendException {
            closeCursors();
            schema = spec.schema();
            if (spec.kind() == QueryCatalog.Kind.CUSTOMER_NAME_BY_DATE) {
                return executeCustomerNameByDate(sql, maxRows, cancel);
            }
            if (schema.columns().isEmpty()) {
                executeWithoutRows(sql);
                if (cancel.isCancelled()) {
                    return null;
                }
                return new QueryResult(ResultSchema.empty(), DataPage.EMPTY);
            }
            try {
                jdbcStatement.execute(sql);
                resultSet = jdbcStatement.getResultSet();
            } catch (SQLException error) {
                throw backendException(error);
            }
            if (resultSet == null) {
                return new QueryResult(schema, DataPage.EMPTY);
            }
            cursorSchema = schema;
            DataPage page = takeQueryPage(maxRows, cancel);
            if (page == null) {
                return null;
            }
            return new QueryResult(schema, page);
        }

        /**
         * Execute ordinary SQL that has no catalog entry. A result set derives
         * its descriptor from JDBC metadata; a searched DML reports its update
         * count; any other non-result statement is a plain non-query.
         */
        private QueryResult executeArbitrary(
                String sql, String normalized, int maxRows, CancelToken cancel)
                throws BackendException {
            closeCursors();
            if (cancel.isCancelled()) {
                return null;
            }
            boolean hasResultSet;
            try {
                hasResultSet = jdbcStatement.execute(sql);
            } catch (SQLException error) {
                throw backendException(error);
            }
            if (!hasResultSet) {
                if (cancel.isCancelled()) {
                    return null;
                }
                Long updateCount = null;
                if (isSearchedDmlText(normalized)) {
                    try {
                        updateCount = (long) jdbcStatement.getUpdateCount();
                    } catch (SQLException error) {
                        throw backendException(error);
                    }
                }
                schema = ResultSchema.empty();
                return new QueryResult(ResultSchema.empty(), DataPage.EMPTY, updateCount);
            }
            // Derive the descriptor from a local result set and assign the
            // cursor only on success, so a failed execute leaves no open cursor
            // for a later fetch.
            ResultSet rows = null;
            ResultSchema derived;
            try {
                rows = jdbcStatement.getResultSet();
                if (rows == null) {
                    schema = ResultSchema.empty();
                    return new QueryResult(ResultSchema.empty(), DataPage.EMPTY);
                }
                derived = deriveSchema(rows);
            } catch (SQLException error) {
                closeQuietly(rows);
                throw backendException(error);
            } catch (BackendException error) {
                closeQuietly(rows);
                throw error;
            }
            if (hasDecimalColumn(derived)) {
                return streamWidenedDecimals(sql, rows, derived, maxRows, cancel);
            }
            resultSet = rows;
            cursorSchema = derived;
            schema = derived;
            DataPage page = takeQueryPage(maxRows, cancel);
            if (page == null) {
                return null;
            }
            return new QueryResult(schema, page);
        }

        /** Whether the derived arbitrary schema contains a decimal column. */
        private static boolean hasDecimalColumn(ResultSchema resultSchema) {
            for (ColumnSpec column : resultSchema.columns()) {
                if (column.typeCode() == 3) {
                    return true;
                }
            }
            return false;
        }

        /**
         * Stream an arbitrary result whose derived schema has a decimal
         * column. The schema is sent once with the execute reply and later
         * pages carry only rows, so the final digits must be known before the
         * first page: drain the live result set once to widen every decimal
         * column's wire digits to the largest scale any non-NULL value carries
         * (capped at 38), then re-execute and stream pages from the widened
         * result set without retaining the rows.
         */
        private QueryResult streamWidenedDecimals(
                String sql, ResultSet rows, ResultSchema derived, int maxRows,
                CancelToken cancel) throws BackendException {
            ResultSchema widened = widenDecimalSchema(rows, derived, cancel);
            if (widened == null) {
                return null;
            }
            if (cancel.isCancelled()) {
                return null;
            }
            ResultSet streamed;
            try {
                if (!jdbcStatement.execute(sql)) {
                    schema = ResultSchema.empty();
                    return new QueryResult(ResultSchema.empty(), DataPage.EMPTY);
                }
                streamed = jdbcStatement.getResultSet();
            } catch (SQLException error) {
                throw backendException(error);
            }
            if (streamed == null) {
                schema = ResultSchema.empty();
                return new QueryResult(ResultSchema.empty(), DataPage.EMPTY);
            }
            resultSet = streamed;
            cursorSchema = widened;
            schema = widened;
            DataPage page = takeQueryPage(maxRows, cancel);
            if (page == null) {
                return null;
            }
            return new QueryResult(widened, page);
        }

        /**
         * Drain the live result set to find the largest scale each decimal
         * column carries, then close it. Returns null when the token trips
         * before the scan completes.
         */
        private static ResultSchema widenDecimalSchema(
                ResultSet rows, ResultSchema derived, CancelToken cancel)
                throws BackendException {
            List<ColumnSpec> sourceColumns = derived.columns();
            int count = sourceColumns.size();
            int[] digits = new int[count];
            for (int index = 0; index < count; index++) {
                digits[index] = sourceColumns.get(index).decimalDigits();
            }
            try {
                while (rows.next()) {
                    if (cancel.isCancelled()) {
                        return null;
                    }
                    for (int index = 0; index < count; index++) {
                        if (sourceColumns.get(index).typeCode() != 3) {
                            continue;
                        }
                        Object value = rows.getObject(index + 1);
                        if (value == null) {
                            continue;
                        }
                        int scale = ((BigDecimal) value).scale();
                        if (scale > 38) {
                            throw new BackendException("HY000",
                                "decimal value " + value + " does not fit scale 38");
                        }
                        digits[index] = Math.max(digits[index], scale);
                    }
                }
            } catch (SQLException error) {
                throw backendException(error);
            } finally {
                closeQuietly(rows);
            }
            if (cancel.isCancelled()) {
                return null;
            }
            List<ColumnSpec> columns = new ArrayList<>(count);
            for (int index = 0; index < count; index++) {
                ColumnSpec column = sourceColumns.get(index);
                if (column.typeCode() != 3) {
                    columns.add(column);
                    continue;
                }
                columns.add(new ColumnSpec(
                    column.name(),
                    column.typeCode(),
                    column.columnSize(),
                    Math.min(digits[index], 38),
                    column.nullability()));
            }
            return new ResultSchema(columns);
        }

        /**
         * Serve the bound-value date-cast predicate from the fixture customers:
         * the substituted timestamp literal matches the customer's
         * {@code created_at} date part.
         */
        private QueryResult executeCustomerNameByDate(
                String sql, int maxRows, CancelToken cancel) {
            if (cancel.isCancelled()) {
                return null;
            }
            RowCursor cursor = new RowCursor(
                new CatalogPageProvider(() -> customerNameByDateRows(sql)));
            DataPage page = cursor.tryTakePage(maxRows, cancel);
            if (page == null) {
                cursor.close();
                return null;
            }
            if (page.hasMore()) {
                catalogCursor = cursor;
            } else {
                cursor.close();
            }
            return new QueryResult(schema, page);
        }

        /** The fixture customer rows matching the date-cast predicate. */
        private List<DataRow> customerNameByDateRows(String sql) {
            String normalized = QueryNormalizer.normalize(sql);
            String literal = normalized
                .substring(QueryCatalog.BY_CREATED_DATE_PREFIX.length())
                .trim();
            String date = datePart(literal);
            List<DataRow> rows = new ArrayList<>();
            if (date != null) {
                for (Customer customer : customers) {
                    TimestampValue created = customer.createdAt();
                    String createdDate = String.format(
                        Locale.ROOT,
                        "%04d-%02d-%02d",
                        created.year(),
                        created.month(),
                        created.day());
                    if (createdDate.equals(date)) {
                        rows.add(DataRow.of(DataCell.text(customer.name())));
                        break;
                    }
                }
            }
            return rows;
        }

        /** The first ten characters of a single-quoted SQL string literal. */
        private static String datePart(String literal) {
            if (literal.length() < 2
                    || literal.charAt(0) != '\''
                    || literal.charAt(literal.length() - 1) != '\'') {
                return null;
            }
            String inner = literal.substring(1, literal.length() - 1).replace("''", "'");
            return inner.length() >= 10 ? inner.substring(0, 10) : null;
        }

        /** Execute text whose catalog schema has no columns; discard any rows. */
        private void executeWithoutRows(String sql) throws BackendException {
            try {
                jdbcStatement.execute(sql);
                ResultSet rows = jdbcStatement.getResultSet();
                if (rows != null) {
                    try {
                        rows.close();
                    } catch (SQLException ignored) {
                        // Best-effort close; the text already executed.
                    }
                }
            } catch (SQLException error) {
                throw backendException(error);
            }
        }

        @Override
        public DataPage fetch(int maxRows) throws BackendException {
            return fetch(maxRows, CancelToken.never());
        }

        @Override
        public DataPage fetch(int maxRows, CancelToken cancel) throws BackendException {
            if (cancel.isCancelled()) {
                return null;
            }
            RowCursor cursor = catalogCursor;
            if (cursor != null) {
                DataPage page = cursor.tryTakePage(maxRows, cancel);
                if (page == null) {
                    return null;
                }
                if (!page.hasMore()) {
                    catalogCursor = null;
                    cursor.close();
                }
                return page;
            }
            if (resultSet != null) {
                return takeQueryPage(maxRows, cancel);
            }
            return DataPage.EMPTY;
        }

        /** Read one JDBC row into the catalog-owned cell shape. */
        private static DataRow readRow(ResultSet rows, ResultSchema resultSchema)
                throws SQLException, BackendException {
            List<ColumnSpec> columns = resultSchema.columns();
            List<DataCell> cells = new ArrayList<>(columns.size());
            for (int index = 0; index < columns.size(); index++) {
                cells.add(toCell(columns.get(index), cellValue(rows, index + 1,
                    columns.get(index).typeCode())));
            }
            return new DataRow(cells);
        }

        /**
         * Read one cell value, asking JDBC for the temporal Java class a
         * date/time column needs so H2 keeps the fractional seconds it stores.
         */
        private static Object cellValue(ResultSet rows, int index, int typeCode)
                throws SQLException {
            return switch (typeCode) {
                case 91 -> rows.getObject(index, LocalDate.class);
                case 92 -> rows.getObject(index, LocalTime.class);
                case 93 -> rows.getObject(index, LocalDateTime.class);
                default -> rows.getObject(index);
            };
        }

        /**
         * Read the next forward-only page from the live JDBC result set,
         * observing {@code cancel} before every row and before committing the
         * page. A cancelled call restores the rows it read so the cursor is
         * unchanged.
         */
        private DataPage takeQueryPage(int maxRows, CancelToken cancel)
                throws BackendException {
            ResultSet rows = resultSet;
            if (rows == null) {
                return DataPage.EMPTY;
            }
            int size = PagePolicy.pageSize(maxRows);
            List<DataRow> page = new ArrayList<>();
            try {
                while (page.size() < size && !pendingRows.isEmpty()) {
                    if (cancel.isCancelled()) {
                        restorePending(page);
                        return null;
                    }
                    page.add(pendingRows.remove(0));
                }
                while (page.size() < size) {
                    if (cancel.isCancelled()) {
                        restorePending(page);
                        return null;
                    }
                    if (!rows.next()) {
                        break;
                    }
                    page.add(readRow(rows, cursorSchema));
                }
                if (cancel.isCancelled()) {
                    restorePending(page);
                    return null;
                }
                boolean hasMore = false;
                if (page.size() == size && rows.next()) {
                    DataRow lookahead = readRow(rows, cursorSchema);
                    if (cancel.isCancelled()) {
                        pendingRows.add(0, lookahead);
                        restorePending(page);
                        return null;
                    }
                    pendingRows.add(lookahead);
                    hasMore = true;
                }
                if (!hasMore) {
                    closeQueryCursor();
                }
                return new DataPage(page, hasMore);
            } catch (SQLException error) {
                throw backendException(error);
            }
        }

        /** Put rows read for a cancelled page back at the front of the buffer. */
        private void restorePending(List<DataRow> page) {
            if (!page.isEmpty()) {
                pendingRows.addAll(0, page);
            }
        }

        private void closeQueryCursor() {
            ResultSet rows = resultSet;
            resultSet = null;
            cursorSchema = null;
            pendingRows.clear();
            if (rows != null) {
                try {
                    rows.close();
                } catch (SQLException ignored) {
                    // Best-effort close.
                }
            }
        }

        private void closeCatalogCursor() {
            RowCursor cursor = catalogCursor;
            catalogCursor = null;
            if (cursor != null) {
                cursor.close();
            }
        }

        private void closeCursors() {
            closeQueryCursor();
            closeCatalogCursor();
        }

        @Override
        public ResultSchema schema() {
            return schema;
        }

        @Override
        public QueryResult tables(TableFilters filters, int maxRows) {
            return catalog(
                TableCatalog.schema(), () -> TableCatalog.rows(filters), maxRows);
        }

        @Override
        public QueryResult columns(ColumnFilters filters, int maxRows) {
            return catalog(
                ColumnCatalog.schema(), () -> ColumnCatalog.rows(filters), maxRows);
        }

        @Override
        public QueryResult primaryKeys(PrimaryKeyFilters filters, int maxRows) {
            return catalog(
                PrimaryKeyCatalog.schema(), () -> PrimaryKeyCatalog.rows(filters), maxRows);
        }

        @Override
        public QueryResult foreignKeys(ForeignKeyFilters filters, int maxRows) {
            return catalog(
                ForeignKeyCatalog.schema(), () -> ForeignKeyCatalog.rows(filters), maxRows);
        }

        @Override
        public QueryResult statistics(StatisticsFilters filters, int maxRows) {
            return catalog(
                StatisticsCatalog.schema(), () -> StatisticsCatalog.rows(filters), maxRows);
        }

        @Override
        public QueryResult specialColumns(SpecialColumnFilters filters, int maxRows) {
            return catalog(
                SpecialColumnsCatalog.schema(),
                () -> SpecialColumnsCatalog.rows(filters),
                maxRows);
        }

        @Override
        public QueryResult procedures(ProceduresFilters filters, int maxRows) {
            return catalog(
                ProceduresCatalog.schema(), () -> ProceduresCatalog.rows(filters), maxRows);
        }

        @Override
        public QueryResult procedureColumns(ProcedureColumnsFilters filters, int maxRows) {
            return catalog(
                ProcedureColumnsCatalog.schema(),
                () -> ProcedureColumnsCatalog.rows(filters),
                maxRows);
        }

        @Override
        public QueryResult tablePrivileges(TablePrivilegeFilters filters, int maxRows) {
            return catalog(
                TablePrivilegesCatalog.schema(),
                () -> TablePrivilegesCatalog.rows(filters),
                maxRows);
        }

        @Override
        public QueryResult columnPrivileges(ColumnPrivilegeFilters filters, int maxRows) {
            return catalog(
                ColumnPrivilegesCatalog.schema(),
                () -> ColumnPrivilegesCatalog.rows(filters),
                maxRows);
        }

        /** Serve one catalog call from the checked-in model catalog. */
        private QueryResult catalog(
                ResultSchema resultSchema, Supplier<List<DataRow>> rows, int maxRows) {
            closeCursors();
            schema = resultSchema;
            RowCursor cursor = new RowCursor(new CatalogPageProvider(rows));
            DataPage page = cursor.tryTakeCatalogPage(maxRows, CancelToken.never());
            if (page.hasMore()) {
                catalogCursor = cursor;
            } else {
                cursor.close();
            }
            return new QueryResult(resultSchema, page);
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            closeCursors();
            try {
                jdbcStatement.close();
            } catch (SQLException ignored) {
                // Best-effort close.
            }
        }
    }
}
