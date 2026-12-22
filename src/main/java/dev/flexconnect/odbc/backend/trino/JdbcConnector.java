package dev.flexconnect.odbc.backend.trino;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/** Opens a JDBC connection; injectable so tests can supply a fake driver. */
@FunctionalInterface
public interface JdbcConnector {
    /** Open one JDBC connection for the Trino URL and properties. */
    Connection open(String url, Properties properties) throws SQLException;

    /** The production connector backed by {@link DriverManager}. */
    static JdbcConnector driverManager() {
        return (url, properties) -> DriverManager.getConnection(url, properties);
    }
}
