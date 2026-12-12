package dev.andikune.iottools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChargingMathTest {
    @Test fun rejectsTinyUnavailableAndNonChargingCurrent() {
        assertNull(validatedChargingCurrentMilliAmp(1_000L, true))
        assertNull(validatedChargingCurrentMilliAmp(Long.MIN_VALUE, true))
        assertNull(validatedChargingCurrentMilliAmp(-500_000L, true))
        assertNull(validatedChargingCurrentMilliAmp(500_000L, false))
    }

    @Test fun rejectsImplausibleHighCurrent() {
        assertNull(validatedChargingCurrentMilliAmp(9_000_000L, true))
    }

    @Test fun convertsPlausibleCurrentToMilliAmps() {
        assertEquals(500f, validatedChargingCurrentMilliAmp(500_000L, true)!!, 0.01f)
    }

    @Test fun rateUsesFullElapsedObservationWindow() {
        assertEquals(20f, calculateObservedChargeRate(80, 81, 0L, 180_000L)!!, 0.01f)
    }

    @Test fun rateWaitsForEnoughTimeAndARealIncrease() {
        assertNull(calculateObservedChargeRate(80, 81, 0L, 60_000L))
        assertNull(calculateObservedChargeRate(80, 80, 0L, 300_000L))
    }

    @Test fun estimatesRemainingTimeFromObservedRate() {
        assertEquals(60L, estimateRemainingChargeMinutes(80, 20f)!!)
        assertNull(estimateRemainingChargeMinutes(80, 0f))
    }
}
