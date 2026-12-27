package com.evan.listapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidUpdaterTest {
    @Test
    fun comparesSemanticVersionPartsNumerically() {
        assertTrue(AndroidUpdater.compareVersions("1.0.10", "1.0.9") > 0)
        assertEquals(0, AndroidUpdater.compareVersions("1.0.1", "1.0.1"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedVersion() {
        AndroidUpdater.compareVersions("latest", "1.0.1")
    }
}
