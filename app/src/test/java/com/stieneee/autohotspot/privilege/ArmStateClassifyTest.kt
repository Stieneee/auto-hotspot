package com.stieneee.autohotspot.privilege

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for [ArmClassifier] — no Android runtime required. These lock in the
 * sentinel-based mapping that keeps genuine app bugs (e.g. a missing dex asset) from being
 * misreported as "needs wireless debugging".
 */
class ArmStateClassifyTest {

    @Test fun pairingRequiredMessageMapsToNeedsPairing() {
        assertEquals(
            ArmState.NeedsPairing,
            ArmClassifier.classify("PAIRING_REQUIRED: device has never been paired"),
        )
    }

    @Test fun adbdUnreachableMessageMapsToNeedsWirelessDebugging() {
        assertEquals(
            ArmState.NeedsWirelessDebugging,
            ArmClassifier.classify("ADBD_UNREACHABLE: autoConnect returned false"),
        )
    }

    @Test fun missingDexAssetMapsToFailedNotNeedsWirelessDebugging() {
        val msg = "java.io.FileNotFoundException: hotspot-daemon.dex"
        val state = ArmClassifier.classify(msg)
        assertEquals(ArmState.Failed(msg), state)
        assertTrue(state is ArmState.Failed)
    }

    @Test fun arbitraryOtherMessageMapsToFailed() {
        val msg = "some totally unrelated crash"
        assertEquals(ArmState.Failed(msg), ArmClassifier.classify(msg))
    }

    @Test fun unknownEmptyMessageMapsToFailed() {
        assertEquals(ArmState.Failed(""), ArmClassifier.classify(""))
        assertEquals(ArmState.Failed("unknown"), ArmClassifier.classify("unknown"))
    }

    @Test fun pairingSentinelTakesPrecedenceWhenBothPresent() {
        // PAIRING_REQUIRED is checked first; re-pairing is the actionable fix.
        assertEquals(
            ArmState.NeedsPairing,
            ArmClassifier.classify("PAIRING_REQUIRED and also ADBD_UNREACHABLE"),
        )
    }
}
