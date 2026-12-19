package com.Fusion.Btremix.definition.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackageRepoSourceStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun officialIsRestoredWithCurrentUrlsAndSavedToggle() {
        val file = temp.root.resolve(PackageRepoSourceStore.FILE_NAME)
        val store = PackageRepoSourceStore(file)
        val official = OfficialRepoDefaults.source
        assertEquals(official, store.read().single())
        assertThrows(RepoError.OfficialProtected::class.java) { store.removeCustomSource(official.id) }
        store.setSourceEnabled(official.id, false)
        file.writeText(file.readText().replace(official.url, "https://old").replace(OfficialRepoDefaults.MIRROR, "https://old2"))
        assertEquals(official.copy(enabled = false), PackageRepoSourceStore(file).read().single())
        file.writeText("[]")
        assertEquals(official, PackageRepoSourceStore(file).read().single())
        assertFalse(temp.root.resolve(file.name + ".tmp").exists())
    }

    @Test
    fun customSourcesDeduplicateAndSurviveReopen() {
        val file = temp.root.resolve("sources.json")
        val store = PackageRepoSourceStore(file)
        val source = store.addCustomSource("https://host/repo/")
        assertThrows(RepoError.DuplicateSource::class.java) { store.addCustomSource("https://host/repo/index.json") }
        assertThrows(RepoError.DuplicateSource::class.java) { store.addCustomSource(OfficialRepoDefaults.MIRROR) }
        assertThrows(RepoError.InvalidUrl::class.java) { store.addCustomSource("http://host/repo") }
        store.updateName(source.id, "测试")
        store.setSourceEnabled(source.id, false)
        val restored = PackageRepoSourceStore(file)
        assertEquals(source.copy(name = "测试", enabled = false), restored.read().last())
        restored.removeCustomSource(source.id)
        assertEquals(listOf(OfficialRepoDefaults.source), PackageRepoSourceStore(file).read())
    }
}
