package dev.flexconnect.odbc.model;

/** A cancellation check a backend consults between scanned rows. */
@FunctionalInterface
public interface CancelToken {
    /** True once the statement cancel tripped this token. */
    boolean isCancelled();

    /** A check that is never cancelled. */
    static CancelToken never() {
        return () -> false;
    }
}
