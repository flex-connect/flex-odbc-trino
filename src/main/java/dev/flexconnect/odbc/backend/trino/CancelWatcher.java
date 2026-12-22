package dev.flexconnect.odbc.backend.trino;

import dev.flexconnect.odbc.model.CancelToken;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Polls a cancel token while a JDBC call is in flight and calls
 * {@link Statement#cancel()} once when the token trips. The watcher is a
 * daemon thread and is stopped when the call returns.
 */
public final class CancelWatcher implements AutoCloseable {
    private static final long POLL_MILLIS = 50L;

    private final AtomicBoolean done = new AtomicBoolean();
    private final Thread thread;

    public CancelWatcher(Statement statement, CancelToken cancel) {
        this.thread = new Thread(() -> {
            while (!done.get()) {
                if (cancel.isCancelled()) {
                    try {
                        statement.cancel();
                    } catch (SQLException ignored) {
                        // Best-effort cancel; the caller reports HY008.
                    }
                    return;
                }
                try {
                    Thread.sleep(POLL_MILLIS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }, "trino-cancel-watcher");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    @Override
    public void close() {
        done.set(true);
        thread.interrupt();
    }
}
