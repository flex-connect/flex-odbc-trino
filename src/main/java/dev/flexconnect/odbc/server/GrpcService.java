package dev.flexconnect.odbc.server;

import dev.flexconnect.odbc.proto.CancelResponse;
import dev.flexconnect.odbc.proto.Request;
import dev.flexconnect.odbc.proto.Response;
import dev.flexconnect.odbc.proto.SidecarGrpc;
import dev.flexconnect.odbc.server.GrpcServer.SessionRegistry;
import dev.flexconnect.odbc.server.GrpcSession.CallOutcome;
import dev.flexconnect.odbc.server.GrpcSession.CallRegistration;
import dev.flexconnect.odbc.server.GrpcSession.SessionSlot;
import dev.flexconnect.odbc.view.ResponseFactory;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Deadline;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** The generated {@code Sidecar} implementation: auth, cancel, and dispatch. */
public final class GrpcService extends SidecarGrpc.SidecarImplBase {
    /** The session slot the interceptor attaches to the current call. */
    static final Context.Key<SessionSlot> SLOT =
        Context.key("flex-sidecar-session");

    private static final String DENIED_MESSAGE =
        "Request denied by the server authorization policy";

    private final ExecutorService handlerExecutor;
    private final AuthorizationPolicy policy;
    private final String principal;
    private final AuthMethod method;
    private final ScheduledExecutorService timeoutScheduler;

    public GrpcService(
            ExecutorService handlerExecutor,
            AuthorizationPolicy policy,
            String principal,
            AuthMethod method) {
        this.handlerExecutor = handlerExecutor;
        this.policy = policy;
        this.principal = principal;
        this.method = method;
        this.timeoutScheduler = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "flex-grpc-call-timeout");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Stop the per-call timeout scheduler. */
    public void shutdown() {
        timeoutScheduler.shutdownNow();
    }

    @Override
    public void call(Request request, StreamObserver<Response> responseObserver) {
        SessionSlot slot = SLOT.get();
        if (slot == null) {
            responseObserver.onError(unavailable());
            return;
        }
        try {
            Response response = dispatch(slot, request);
            responseObserver.onNext(response);
            responseObserver.onCompleted();
        } catch (StatusRuntimeException ex) {
            responseObserver.onError(ex);
        } catch (RuntimeException ex) {
            responseObserver.onError(
                Status.INTERNAL.withDescription("sidecar handler panicked").asRuntimeException());
        }
    }

    private Response dispatch(SessionSlot slot, Request request) {
        if (slot.isClosed()) {
            throw closed();
        }
        if (request.getBodyCase() == Request.BodyCase.CANCEL) {
            return cancel(slot, request);
        }
        if (policy != null && request.getBodyCase() == Request.BodyCase.BODY_NOT_SET) {
            throw Status.INVALID_ARGUMENT
                .withDescription("the request carries no operation")
                .asRuntimeException();
        }

        long requestId = request.getRequestId();
        boolean isHello = request.getBodyCase() == Request.BodyCase.HELLO;
        ReplyShape shape = shape(request);

        String operation = governedOperation(request);
        if (operation != null && policy != null) {
            RequestContext context = buildContext(request, operation);
            Decision decision;
            try {
                decision = policy.decide(context);
            } catch (RuntimeException ex) {
                decision = Decision.deny("policy panicked");
            }
            System.err.println(AuditFormatter.formatAuditLine(decision, context));
            if (!decision.allowed()) {
                return deniedResponse(requestId, shape);
            }
        }

        CallRegistration call = slot.beginCall(requestId);
        if (call == null) {
            throw failedPrecondition("the request id is already in flight");
        }
        try (call) {
            slot.touch();
            CompletableFuture<Void> rpcCancelled = new CompletableFuture<>();
            Context context = Context.current();
            Context.CancellationListener listener = cancelled -> {
                if (cancelled.isCancelled()) {
                    // Trip the handler's token so the backend cancels its
                    // in-flight work and releases the data slot.
                    slot.cancel(requestId);
                    rpcCancelled.complete(null);
                }
            };
            context.addListener(listener, Runnable::run);
            AtomicBoolean timedOut = new AtomicBoolean();
            ScheduledFuture<?> timeoutTask =
                scheduleTimeout(slot, requestId, context, timedOut);
            CompletableFuture<CallOutcome> handler =
                CompletableFuture.supplyAsync(
                    () -> slot.runCall(request, call.token()), handlerExecutor);
            try {
                CompletableFuture.anyOf(handler, call.cancelled(), rpcCancelled).join();
            } catch (CompletionException ex) {
                throw new StatusRuntimeException(
                    Status.INTERNAL.withDescription("sidecar handler panicked"));
            } finally {
                context.removeListener(listener);
                if (timeoutTask != null) {
                    timeoutTask.cancel(false);
                }
            }
            slot.touch();

            if (timedOut.get()) {
                return timeoutResponse(requestId, shape);
            }
            if (call.cancelled().isDone()) {
                return cancelledResponse(requestId, shape);
            }
            if (!handler.isDone()) {
                throw new StatusRuntimeException(
                    Status.CANCELLED.withDescription("the call was cancelled"));
            }

            CallOutcome outcome = handler.join();
            switch (outcome.kind()) {
                case REPLY:
                    Response response = outcome.reply().response();
                    if (isHello && response.hasHello()) {
                        response = response.toBuilder()
                            .setHello(response.getHello().toBuilder()
                                .setSupportsCancel(true))
                            .build();
                    }
                    return response;
                case CLOSED:
                    throw closed();
                default:
                    throw new StatusRuntimeException(
                        Status.INTERNAL.withDescription("sidecar handler panicked"));
            }
        }
    }

    /**
     * Schedule the per-call timeout from the gRPC deadline (the host's ODBC
     * attribute deadline). On expiry the handler's token is tripped and the
     * reply is {@code HYT00} in-envelope.
     */
    private ScheduledFuture<?> scheduleTimeout(
            SessionSlot slot, long requestId, Context context, AtomicBoolean timedOut) {
        Deadline deadline = context.getDeadline();
        if (deadline == null) {
            return null;
        }
        long remainingNanos = deadline.timeRemaining(TimeUnit.NANOSECONDS);
        if (remainingNanos <= 0) {
            timedOut.set(true);
            slot.cancel(requestId);
            return null;
        }
        return timeoutScheduler.schedule(() -> {
            timedOut.set(true);
            slot.cancel(requestId);
        }, remainingNanos, TimeUnit.NANOSECONDS);
    }

    private static Response cancel(SessionSlot slot, Request request) {
        long target = request.getCancel().getTargetRequestId();
        boolean cancelled = slot.cancel(target);
        CancelResponse body = CancelResponse.newBuilder()
            .setTargetRequestId(target)
            .setAccepted(true)
            .setSuccess(cancelled)
            .setSqlState(cancelled ? "" : "HY008")
            .setErrorMessage(cancelled
                ? ""
                : "the operation completed before the cancel arrived")
            .build();
        return Response.newBuilder()
            .setProtocolVersion(ResponseFactory.PROTOCOL_VERSION)
            .setRequestId(request.getRequestId())
            .setCancel(body)
            .build();
    }

    private static Response cancelledResponse(long requestId, ReplyShape shape) {
        switch (shape) {
            case GET_INFO:
                return ResponseFactory.getInfo(
                    requestId,
                    ResponseFactory.infoFailure("HY008", "the operation was cancelled"));
            case DESCRIBE_PARAM:
                return ResponseFactory.describeParam(
                    requestId,
                    ResponseFactory.describeParamFailure(
                        "HY008", "the operation was cancelled"));
            case ATTRIBUTE:
                return ResponseFactory.attribute(
                    requestId,
                    ResponseFactory.attributeFailure(
                        "HY008", "the operation was cancelled"));
            case REFRESH_AUTH:
                return ResponseFactory.refreshAuth(
                    requestId,
                    ResponseFactory.refreshAuthFailure(
                        "HY008", "the operation was cancelled"));
            case ENUMERATE:
                return ResponseFactory.enumerate(
                    requestId,
                    ResponseFactory.enumerateFailure(
                        "HY008", "the operation was cancelled"));
            default:
                return ResponseFactory.response(
                    requestId,
                    ResponseFactory.failure("HY008", "the operation was cancelled"));
        }
    }

    private static Response timeoutResponse(long requestId, ReplyShape shape) {
        switch (shape) {
            case GET_INFO:
                return ResponseFactory.getInfo(
                    requestId,
                    ResponseFactory.infoFailure("HYT00", "the operation timed out"));
            case DESCRIBE_PARAM:
                return ResponseFactory.describeParam(
                    requestId,
                    ResponseFactory.describeParamFailure(
                        "HYT00", "the operation timed out"));
            case ATTRIBUTE:
                return ResponseFactory.attribute(
                    requestId,
                    ResponseFactory.attributeFailure(
                        "HYT00", "the operation timed out"));
            case REFRESH_AUTH:
                return ResponseFactory.refreshAuth(
                    requestId,
                    ResponseFactory.refreshAuthFailure(
                        "HYT00", "the operation timed out"));
            case ENUMERATE:
                return ResponseFactory.enumerate(
                    requestId,
                    ResponseFactory.enumerateFailure(
                        "HYT00", "the operation timed out"));
            default:
                return ResponseFactory.response(
                    requestId,
                    ResponseFactory.failure("HYT00", "the operation timed out"));
        }
    }

    private static Response deniedResponse(long requestId, ReplyShape shape) {
        switch (shape) {
            case GET_INFO:
                return ResponseFactory.getInfo(
                    requestId,
                    ResponseFactory.infoFailure("42000", DENIED_MESSAGE));
            case DESCRIBE_PARAM:
                return ResponseFactory.describeParam(
                    requestId,
                    ResponseFactory.describeParamFailure("42000", DENIED_MESSAGE));
            case ATTRIBUTE:
                return ResponseFactory.attribute(
                    requestId,
                    ResponseFactory.attributeFailure("42000", DENIED_MESSAGE));
            case REFRESH_AUTH:
                return ResponseFactory.refreshAuth(
                    requestId,
                    ResponseFactory.refreshAuthFailure("42000", DENIED_MESSAGE));
            case ENUMERATE:
                return ResponseFactory.enumerate(
                    requestId,
                    ResponseFactory.enumerateFailure("42000", DENIED_MESSAGE));
            default:
                return ResponseFactory.response(
                    requestId,
                    ResponseFactory.failure("42000", DENIED_MESSAGE));
        }
    }

    /** The frozen entry name when the request is governed. */
    private static String governedOperation(Request request) {
        return switch (request.getBodyCase()) {
            case CONNECT -> "connect";
            case PREPARE -> "prepare";
            case EXECUTE -> "execute";
            case EXEC_DIRECT -> "exec_direct";
            case FETCH -> "fetch";
            case GET_INFO -> "get_info";
            case GET_TYPE_INFO -> "get_type_info";
            case GET_TABLES -> "get_tables";
            case GET_COLUMNS -> "get_columns";
            case GET_PRIMARY_KEYS -> "get_primary_keys";
            case GET_FOREIGN_KEYS -> "get_foreign_keys";
            case GET_STATISTICS -> "get_statistics";
            case GET_PROCEDURES -> "get_procedures";
            case GET_PROCEDURE_COLUMNS -> "get_procedure_columns";
            case GET_TABLE_PRIVILEGES -> "get_table_privileges";
            case GET_COLUMN_PRIVILEGES -> "get_column_privileges";
            case GET_SPECIAL_COLUMNS -> "get_special_columns";
            case DESCRIBE_PARAM -> "describe_param";
            case SET_ATTRIBUTE -> "set_attribute";
            case GET_ATTRIBUTE -> "get_attribute";
            case REFRESH_AUTH -> "refresh_auth";
            case SET_POS -> "set_pos";
            case MORE_RESULTS -> "more_results";
            case ENUMERATE -> "enumerate";
            case HELLO -> null;
            case ALLOC_ENV -> null;
            case FREE_ENV -> null;
            case SET_ENV_ATTR -> null;
            case ALLOC_CONNECT -> null;
            case DISCONNECT -> null;
            case FREE_CONNECT -> null;
            case FREE_STMT -> null;
            case FREE_CURSOR -> null;
            case AUTH_CONFIG -> null;
            case CANCEL -> null;
            case BODY_NOT_SET -> null;
        };
    }

    private RequestContext buildContext(Request request, String operation) {
        Long connectionId = null;
        Long statementId = null;
        String connectionString = null;
        switch (request.getBodyCase()) {
            case CONNECT:
                connectionId = id(request.getConnect().getConnectionId());
                connectionString = request.getConnect().getConnectionString();
                break;
            case PREPARE:
                connectionId = id(request.getPrepare().getConnectionId());
                statementId = id(request.getPrepare().getStatementId());
                break;
            case EXECUTE:
                connectionId = id(request.getExecute().getConnectionId());
                statementId = id(request.getExecute().getStatementId());
                break;
            case EXEC_DIRECT:
                connectionId = id(request.getExecDirect().getConnectionId());
                statementId = id(request.getExecDirect().getStatementId());
                break;
            case FETCH:
                connectionId = id(request.getFetch().getConnectionId());
                statementId = id(request.getFetch().getStatementId());
                break;
            case SET_POS:
                connectionId = id(request.getSetPos().getConnectionId());
                statementId = id(request.getSetPos().getStatementId());
                break;
            case GET_INFO:
                connectionId = id(request.getGetInfo().getConnectionId());
                break;
            case GET_TYPE_INFO:
                connectionId = id(request.getGetTypeInfo().getConnectionId());
                statementId = id(request.getGetTypeInfo().getStatementId());
                break;
            case GET_TABLES:
                connectionId = id(request.getGetTables().getConnectionId());
                statementId = id(request.getGetTables().getStatementId());
                break;
            case GET_COLUMNS:
                connectionId = id(request.getGetColumns().getConnectionId());
                statementId = id(request.getGetColumns().getStatementId());
                break;
            case GET_PRIMARY_KEYS:
                connectionId = id(request.getGetPrimaryKeys().getConnectionId());
                statementId = id(request.getGetPrimaryKeys().getStatementId());
                break;
            case GET_FOREIGN_KEYS:
                connectionId = id(request.getGetForeignKeys().getConnectionId());
                statementId = id(request.getGetForeignKeys().getStatementId());
                break;
            case GET_STATISTICS:
                connectionId = id(request.getGetStatistics().getConnectionId());
                statementId = id(request.getGetStatistics().getStatementId());
                break;
            case GET_PROCEDURES:
                connectionId = id(request.getGetProcedures().getConnectionId());
                statementId = id(request.getGetProcedures().getStatementId());
                break;
            case GET_PROCEDURE_COLUMNS:
                connectionId = id(request.getGetProcedureColumns().getConnectionId());
                statementId = id(request.getGetProcedureColumns().getStatementId());
                break;
            case GET_TABLE_PRIVILEGES:
                connectionId = id(request.getGetTablePrivileges().getConnectionId());
                statementId = id(request.getGetTablePrivileges().getStatementId());
                break;
            case GET_COLUMN_PRIVILEGES:
                connectionId = id(request.getGetColumnPrivileges().getConnectionId());
                statementId = id(request.getGetColumnPrivileges().getStatementId());
                break;
            case GET_SPECIAL_COLUMNS:
                connectionId = id(request.getGetSpecialColumns().getConnectionId());
                statementId = id(request.getGetSpecialColumns().getStatementId());
                break;
            case DESCRIBE_PARAM:
                connectionId = id(request.getDescribeParam().getConnectionId());
                statementId = id(request.getDescribeParam().getStatementId());
                break;
            case SET_ATTRIBUTE:
                connectionId = id(request.getSetAttribute().getConnectionId());
                statementId = id(request.getSetAttribute().getStatementId());
                break;
            case GET_ATTRIBUTE:
                connectionId = id(request.getGetAttribute().getConnectionId());
                statementId = id(request.getGetAttribute().getStatementId());
                break;
            case REFRESH_AUTH:
                connectionId = id(request.getRefreshAuth().getConnectionId());
                break;
            case MORE_RESULTS:
                connectionId = id(request.getMoreResults().getConnectionId());
                statementId = id(request.getMoreResults().getStatementId());
                break;
            case ENUMERATE:
                connectionId = id(request.getEnumerate().getConnectionId());
                break;
            default:
                break;
        }
        return new RequestContext(
            method, principal, operation, connectionId, statementId, connectionString);
    }

    private static Long id(long value) {
        return value == 0 ? null : value;
    }

    private static ReplyShape shape(Request request) {
        switch (request.getBodyCase()) {
            case GET_INFO:
                return ReplyShape.GET_INFO;
            case DESCRIBE_PARAM:
                return ReplyShape.DESCRIBE_PARAM;
            case SET_ATTRIBUTE:
            case GET_ATTRIBUTE:
                return ReplyShape.ATTRIBUTE;
            case REFRESH_AUTH:
                return ReplyShape.REFRESH_AUTH;
            case ENUMERATE:
                return ReplyShape.ENUMERATE;
            default:
                return ReplyShape.OPERATION;
        }
    }

    private static StatusRuntimeException closed() {
        return failedPrecondition("the sidecar session is closed");
    }

    /** The session is gone from the registry (idle-closed), so the host reopens. */
    private static StatusRuntimeException unavailable() {
        return Status.UNAVAILABLE
            .withDescription("the sidecar session is closed")
            .asRuntimeException();
    }

    private static StatusRuntimeException failedPrecondition(String message) {
        return Status.FAILED_PRECONDITION.withDescription(message).asRuntimeException();
    }

    private enum ReplyShape {
        OPERATION,
        GET_INFO,
        DESCRIBE_PARAM,
        ATTRIBUTE,
        REFRESH_AUTH,
        ENUMERATE,
    }

    /** Authenticates and attaches the channel's session before dispatch. */
    public static final class SidecarInterceptor implements ServerInterceptor {
        private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

        private final GrpcConfig.AuthToken token;
        private final SessionRegistry registry;

        public SidecarInterceptor(GrpcConfig.AuthToken token, SessionRegistry registry) {
            this.token = token;
            this.registry = registry;
        }

        @Override
        public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
                ServerCall<ReqT, RespT> call,
                Metadata headers,
                ServerCallHandler<ReqT, RespT> next) {
            if (token != null && !authorized(headers)) {
                call.close(Status.UNAUTHENTICATED.withDescription(
                    "missing or invalid authorization token"), new Metadata());
                return new ServerCall.Listener<ReqT>() {
                };
            }
            String id = call.getAttributes().get(GrpcServer.SESSION_ID);
            SessionSlot slot = id == null ? null : registry.get(id);
            if (slot == null) {
                call.close(Status.UNAVAILABLE.withDescription(
                    "the sidecar session is closed"), new Metadata());
                return new ServerCall.Listener<ReqT>() {
                };
            }
            Context context = Context.current().withValue(SLOT, slot);
            return Contexts.interceptCall(context, call, headers, next);
        }

        private boolean authorized(Metadata headers) {
            Iterable<String> values = headers.getAll(AUTHORIZATION);
            if (values == null) {
                return false;
            }
            for (String value : values) {
                if (token.authorizes(value)) {
                    return true;
                }
            }
            return false;
        }
    }
}
