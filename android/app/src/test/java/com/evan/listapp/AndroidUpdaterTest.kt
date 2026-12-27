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

    @Test
    fun selectsNewestAndroidTagAndIgnoresOtherPlatforms() {
        val latest = AndroidUpdater.latestAndroidVersion(
            listOf("windows-v9.0.0", "android-v1.0.3", "android-v1.0.10")
        )
        assertEquals("1.0.10", latest)
    }
}
