package dev.flexconnect.odbc;

import dev.flexconnect.odbc.server.GrpcOptions;

/** Composition root: select the backend and run the gRPC server. */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) {
        String backend = System.getenv("FLEX_ODBC_TRINO_BACKEND");
        System.exit(GrpcOptions.run(
            args, options -> GrpcOptions.sessionFactory(backend, options.config())));
    }
}
