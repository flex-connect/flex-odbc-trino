package dev.flexconnect.odbc.server;

import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.proto.Request;
import dev.flexconnect.odbc.proto.Response;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/** The application session surface and the per-channel session state. */
public final class GrpcSession {
    private GrpcSession() {
    }

    /** The reply to one routed envelope. {@code close} marks a routed free_env. */
    public record SessionReply(Response response, boolean close) {
    }

    /** The application's per-channel state. */
    public interface SessionHandler {
        /**
         * Route one envelope. Must echo the request id. {@code cancel} is the
         * per-call token a cancel trips while this call is in flight.
         */
        SessionReply call(Request request, CancelToken cancel);

        /**
         * Connections under this session that are currently connected. The idle
         * watcher treats a nonzero count as activity. The default reports none.
         */
        default int connectedCount() {
            return 0;
        }

        /** Channel closed, idle-closed, or after a close reply. Runs once. */
        default void close() {
        }
    }

    /** Creates one application session per accepted channel. */
    public interface SessionFactory {
        /** The error is logged to stderr and rejects the connection. */
        SessionHandler create();
    }

    /** The result of one blocking handler call. */
    public static final class CallOutcome {
        public enum Kind {
            REPLY,
            CLOSED,
            PANICKED,
        }

        private final Kind kind;
        private final SessionReply reply;

        private CallOutcome(Kind kind, SessionReply reply) {
            this.kind = kind;
            this.reply = reply;
        }

        public static CallOutcome reply(SessionReply reply) {
            return new CallOutcome(Kind.REPLY, reply);
        }

        public static CallOutcome closed() {
            return new CallOutcome(Kind.CLOSED, null);
        }

        public static CallOutcome panicked() {
            return new CallOutcome(Kind.PANICKED, null);
        }

        public Kind kind() {
            return kind;
        }

        public SessionReply reply() {
            return reply;
        }
    }

    /** One in-flight call's side-channel state. */
    private record InFlightCall(CompletableFuture<Void> signal, AtomicBoolean cancelled) {
    }

    /**
     * State shared by the service, the handler, and the connection cleanup.
     * Handler calls are serialized; cancel is out of band.
     */
    public static final class SessionSlot {
        private final ReentrantLock gate = new ReentrantLock();
        private final Object stateLock = new Object();
        private final ConcurrentHashMap<Long, InFlightCall> inFlight =
            new ConcurrentHashMap<>();
        private final AtomicBoolean closed = new AtomicBoolean();
        private SessionHandler handler;
        private volatile long lastActivityNanos = System.nanoTime();
        private volatile int connected;

        public SessionSlot(SessionHandler handler) {
            this.handler = handler;
        }

        public boolean isClosed() {
            return closed.get();
        }

        public int inFlightCount() {
            return inFlight.size();
        }

        /**
         * The handler's connected-connection count as of the last completed
         * call.
         */
        public int connectedCount() {
            return connected;
        }

        public long timeSinceActivityMillis() {
            return (System.nanoTime() - lastActivityNanos) / 1_000_000L;
        }

        public void touch() {
            lastActivityNanos = System.nanoTime();
        }

        /**
         * Register an in-flight request id, its cancellation signal, and the
         * token the handler observes. A duplicate in-flight id is rejected
         * instead of overwriting.
         */
        public CallRegistration beginCall(long requestId) {
            AtomicBoolean cancelled = new AtomicBoolean();
            InFlightCall call = new InFlightCall(new CompletableFuture<>(), cancelled);
            if (inFlight.putIfAbsent(requestId, call) != null) {
                return null;
            }
            return new CallRegistration(this, requestId, call);
        }

        /** Signal an in-flight target; true when it was still in flight. */
        public boolean cancel(long targetRequestId) {
            InFlightCall call = inFlight.remove(targetRequestId);
            if (call == null) {
                return false;
            }
            call.cancelled().set(true);
            call.signal().complete(null);
            return true;
        }

        /**
         * Run one handler call. A handler exception is contained and leaves
         * the session usable.
         */
        public CallOutcome runCall(Request request, CancelToken cancel) {
            if (isClosed()) {
                return CallOutcome.closed();
            }
            gate.lock();
            try {
                if (isClosed()) {
                    return CallOutcome.closed();
                }
                SessionHandler session;
                synchronized (stateLock) {
                    session = handler;
                }
                if (session == null) {
                    return CallOutcome.closed();
                }
                SessionReply reply;
                try {
                    reply = session.call(request, cancel);
                } catch (RuntimeException | Error ex) {
                    System.err.println("flex-odbc-trino-sidecar: sidecar handler panicked");
                    return CallOutcome.panicked();
                }
                connected = session.connectedCount();
                if (reply.close()) {
                    closeLocked();
                }
                return CallOutcome.reply(reply);
            } finally {
                gate.unlock();
            }
        }

        /**
         * Run the session cleanup exactly once, whichever trigger arrives
         * first: a close reply, the channel ending, an idle close, or shutdown.
         */
        public void closeOnce() {
            if (isClosed()) {
                return;
            }
            gate.lock();
            try {
                closeLocked();
            } finally {
                gate.unlock();
            }
        }

        void removeInFlight(long requestId) {
            inFlight.remove(requestId);
        }

        private void closeLocked() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            SessionHandler session;
            synchronized (stateLock) {
                session = handler;
                handler = null;
            }
            if (session != null) {
                session.close();
            }
        }
    }

    /** Removes a call's in-flight entry when closed. */
    public static final class CallRegistration implements AutoCloseable {
        private final SessionSlot slot;
        private final long requestId;
        private final InFlightCall call;

        CallRegistration(SessionSlot slot, long requestId, InFlightCall call) {
            this.slot = slot;
            this.requestId = requestId;
            this.call = call;
        }

        /** Completes when a cancel call targets this request id. */
        public CompletableFuture<Void> cancelled() {
            return call.signal();
        }

        /** Trips when a cancel call targets this request id while in flight. */
        public CancelToken token() {
            return call.cancelled()::get;
        }

        @Override
        public void close() {
            slot.removeInFlight(requestId);
        }
    }
}
