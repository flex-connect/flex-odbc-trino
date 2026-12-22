package dev.flexconnect.odbc.controller;

import dev.flexconnect.odbc.backend.SidecarBackend;
import dev.flexconnect.odbc.backend.seam.ConnectionFactory;

/**
 * The transitional construction type for one sidecar backend (ADR 0018
 * section 1).
 *
 * <p>It names the two surfaces that coexist during the migration: the unchanged
 * wire {@link SidecarBackend} the gRPC router dispatches on, and the sample
 * {@link ConnectionFactory} seam that sample code constructs. One constructed
 * backend serves both.
 */
public interface SessionBackend extends SidecarBackend, ConnectionFactory {
}
