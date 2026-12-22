package dev.flexconnect.odbc.controller;

import dev.flexconnect.odbc.backend.SidecarBackend;
import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.AuthMaterial;
import dev.flexconnect.odbc.proto.EnumerateResponse;
import dev.flexconnect.odbc.proto.EnumerateScope;
import dev.flexconnect.odbc.proto.GetInfoResponse;
import dev.flexconnect.odbc.proto.OAuth2Auth;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.RefreshAuthResponse;

/** Connection-level operations. */
public final class ConnectionHandler {
    private ConnectionHandler() {
    }

    public static OperationResponse allocConnect(SidecarBackend backend) {
        return backend.allocConnect();
    }

    public static OperationResponse connect(
            SidecarBackend backend,
            long connectionId,
            String connectionString,
            AuthMaterial auth) {
        return backend.connect(connectionId, connectionString, auth);
    }

    public static OperationResponse disconnect(SidecarBackend backend, long connectionId) {
        return backend.disconnect(connectionId);
    }

    public static OperationResponse freeConnect(SidecarBackend backend, long connectionId) {
        return backend.freeConnect(connectionId);
    }

    public static RefreshAuthResponse refreshAuth(
            SidecarBackend backend, long connectionId, OAuth2Auth auth) {
        return backend.refreshAuth(connectionId, auth);
    }

    public static GetInfoResponse getInfo(
            SidecarBackend backend, long connectionId, int infoType) {
        return backend.getInfo(connectionId, infoType);
    }

    public static EnumerateResponse enumerate(
            SidecarBackend backend, long connectionId, EnumerateScope scope, int maxItems) {
        return backend.enumerate(connectionId, scope, maxItems);
    }

    public static AttributeResponse setAttribute(
            SidecarBackend backend, long connectionId, int attribute, Long integer, String text) {
        return backend.setConnectionAttribute(connectionId, attribute, integer, text);
    }

    public static AttributeResponse getAttribute(
            SidecarBackend backend, long connectionId, int attribute) {
        return backend.getConnectionAttribute(connectionId, attribute);
    }
}
