package com.Fusion.Btremix.definition.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RepoUrlAndVersionTest {
    private val base = "https://host/path/repo/index.json"

    @Test
    fun normalizesAndResolvesUrls() {
        listOf(" https://HOST:443/path/repo ", "https://host/path/repo/", base).forEach {
            assertEquals(base, RepoUrls.normalizeIndexUrl(it))
        }
        assertEquals("$base?v=1", RepoUrls.normalizeIndexUrl("https://host/path/repo?v=1"))
        assertEquals("https://host/a.json", RepoUrls.normalizeIndexUrl("https://host/a.json"))
        assertEquals("https://host/path/repo/d/pkg", RepoUrls.resolvePackageUrl(base, "d/pkg"))
        assertEquals("https://cdn/pkg", RepoUrls.resolvePackageUrl(base, "https://cdn/pkg"))
        assertEquals("http://localhost/index.json", RepoUrls.normalizeIndexUrl("http://localhost", true))
    }

    @Test
    fun rejectsUnsafeProtocolsAndDowngrades() {
        listOf("http://host/a", "content://x", "file:///a", "javascript:x", "https:///bad", "https://u:p@host").forEach {
            assertThrows(RepoError.InvalidUrl::class.java) { RepoUrls.normalizeIndexUrl(it) }
            assertThrows(RepoError.InvalidUrl::class.java) { RepoUrls.resolvePackageUrl(base, it, true) }
        }
    }

    @Test
    fun comparesNumericPartsPrereleaseAndBuildMetadata() {
        val versions = listOf("1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta.2",
            "1.0.0-beta.10", "1.0.0-rc.1", "1.0.0", "1.0.11", "1.10.0", "2.0.0")
        versions.zipWithNext().forEach { (a, b) ->
            assertTrue(RepoSemVer.compare(a, b) < 0)
            assertTrue(RepoSemVer.compare(b, a) > 0)
        }
        assertEquals(0, RepoSemVer.compare("1.0.0+build", "1.0.0"))
    }
}
