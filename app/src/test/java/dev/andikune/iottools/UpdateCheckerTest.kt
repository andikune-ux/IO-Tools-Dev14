package dev.andikune.iottools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateCheckerTest {
    @Test
    fun comparesRunNumberAsPartOfVersion() {
        assertEquals(1, UpdateChecker.compareVersions("1.4.0-681", "1.4.0-680"))
        assertEquals(0, UpdateChecker.compareVersions("v1.4.0-680", "1.4.0-680"))
        assertEquals(-1, UpdateChecker.compareVersions("1.4.0-9", "1.4.0-10"))
    }

    @Test
    fun selectsHighestPublishedVersionInsteadOfFirstReleaseEntry() {
        val releases = listOf(
            UpdateChecker.PublishedReleaseVersion("v1.4.0-681", draft = false),
            UpdateChecker.PublishedReleaseVersion("v1.4.0-683", draft = false),
            UpdateChecker.PublishedReleaseVersion("v1.4.0-999", draft = true),
            UpdateChecker.PublishedReleaseVersion("v1.5.0-1000", draft = false, prerelease = true),
            UpdateChecker.PublishedReleaseVersion("notes-only", draft = false),
            UpdateChecker.PublishedReleaseVersion("v1.4.0-682", draft = false)
        )

        assertEquals("v1.4.0-683", UpdateChecker.selectLatestPublishedVersion(releases))
    }

    @Test
    fun returnsNullWhenThereIsNoValidPublishedRelease() {
        val releases = listOf(
            UpdateChecker.PublishedReleaseVersion("v1.4.0-999", draft = true),
            UpdateChecker.PublishedReleaseVersion("not-a-version", draft = false)
        )

        assertNull(UpdateChecker.selectLatestPublishedVersion(releases))
    }
}
