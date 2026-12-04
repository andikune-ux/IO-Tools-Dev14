package dev.andikune.iottools

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UpdateCheckerTest {
    @Test
    fun comparesRunNumberAsPartOfVersion() {
        assertEquals(1, UpdateChecker.compareVersions("1.4.0-681", "1.4.0-680"))
        assertEquals(0, UpdateChecker.compareVersions("v1.4.0-680", "1.4.0-680"))
        assertEquals(-1, UpdateChecker.compareVersions("1.4.0-9", "1.4.0-10"))
    }

    @Test
    fun selectsHighestPublishedVersionInsteadOfFirstReleaseEntry() {
        val releases = JSONArray(
            """
            [
              {"tag_name":"v1.4.0-681","draft":false},
              {"tag_name":"v1.4.0-683","draft":false},
              {"tag_name":"v1.4.0-999","draft":true},
              {"tag_name":"notes-only","draft":false},
              {"tag_name":"v1.4.0-682","draft":false}
            ]
            """.trimIndent()
        )

        val latest = UpdateChecker.selectLatestPublishedRelease(releases)

        assertNotNull(latest)
        assertEquals("v1.4.0-683", latest?.optString("tag_name"))
    }

    @Test
    fun returnsNullWhenThereIsNoValidPublishedRelease() {
        val releases = JSONArray(
            """
            [
              {"tag_name":"v1.4.0-999","draft":true},
              {"tag_name":"not-a-version","draft":false}
            ]
            """.trimIndent()
        )

        assertNull(UpdateChecker.selectLatestPublishedRelease(releases))
    }
}
