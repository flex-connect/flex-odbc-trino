package dev.flexconnect.odbc;

import dev.flexconnect.odbc.server.GrpcOptions;
import dev.flexconnect.odbc.server.GrpcOptions.GrpcUsageException;
import dev.flexconnect.odbc.server.GrpcSession.SessionFactory;

/** Composition root: select the backend and run the gRPC server. */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) {
        SessionFactory factory;
        try {
            factory = GrpcOptions.sessionFactory(
                System.getenv("FLEX_ODBC_TRINO_BACKEND"));
        } catch (GrpcUsageException ex) {
            System.err.println(ex.getMessage());
            System.exit(2);
            return;
        }
        System.exit(GrpcOptions.run(args, factory));
    }
}
