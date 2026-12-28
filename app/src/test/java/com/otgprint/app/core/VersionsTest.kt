package com.otgprint.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionsTest {
    @Test
    fun comparesNumberByNumber() {
        assertTrue(Versions.isNewer("v1.1.1", "1.1.0"))
        assertTrue(Versions.isNewer("1.10.0", "1.9.9"))
        assertTrue(Versions.isNewer("2", "1.9"))
        assertTrue(Versions.isNewer("1.1.0.1", "1.1"))
        assertFalse(Versions.isNewer("v1.1.0", "1.1.0"))
        assertFalse(Versions.isNewer("1.1", "1.1.0"))
        assertFalse(Versions.isNewer("1.0.9", "1.1.0"))
    }

    @Test
    fun unreadableNamesAreNeverNewer() {
        assertFalse(Versions.isNewer("latest", "1.0"))
        assertFalse(Versions.isNewer("", "1.0"))
        assertFalse(Versions.isNewer("1.x", "1.0"))
        assertFalse(Versions.isNewer("2.0", "dev"))
    }
}
