package dev.flexconnect.odbc.backend.seam;

/**
 * A sample-owned {@code SQLGetInfo} result (ADR 0018 §5).
 *
 * <p>It is never the protobuf {@code GetInfoResponse}: a backend maps its reply
 * to this seam type at its own boundary.
 */
public sealed interface InfoValue permits InfoValue.Text, InfoValue.Numeric {
    /** A character-valued information item. */
    record Text(String value) implements InfoValue {
    }

    /** A numerically valued information item. */
    record Numeric(long value) implements InfoValue {
    }
}
