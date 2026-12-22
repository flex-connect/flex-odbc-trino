package dev.flexconnect.odbc.server;

/** One listener's authorization policy; synchronous and non-blocking. */
public interface AuthorizationPolicy {
    Decision decide(RequestContext context);
}
