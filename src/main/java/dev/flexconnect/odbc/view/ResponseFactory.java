package dev.flexconnect.odbc.view;

import dev.flexconnect.odbc.proto.AttributeResponse;
import dev.flexconnect.odbc.proto.AuthConfigResponse;
import dev.flexconnect.odbc.proto.AuthMethod;
import dev.flexconnect.odbc.proto.CancelResponse;
import dev.flexconnect.odbc.proto.DescribeParamResponse;
import dev.flexconnect.odbc.proto.Diagnostic;
import dev.flexconnect.odbc.proto.EnumerateResponse;
import dev.flexconnect.odbc.proto.ParameterMetadata;
import dev.flexconnect.odbc.proto.GetInfoResponse;
import dev.flexconnect.odbc.proto.HelloResponse;
import dev.flexconnect.odbc.proto.OperationResponse;
import dev.flexconnect.odbc.proto.OperationStatus;
import dev.flexconnect.odbc.proto.Page;
import dev.flexconnect.odbc.proto.RefreshAuthResponse;
import dev.flexconnect.odbc.proto.Response;
import dev.flexconnect.odbc.proto.Result;
import java.util.List;

/** Builds operation responses and response envelopes. */
public final class ResponseFactory {
    public static final int PROTOCOL_VERSION = 1;

    private ResponseFactory() {
    }

    public static OperationResponse success(long connectionId) {
        return OperationResponse.newBuilder()
            .setSuccess(true)
            .setConnectionId(connectionId)
            .setStatus(OperationStatus.OPERATION_STATUS_SUCCESS)
            .build();
    }

    public static OperationResponse success(long connectionId, Result result, Page page) {
        return OperationResponse.newBuilder()
            .setSuccess(true)
            .setConnectionId(connectionId)
            .setResult(result)
            .setPage(page)
            .setStatus(OperationStatus.OPERATION_STATUS_SUCCESS)
            .build();
    }

    public static OperationResponse successWithResult(long connectionId, Result result) {
        return OperationResponse.newBuilder()
            .setSuccess(true)
            .setConnectionId(connectionId)
            .setResult(result)
            .setStatus(OperationStatus.OPERATION_STATUS_SUCCESS)
            .build();
    }

    public static OperationResponse successWithPage(long connectionId, Page page) {
        return OperationResponse.newBuilder()
            .setSuccess(true)
            .setConnectionId(connectionId)
            .setPage(page)
            .setStatus(OperationStatus.OPERATION_STATUS_SUCCESS)
            .build();
    }

    /** A searched DML success that reports its affected-row count. */
    public static OperationResponse successWithAffectedRows(long connectionId, long affectedRows) {
        return OperationResponse.newBuilder()
            .setSuccess(true)
            .setConnectionId(connectionId)
            .setStatus(OperationStatus.OPERATION_STATUS_SUCCESS)
            .setAffectedRows(affectedRows)
            .build();
    }

    /**
     * A searched DML success whose affected-row count the backend suppressed
     * (for example under {@code SET NOCOUNT ON}): the count is unavailable.
     */
    public static OperationResponse successWithUnavailableAffectedRows(long connectionId) {
        return OperationResponse.newBuilder()
            .setSuccess(true)
            .setConnectionId(connectionId)
            .setStatus(OperationStatus.OPERATION_STATUS_SUCCESS)
            .setAffectedRowsUnavailable(true)
            .build();
    }

    /** A searched DML that matched no rows: no diagnostic, no payload. */
    public static OperationResponse noData(long connectionId) {
        return OperationResponse.newBuilder()
            .setSuccess(false)
            .setConnectionId(connectionId)
            .setStatus(OperationStatus.OPERATION_STATUS_NO_DATA)
            .build();
    }

    public static OperationResponse failure(String sqlState, String message) {
        return OperationResponse.newBuilder()
            .setSuccess(false)
            .setSqlState(sqlState)
            .setErrorMessage(message)
            .setStatus(OperationStatus.OPERATION_STATUS_ERROR)
            .build();
    }

    /**
     * A failure that carries one full diagnostic record, so a native error,
     * row, and column cross the reply instead of only the legacy pair.
     */
    public static OperationResponse failureWithRecord(
            String sqlState,
            String message,
            int nativeError,
            long rowNumber,
            int columnNumber,
            String classOrigin) {
        return failure(sqlState, message).toBuilder()
            .addDiagnostics(Diagnostic.newBuilder()
                .setSqlState(sqlState)
                .setNativeError(nativeError)
                .setMessage(message)
                .setRowNumber(rowNumber)
                .setColumnNumber(columnNumber)
                .setClassOrigin(classOrigin))
            .build();
    }

    /** The reply to an operation a statement cancel interrupted. */
    public static OperationResponse cancelled() {
        return failure("HY008", "the operation was cancelled");
    }

    public static Response response(long requestId, OperationResponse operation) {
        return Response.newBuilder()
            .setProtocolVersion(PROTOCOL_VERSION)
            .setRequestId(requestId)
            .setOperation(operation)
            .build();
    }

    /** The inherited java-sample capability set (used by the H2 reference backend). */
    public static HelloResponse sampleHello(String implementation) {
        return HelloResponse.newBuilder()
            .setVersion(PROTOCOL_VERSION)
            .setImplementation(implementation)
            .setSupportsCancel(true)
            .setSupportsAuthMaterial(true)
            .setSupportsAuthConfig(true)
            .setSupportsStaticCursor(true)
            .setSupportsBookmarks(true)
            .setSupportsSetPos(true)
            // The sample backend returns deterministic output-parameter records.
            .setSupportsOutputParameters(true)
            // The backend holds and replaces one access token per connection.
            .setSupportsAuthRefresh(true)
            // The sample backend acknowledges the integrated marker; it does
            // not run real SSPI (ADR 0011 decision 2).
            .setSupportsIntegratedAuth(true)
            // The sample backend acknowledges the certificate marker; it
            // loads no real store, file, or TLS client certificate.
            .setSupportsCertificateAuth(true)
            // H2 exposes real schemas, so this starter answers the setup
            // enumeration probe for SCHEMAS (ADR 0019); DATABASES is the
            // frozen per-scope refusal.
            .setSupportsEnumeration(true)
            // Decimal values travel in the 128-bit unscaled_be wire form.
            .setSupportsWideDecimal(true)
            // The sample does not advertise SQLGetInfo capability values
            // (ADR 0028 Slice 2 adopts).
            .setSupportsGetInfoAdvertisement(false)
            .build();
    }

    public static Response hello(long requestId, String implementation) {
        return hello(requestId, sampleHello(implementation));
    }

    public static Response hello(long requestId, HelloResponse hello) {
        return Response.newBuilder()
            .setProtocolVersion(PROTOCOL_VERSION)
            .setRequestId(requestId)
            .setHello(hello)
            .build();
    }

    /** A successful access-token replacement. */
    public static RefreshAuthResponse refreshAuthSuccess() {
        return RefreshAuthResponse.newBuilder()
            .setSuccess(true)
            .build();
    }

    /**
     * A refused access-token replacement: {@code 08003} for a connection that
     * is not open, {@code HY000} for malformed material.
     */
    public static RefreshAuthResponse refreshAuthFailure(String sqlState, String message) {
        return RefreshAuthResponse.newBuilder()
            .setSuccess(false)
            .setSqlState(sqlState)
            .setErrorMessage(message)
            .build();
    }

    public static Response refreshAuth(long requestId, RefreshAuthResponse reply) {
        return Response.newBuilder()
            .setProtocolVersion(PROTOCOL_VERSION)
            .setRequestId(requestId)
            .setRefreshAuth(reply)
            .build();
    }

    /**
     * The sample's auth configuration: anonymous, Basic, integrated, and
     * certificate.
     */
    public static AuthConfigResponse authConfig() {
        return AuthConfigResponse.newBuilder()
            .setSuccess(true)
            .setRequired(AuthMethod.AUTH_METHOD_UNSPECIFIED)
            .addMethods(AuthMethod.AUTH_METHOD_ANONYMOUS)
            .addMethods(AuthMethod.AUTH_METHOD_BASIC)
            .addMethods(AuthMethod.AUTH_METHOD_INTEGRATED)
            .addMethods(AuthMethod.AUTH_METHOD_CERTIFICATE)
            .build();
    }

    public static Response authConfig(long requestId) {
        return authConfig(requestId, authConfig());
    }

    public static Response authConfig(long requestId, AuthConfigResponse config) {
        return Response.newBuilder()
            .setProtocolVersion(PROTOCOL_VERSION)
            .setRequestId(requestId)
            .setAuthConfig(config)
            .build();
    }

    public static GetInfoResponse infoText(String text) {
        return GetInfoResponse.newBuilder()
            .setSuccess(true)
            .setText(text)
            .build();
    }

    public static GetInfoResponse infoNumber(long number) {
        return GetInfoResponse.newBuilder()
            .setSuccess(true)
            .setNumber(number)
            .build();
    }

    public static GetInfoResponse infoFailure(String sqlState, String message) {
        return GetInfoResponse.newBuilder()
            .setSuccess(false)
            .setSqlState(sqlState)
            .setErrorMessage(message)
            .build();
    }

    public static Response getInfo(long requestId, GetInfoResponse info) {
        return Response.newBuilder()
            .setProtocolVersion(PROTOCOL_VERSION)
            .setRequestId(requestId)
            .setGetInfo(info)
            .build();
    }

    /** A per-scope enumeration refusal: the scope is not offered (W4). */
    public static EnumerateResponse enumerateUnsupported() {
        return EnumerateResponse.newBuilder()
            .setSupported(false)
            .setSuccess(false)
            .build();
    }

    /** A successful enumeration reply bounded by the caller's ordering and cap. */
    public static EnumerateResponse enumerateSuccess(
            List<String> names, boolean truncated) {
        return EnumerateResponse.newBuilder()
            .setSupported(true)
            .setSuccess(true)
            .setTruncated(truncated)
            .addAllNames(names)
            .build();
    }

    /** A scope the backend offers but could not enumerate (W5). */
    public static EnumerateResponse enumerateFailure(String sqlState, String message) {
        return EnumerateResponse.newBuilder()
            .setSupported(true)
            .setSuccess(false)
            .setSqlState(sqlState)
            .setErrorMessage(message)
            .build();
    }

    public static Response enumerate(long requestId, EnumerateResponse reply) {
        return Response.newBuilder()
            .setProtocolVersion(PROTOCOL_VERSION)
            .setRequestId(requestId)
            .setEnumerate(reply)
            .build();
    }

    /**
     * A failed {@code describe_param} reply: no prepared statement (HY010), an
     * out-of-range parameter (07009), or a backend that cannot describe
     * parameters (HYC00).
     */
    public static DescribeParamResponse describeParamFailure(String sqlState, String message) {
        return DescribeParamResponse.newBuilder()
            .setSuccess(false)
            .setSqlState(sqlState)
            .setErrorMessage(message)
            .build();
    }

    /** A successful {@code describe_param} reply for one marker. */
    public static DescribeParamResponse describeParamMetadata(
            int dataType, long columnSize, int decimalDigits, int nullable) {
        return DescribeParamResponse.newBuilder()
            .setSuccess(true)
            .setParameter(ParameterMetadata.newBuilder()
                .setDataType(dataType)
                .setColumnSize(columnSize)
                .setDecimalDigits(decimalDigits)
                .setNullable(nullable))
            .build();
    }

    public static Response describeParam(long requestId, DescribeParamResponse parameter) {
        return Response.newBuilder()
            .setProtocolVersion(PROTOCOL_VERSION)
            .setRequestId(requestId)
            .setDescribeParam(parameter)
            .build();
    }

    /** A successful {@code attribute} reply, carrying a get value when present. */
    public static AttributeResponse attributeSuccess(Long value) {
        AttributeResponse.Builder reply = AttributeResponse.newBuilder()
            .setSuccess(true)
            .setStatus(OperationStatus.OPERATION_STATUS_SUCCESS);
        if (value != null) {
            reply.setInteger(value);
        }
        return reply.build();
    }

    /** A successful {@code attribute} reply carrying a character value. */
    public static AttributeResponse attributeTextSuccess(String text) {
        return AttributeResponse.newBuilder()
            .setSuccess(true)
            .setStatus(OperationStatus.OPERATION_STATUS_SUCCESS)
            .setText(text)
            .build();
    }

    /** An {@code attribute} reply reporting that the attribute holds no value. */
    public static AttributeResponse attributeNoData() {
        return AttributeResponse.newBuilder()
            .setSuccess(false)
            .setStatus(OperationStatus.OPERATION_STATUS_NO_DATA)
            .build();
    }

    /** A successful {@code attribute} reply that substituted a value (01S02). */
    public static AttributeResponse attributeWarning(long value) {
        return AttributeResponse.newBuilder()
            .setSuccess(true)
            .setSqlState("01S02")
            .setErrorMessage("Option value changed: the keyset size is substituted with 0")
            .setStatus(OperationStatus.OPERATION_STATUS_SUCCESS_WITH_INFO)
            .setInteger(value)
            .build();
    }

    /** A failed {@code attribute} reply. */
    public static AttributeResponse attributeFailure(String sqlState, String message) {
        return AttributeResponse.newBuilder()
            .setSuccess(false)
            .setSqlState(sqlState)
            .setErrorMessage(message)
            .setStatus(OperationStatus.OPERATION_STATUS_ERROR)
            .build();
    }

    public static Response attribute(long requestId, AttributeResponse reply) {
        return Response.newBuilder()
            .setProtocolVersion(PROTOCOL_VERSION)
            .setRequestId(requestId)
            .setAttribute(reply)
            .build();
    }

    /**
     * A refusal for a {@code CancelRequest} that arrived despite the handshake
     * advertising no support (no worker exists in this sample).
     */
    public static Response cancelRefusal(long requestId, long targetRequestId) {
        return Response.newBuilder()
            .setProtocolVersion(PROTOCOL_VERSION)
            .setRequestId(requestId)
            .setCancel(CancelResponse.newBuilder()
                .setTargetRequestId(targetRequestId)
                .setAccepted(false)
                .setSuccess(false)
                .setSqlState("HYC00")
                .setErrorMessage("the sidecar does not support cancellation"))
            .build();
    }
}
