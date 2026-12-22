package dev.flexconnect.odbc.model;

import java.math.BigInteger;

/** Exact decimal parsing at a fixed scale. */
public final class Money {
    private Money() {
    }

    public static DecimalValue parseDecimal(String value, int scale) {
        if (scale < 0) {
            throw new IllegalArgumentException("invalid decimal scale " + scale);
        }
        String text = value.trim();
        int sign = 1;
        if (text.startsWith("-")) {
            sign = -1;
            text = text.substring(1);
        }
        int dot = text.indexOf('.');
        String whole = dot >= 0 ? text.substring(0, dot) : text;
        String fraction = dot >= 0 ? text.substring(dot + 1) : "";
        if (fraction.length() > scale) {
            throw new IllegalArgumentException("invalid decimal value " + value);
        }
        BigInteger wholeValue = whole.isEmpty() ? BigInteger.ZERO : new BigInteger(whole);
        String padded = fraction + "0".repeat(scale - fraction.length());
        BigInteger fractionValue = padded.isEmpty() ? BigInteger.ZERO : new BigInteger(padded);
        BigInteger factor = BigInteger.TEN.pow(scale);
        BigInteger unscaled = wholeValue.multiply(factor).add(fractionValue);
        return new DecimalValue(sign < 0 ? unscaled.negate() : unscaled, scale);
    }
}
