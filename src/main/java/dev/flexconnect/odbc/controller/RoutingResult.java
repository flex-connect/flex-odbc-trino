package dev.flexconnect.odbc.controller;

import dev.flexconnect.odbc.proto.Response;

/** A routed response and whether the server should stop serving. */
public record RoutingResult(Response response, boolean close) {
}
