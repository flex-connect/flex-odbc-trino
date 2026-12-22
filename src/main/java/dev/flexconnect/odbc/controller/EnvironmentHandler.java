package dev.flexconnect.odbc.controller;

import dev.flexconnect.odbc.backend.SidecarBackend;
import dev.flexconnect.odbc.proto.OperationResponse;

/** Environment-level operations. */
public final class EnvironmentHandler {
    private EnvironmentHandler() {
    }

    public static OperationResponse allocEnv(SidecarBackend backend) {
        return backend.allocEnv();
    }

    public static OperationResponse freeEnv(SidecarBackend backend) {
        return backend.freeEnv();
    }

    public static OperationResponse setEnvAttr(
            SidecarBackend backend, int attribute, long value) {
        return backend.setEnvAttr(attribute, value);
    }
}
