package dev.flexconnect.odbc.model;

import java.math.BigInteger;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The widened 128-bit decimal model behind DECIMAL(38). */
class DecimalValueTest {

    @Test
    void aThirtyEightDigitValueRoundTripsThroughTheWireForm() {
        BigInteger wide = new BigInteger("9".repeat(38));
        DecimalValue value = new DecimalValue(wide, 0);

        byte[] encoded = value.toUnscaledBe();
        assertEquals(16, encoded.length, "a 38-digit magnitude needs 16 bytes");
        assertEquals(wide, DecimalValue.fromUnscaledBe(encoded));
    }

    @Test
    void aNegativeValueRoundTripsThroughTheWireForm() {
        BigInteger wide = new BigInteger("9".repeat(38)).negate();
        DecimalValue value = new DecimalValue(wide, 0);
        assertEquals(wide, DecimalValue.fromUnscaledBe(value.toUnscaledBe()));
    }

    @Test
    void zeroEncodesToNoBytesAndDecodesBack() {
        assertEquals(0, new DecimalValue(0, 0).toUnscaledBe().length);
        assertEquals(BigInteger.ZERO, DecimalValue.fromUnscaledBe(new byte[0]));
    }

    @Test
    void aMagnitudeOutsideThe128BitRangeIsRejected() {
        BigInteger tooWide = BigInteger.ONE.shiftLeft(127);
        assertThrows(ArithmeticException.class, () -> new DecimalValue(tooWide, 0));
    }
}
