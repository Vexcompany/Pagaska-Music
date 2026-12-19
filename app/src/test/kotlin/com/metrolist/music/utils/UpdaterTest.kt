package com.metrolist.music.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test
    fun `same version is not an update`() {
        assertEquals(0, Updater.compareVersions("13.8.0", "13.8.0"))
        assertFalse(Updater.isUpdateAvailable("13.8.0", "13.8.0"))
    }

    @Test
    fun `newer release is an update`() {
        assertTrue(Updater.compareVersions("13.8.1", "13.8.0") > 0)
        assertTrue(Updater.compareVersions("13.9.0", "13.8.9") > 0)
        assertTrue(Updater.isUpdateAvailable("13.8.0", "13.8.1"))
    }

    @Test
    fun `older release is not an update`() {
        assertTrue(Updater.compareVersions("13.6.1", "13.8.0") < 0)
        assertFalse(Updater.isUpdateAvailable("13.8.0", "13.6.1"))
    }

    @Test
    fun `missing trailing parts count as zero`() {
        assertEquals(0, Updater.compareVersions("13.8", "13.8.0"))
        assertTrue(Updater.isUpdateAvailable("13.8", "13.8.1"))
    }

    @Test
    fun `v prefix is stripped from tags`() {
        assertEquals("13.8.0", Updater.versionNameFromTag("v13.8.0"))
        assertEquals("13.8.0", Updater.versionNameFromTag("V13.8.0"))
        assertEquals("13.8.0", Updater.versionNameFromTag(" 13.8.0 "))
        assertEquals(0, Updater.compareVersions("13.8.0", "v13.8.0"))
        assertFalse(Updater.isUpdateAvailable("13.8.0", "v13.8.0"))
        assertTrue(Updater.isUpdateAvailable("13.8.0", "v13.9.0"))
    }

    @Test
    fun `free-form release title never becomes the version`() {
        val release = ReleaseInfo(
            tagName = "v13.8.0",
            versionName = Updater.versionNameFromTag("v13.8.0"),
            title = "Pagaska 1.0 Taksaka is here!",
            description = "",
            releaseDate = "2026-12-19T00:00:00Z",
            assets = emptyList(),
        )
        assertEquals("13.8.0", release.versionName)
        assertFalse(Updater.isUpdateAvailable("13.8.0", release.versionName))
    }

    @Test
    fun `non-numeric parts do not fake a newer release`() {
        assertFalse(Updater.isUpdateAvailable("13.8.0", ""))
        assertFalse(Updater.isUpdateAvailable("13.8.0", "Pagaska 1.0 Taksaka"))
        assertEquals(0, Updater.compareVersions("13.8.0-beta", "13.8.0"))
        assertTrue(Updater.isUpdateAvailable("13.8.0", "13.8.1+build5"))
    }
}
