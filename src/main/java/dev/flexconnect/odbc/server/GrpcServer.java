package dev.flexconnect.odbc.server;

import dev.flexconnect.odbc.server.GrpcConfig.GrpcServerConfig;
import dev.flexconnect.odbc.server.GrpcSession.SessionFactory;
import dev.flexconnect.odbc.server.GrpcSession.SessionHandler;
import dev.flexconnect.odbc.server.GrpcSession.SessionSlot;
import io.grpc.Attributes;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.ServerTransportFilter;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContext;
import io.grpc.netty.shaded.io.netty.util.ReferenceCountUtil;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** The TLS listener, per-channel session, and shutdown. */
public final class GrpcServer {
    /** The transport attribute naming a connection's session. */
    static final Attributes.Key<String> SESSION_ID =
        Attributes.Key.create("flex-sidecar-session-id");

    private GrpcServer() {
    }

    /** The live session for each accepted channel, keyed by a per-channel id. */
    static final class SessionRegistry {
        private final ConcurrentHashMap<String, SessionSlot> sessions =
            new ConcurrentHashMap<>();

        int count() {
            return sessions.size();
        }

        void put(String id, SessionSlot slot) {
            sessions.put(id, slot);
        }

        SessionSlot remove(String id) {
            return sessions.remove(id);
        }

        SessionSlot get(String id) {
            return sessions.get(id);
        }
    }

    /** A validated configuration bound to a live TLS listener. */
    public static final class BoundServer implements AutoCloseable {
        private final Server server;
        private final SessionRegistry registry;
        private final ExecutorService handlerExecutor;
        private final ScheduledExecutorService idleWatcher;
        private final SslContext sslContext;
        private final GrpcServerConfig config;
        private final GrpcService service;

        private BoundServer(
                Server server,
                SessionRegistry registry,
                ExecutorService handlerExecutor,
                ScheduledExecutorService idleWatcher,
                SslContext sslContext,
                GrpcServerConfig config,
                GrpcService service) {
            this.server = server;
            this.registry = registry;
            this.handlerExecutor = handlerExecutor;
            this.idleWatcher = idleWatcher;
            this.sslContext = sslContext;
            this.config = config;
            this.service = service;
        }

        /** The bound address, including an ephemeral port. */
        public String localAddress() {
            String host = config.bind().getHostString();
            String printable = host.contains(":") ? "[" + host + "]" : host;
            return printable + ":" + server.getPort();
        }

        /** The bound port, including an ephemeral port. */
        public int port() {
            return server.getPort();
        }

        /** Accepted channels that are still open. */
        public int liveConnections() {
            return registry.count();
        }

        /** Wait until shutdown, then close every live session. */
        public void serve() throws InterruptedException {
            server.awaitTermination();
        }

        /** Stop the listener and wait for every live session to close. */
        public void stop() {
            server.shutdown();
            try {
                if (!server.awaitTermination(5, TimeUnit.SECONDS)) {
                    server.shutdownNow();
                    server.awaitTermination(1, TimeUnit.SECONDS);
                }
            } catch (InterruptedException ex) {
                server.shutdownNow();
                Thread.currentThread().interrupt();
            }
            handlerExecutor.shutdownNow();
            idleWatcher.shutdownNow();
            service.shutdown();
            ReferenceCountUtil.release(sslContext);
            if (config.token() != null) {
                config.token().clear();
            }
            config.tls().clear();
        }

        @Override
        public void close() {
            stop();
        }
    }

    /**
     * Validate before binding, start the TLS listener, and expose the bound
     * address and live-connection count.
     */
    public static BoundServer bind(GrpcServerConfig config, SessionFactory factory) {
        config.validate();
        SslContext sslContext = config.buildSslContext();
        SessionRegistry registry = new SessionRegistry();
        ExecutorService handlerExecutor = Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "flex-grpc-handler");
            thread.setDaemon(true);
            return thread;
        });
        ScheduledExecutorService idleWatcher =
            Executors.newSingleThreadScheduledExecutor(task -> {
                Thread thread = new Thread(task, "flex-grpc-idle-watcher");
                thread.setDaemon(true);
                return thread;
            });
        GrpcService service = new GrpcService(
            handlerExecutor,
            config.policy(),
            config.principal(),
            authMethod(config));
        try {
            NettyServerBuilder builder = NettyServerBuilder
                .forAddress(config.bind())
                .sslContext(sslContext)
                .maxInboundMessageSize(GrpcConfig.MAX_MESSAGE_SIZE)
                .addService(ServerInterceptors.intercept(
                    service,
                    new GrpcService.SidecarInterceptor(config.token(), registry)))
                .addTransportFilter(new SessionTransportFilter(
                    registry, factory, config.idleTimeoutMs(), idleWatcher));
            Server server = builder.build().start();
            return new BoundServer(
                server, registry, handlerExecutor, idleWatcher, sslContext, config, service);
        } catch (IOException ex) {
            handlerExecutor.shutdownNow();
            idleWatcher.shutdownNow();
            service.shutdown();
            ReferenceCountUtil.release(sslContext);
            throw new GrpcConfig.GrpcConfigException(
                "could not bind " + config.bind() + ": " + ex.getMessage());
        }
    }

    /** Derive the listener's authentication method from its credentials. */
    private static AuthMethod authMethod(GrpcServerConfig config) {
        boolean hasToken = config.token() != null;
        boolean hasClientCa = config.tls().clientCaPem() != null;
        if (hasToken && hasClientCa) {
            return AuthMethod.BEARER_TOKEN_AND_MUTUAL_TLS;
        }
        return hasToken ? AuthMethod.BEARER_TOKEN : AuthMethod.MUTUAL_TLS;
    }

    /** Creates one session per accepted channel and cleans it up on close. */
    private static final class SessionTransportFilter extends ServerTransportFilter {
        /** How often an idle watcher re-checks a session that is not idle. */
        private static final long IDLE_RECHECK_MILLIS = 10;

        private final SessionRegistry registry;
        private final SessionFactory factory;
        private final long idleTimeoutMs;
        private final ScheduledExecutorService idleWatcher;
        private final ConcurrentHashMap<String, ScheduledFuture<?>> idleTasks =
            new ConcurrentHashMap<>();

        private SessionTransportFilter(
                SessionRegistry registry,
                SessionFactory factory,
                long idleTimeoutMs,
                ScheduledExecutorService idleWatcher) {
            this.registry = registry;
            this.factory = factory;
            this.idleTimeoutMs = idleTimeoutMs;
            this.idleWatcher = idleWatcher;
        }

        @Override
        public Attributes transportReady(Attributes transportAttrs) {
            SessionHandler handler;
            try {
                handler = factory.create();
            } catch (RuntimeException ex) {
                System.err.println(
                    "flex-odbc-trino-sidecar: session creation failed: " + ex.getMessage());
                throw ex;
            }
            String id = UUID.randomUUID().toString();
            SessionSlot slot = new SessionSlot(handler);
            registry.put(id, slot);
            if (idleTimeoutMs > 0) {
                scheduleIdleClose(id, slot);
            }
            return transportAttrs.toBuilder().set(SESSION_ID, id).build();
        }

        @Override
        public void transportTerminated(Attributes transportAttrs) {
            if (transportAttrs == null) {
                return;
            }
            String id = transportAttrs.get(SESSION_ID);
            if (id == null) {
                return;
            }
            stopIdleWatch(id);
            SessionSlot slot = registry.remove(id);
            if (slot != null) {
                slot.closeOnce();
            }
        }

        /**
         * Close an application session once it has no call in flight, no
         * connected connection, and no activity for the idle timeout. grpc-java
         * exposes no public per-transport close, so the watcher removes the
         * session from the registry and closes it; the interceptor answers a
         * later call on the dead session with {@code UNAVAILABLE}.
         */
        private void scheduleIdleClose(String id, SessionSlot slot) {
            ScheduledFuture<?>[] future = new ScheduledFuture<?>[1];
            future[0] = idleWatcher.scheduleWithFixedDelay(() -> {
                if (slot.inFlightCount() > 0 || slot.connectedCount() > 0) {
                    return;
                }
                if (slot.timeSinceActivityMillis() < idleTimeoutMs) {
                    return;
                }
                registry.remove(id);
                slot.closeOnce();
                idleTasks.remove(id);
                if (future[0] != null) {
                    future[0].cancel(false);
                }
            }, IDLE_RECHECK_MILLIS, IDLE_RECHECK_MILLIS, TimeUnit.MILLISECONDS);
            idleTasks.put(id, future[0]);
        }

        private void stopIdleWatch(String id) {
            ScheduledFuture<?> task = idleTasks.remove(id);
            if (task != null) {
                task.cancel(false);
            }
        }
    }
}
