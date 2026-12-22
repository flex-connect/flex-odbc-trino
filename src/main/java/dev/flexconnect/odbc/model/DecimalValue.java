package dev.flexconnect.odbc.model;

import java.math.BigInteger;

/** An exact decimal: {@code unscaled * 10^-scale}, widened to 128 bits. */
public record DecimalValue(BigInteger unscaled, int scale) {
    private static final BigInteger MIN = BigInteger.ONE.shiftLeft(127).negate();
    private static final BigInteger MAX = BigInteger.ONE.shiftLeft(127).subtract(BigInteger.ONE);

    public DecimalValue {
        if (scale < 0) {
            throw new IllegalArgumentException("invalid decimal scale " + scale);
        }
        if (unscaled.compareTo(MIN) < 0 || unscaled.compareTo(MAX) > 0) {
            throw new ArithmeticException("decimal magnitude is outside the 128-bit range");
        }
    }

    /** Convenience for a magnitude that fits a signed 64-bit value. */
    public DecimalValue(long unscaled, int scale) {
        this(BigInteger.valueOf(unscaled), scale);
    }

    /** The minimal two's-complement big-endian form; empty for zero. */
    public byte[] toUnscaledBe() {
        return unscaled.signum() == 0 ? new byte[0] : unscaled.toByteArray();
    }

    /** Decode a signed two's-complement big-endian value; empty is zero. */
    public static BigInteger fromUnscaledBe(byte[] bytes) {
        return bytes.length == 0 ? BigInteger.ZERO : new BigInteger(bytes);
    }
}
