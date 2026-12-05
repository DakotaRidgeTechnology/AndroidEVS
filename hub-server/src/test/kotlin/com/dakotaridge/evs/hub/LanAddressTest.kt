package com.dakotaridge.evs.hub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class LanAddressTest {
    @Test fun overrideWins() = assertEquals("10.0.1.172", lanAddress(" 10.0.1.172 ")!!.hostAddress)

    @Test fun neverLoopback() {
        lanAddress(null)?.let { assertFalse(it.isLoopbackAddress, "got ${it.hostAddress}") }
    }
}
