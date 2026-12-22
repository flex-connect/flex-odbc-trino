package dev.flexconnect.odbc.server;

import dev.flexconnect.odbc.backend.SidecarBackend;
import dev.flexconnect.odbc.backend.TrinoBackend;
import dev.flexconnect.odbc.backend.trino.TrinoSidecarConfig;
import dev.flexconnect.odbc.controller.RequestRouter;
import dev.flexconnect.odbc.controller.RoutingResult;
import dev.flexconnect.odbc.model.CancelToken;
import dev.flexconnect.odbc.proto.Request;
import dev.flexconnect.odbc.server.GrpcConfig.AuthToken;
import dev.flexconnect.odbc.server.GrpcConfig.GrpcConfigException;
import dev.flexconnect.odbc.server.GrpcConfig.GrpcServerConfig;
import dev.flexconnect.odbc.server.GrpcConfig.TlsIdentity;
import dev.flexconnect.odbc.server.GrpcSession.SessionFactory;
import dev.flexconnect.odbc.server.GrpcSession.SessionHandler;
import dev.flexconnect.odbc.server.GrpcSession.SessionReply;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/** The parsed command line and the sample server glue. */
public final class GrpcOptions {
    private static final String DEFAULT_BIND = "127.0.0.1:8443";

    private static final String USAGE =
        "usage: flex-odbc-trino-sidecar --tls-cert <PEM> --tls-key <PEM>\n"
        + "           [--bind <ADDR>] [--client-ca <PEM>] [--token-file <PATH>]\n"
        + "           [--idle-timeout-ms <N>] [--principal <NAME>] [--config <FILE>]\n"
        + "       flex-odbc-trino-sidecar --launch-material-stdin [--bind <ADDR>]\n"
        + "           [--idle-timeout-ms <N>] [--principal <NAME>] [--config <FILE>]";

    private static final Set<String> VALUE_FLAGS = Set.of(
        "--tls-cert", "--tls-key", "--client-ca", "--token-file",
        "--bind", "--idle-timeout-ms", "--principal", "--config");

    private GrpcOptions() {
    }

    /** The parsed server flags. Paths are not read here. */
    public record Options(
        InetSocketAddress bind,
        Path tlsCert,
        Path tlsKey,
        Path clientCa,
        Path tokenFile,
        long idleTimeoutMs,
        String principal,
        boolean launchMaterialStdin,
        Path config) {
    }

    /** Parse the flags. Throws {@link GrpcUsageException} on a usage error. */
    public static Options parse(String[] args) {
        InetSocketAddress bind = null;
        Path tlsCert = null;
        Path tlsKey = null;
        Path clientCa = null;
        Path tokenFile = null;
        long idleTimeoutMs = GrpcConfig.DEFAULT_IDLE_TIMEOUT_MS;
        String principal = "sidecar";
        boolean launchMaterialStdin = false;
        Path config = null;

        int index = 0;
        while (index < args.length) {
            String flag = args[index];
            if ("--launch-material-stdin".equals(flag)) {
                launchMaterialStdin = true;
                index += 1;
                continue;
            }
            if (!VALUE_FLAGS.contains(flag)) {
                throw new GrpcUsageException("unknown flag: " + flag);
            }
            if (index + 1 >= args.length) {
                throw new GrpcUsageException(flag + " requires a value");
            }
            String value = args[index + 1];
            switch (flag) {
                case "--tls-cert":
                    tlsCert = Path.of(value);
                    break;
                case "--tls-key":
                    tlsKey = Path.of(value);
                    break;
                case "--client-ca":
                    clientCa = Path.of(value);
                    break;
                case "--token-file":
                    tokenFile = Path.of(value);
                    break;
                case "--bind":
                    bind = parseBind(value);
                    break;
                case "--idle-timeout-ms":
                    try {
                        idleTimeoutMs = Long.parseLong(value);
                    } catch (NumberFormatException ex) {
                        throw new GrpcUsageException(
                            "invalid --idle-timeout-ms value: " + value);
                    }
                    if (idleTimeoutMs < 0) {
                        throw new GrpcUsageException(
                            "invalid --idle-timeout-ms value: " + value);
                    }
                    break;
                case "--principal":
                    principal = value;
                    break;
                case "--config":
                    config = Path.of(value);
                    break;
                default:
                    throw new GrpcUsageException("unknown flag: " + flag);
            }
            index += 2;
        }

        if (launchMaterialStdin) {
            String conflicting = tlsCert != null ? "--tls-cert"
                : tlsKey != null ? "--tls-key"
                : tokenFile != null ? "--token-file"
                : clientCa != null ? "--client-ca"
                : null;
            if (conflicting != null) {
                throw new GrpcUsageException(
                    "--launch-material-stdin cannot be combined with "
                    + conflicting);
            }
        } else {
            if (tlsCert == null) {
                throw new GrpcUsageException("--tls-cert is required");
            }
            if (tlsKey == null) {
                throw new GrpcUsageException("--tls-key is required");
            }
            if (clientCa == null && tokenFile == null) {
                throw new GrpcUsageException(
                    "at least one of --client-ca or --token-file is required");
            }
        }

        return new Options(
            bind == null ? parseBind(DEFAULT_BIND) : bind,
            tlsCert,
            tlsKey,
            clientCa,
            tokenFile,
            idleTimeoutMs,
            principal,
            launchMaterialStdin,
            config);
    }

    /** Serve the sample over gRPC until the process ends. */
    public static int run(String[] args, Function<Options, SessionFactory> factoryFactory) {
        LaunchMaterial material = null;
        try {
            Options options = parse(args);
            SessionFactory factory = factoryFactory.apply(options);
            byte[] certPem;
            byte[] keyPem;
            byte[] clientCaPem;
            AuthToken token;
            if (options.launchMaterialStdin()) {
                material = LaunchMaterial.read(System.in);
                certPem = material.certPem();
                keyPem = material.keyPem();
                clientCaPem = null;
                token = material.token();
            } else {
                certPem = readFile(options.tlsCert());
                keyPem = readFile(options.tlsKey());
                clientCaPem = options.clientCa() == null
                    ? null
                    : readFile(options.clientCa());
                token = options.tokenFile() == null
                    ? null
                    : AuthToken.fromFirstLine(readFile(options.tokenFile()));
            }

            GrpcServerConfig config = new GrpcServerConfig(
                options.bind(),
                new TlsIdentity(certPem, keyPem, clientCaPem),
                token,
                options.idleTimeoutMs(),
                null,
                options.principal());
            try (GrpcServer.BoundServer bound =
                    GrpcServer.bind(config, factory)) {
                System.err.println(
                    "flex-odbc-trino-sidecar: grpc listening on " + bound.localAddress());
                bound.serve();
            }
            return 0;
        } catch (GrpcUsageException ex) {
            System.err.println(ex.getMessage());
            System.err.println(USAGE);
            return 2;
        } catch (GrpcConfigException ex) {
            System.err.println(ex.getMessage());
            return 2;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return 1;
        } catch (RuntimeException ex) {
            System.err.println("flex-odbc-trino-sidecar: " + ex.getMessage());
            return 1;
        } finally {
            if (material != null) {
                material.close();
            }
        }
    }

    private static byte[] readFile(Path path) {
        try {
            return Files.readAllBytes(path);
        } catch (IOException ex) {
            throw new GrpcUsageException(
                "could not read " + path + ": " + ex.getMessage());
        }
    }

    private static InetSocketAddress parseBind(String value) {
        int colon = value.lastIndexOf(':');
        if (colon <= 0 || colon == value.length() - 1) {
            throw new GrpcUsageException("invalid --bind address: " + value);
        }
        String host = value.substring(0, colon);
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        int port;
        try {
            port = Integer.parseInt(value.substring(colon + 1));
        } catch (NumberFormatException ex) {
            throw new GrpcUsageException("invalid --bind address: " + value);
        }
        if (port < 0 || port > 65535) {
            throw new GrpcUsageException("invalid --bind address: " + value);
        }
        return new InetSocketAddress(host, port);
    }

    /**
     * Select the backend factory from {@code FLEX_ODBC_TRINO_BACKEND}: unset,
     * blank, or {@code trino} (trimmed, case-insensitive) is the Trino backend
     * and shipped default; anything else is a usage error. The backend is
     * created lazily in {@code create()}, never here.
     */
    public static SessionFactory sessionFactory(String backend) {
        return sessionFactory(backend, null);
    }

    /**
     * Select the backend factory and load the optional sidecar config file
     * passed with {@code --config}. Without a file, OAuth2 metadata comes from
     * the environment.
     */
    public static SessionFactory sessionFactory(String backend, Path configPath) {
        String selected = backend == null ? "" : backend.trim().toLowerCase(Locale.ROOT);
        if (selected.isEmpty() || selected.equals("trino")) {
            TrinoSidecarConfig config;
            if (configPath == null) {
                config = TrinoSidecarConfig.empty();
            } else {
                try {
                    config = TrinoSidecarConfig.load(configPath);
                } catch (IOException | IllegalArgumentException ex) {
                    throw new GrpcUsageException(
                        "could not load --config " + configPath + ": " + ex.getMessage());
                }
            }
            return () -> new RouterSession(new TrinoBackend(config));
        }
        throw new GrpcUsageException(
            "unknown FLEX_ODBC_TRINO_BACKEND value: " + backend);
    }

    /** A command-line usage error: a stderr message and a non-zero exit. */
    public static final class GrpcUsageException extends RuntimeException {
        public GrpcUsageException(String message) {
            super(message);
        }
    }

    /** One channel's application session over the unchanged router. */
    private static final class RouterSession implements SessionHandler {
        private final SidecarBackend backend;

        private RouterSession(SidecarBackend backend) {
            this.backend = backend;
        }

        @Override
        public int connectedCount() {
            return backend.connectedCount();
        }

        @Override
        public SessionReply call(Request request, CancelToken cancel) {
            RoutingResult result = RequestRouter.route(request, backend, cancel);
            return new SessionReply(result.response(), result.close());
        }

        @Override
        public void close() {
            backend.freeEnv();
        }
    }
}
