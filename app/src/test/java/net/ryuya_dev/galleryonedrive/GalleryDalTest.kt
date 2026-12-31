package net.ryuya_dev.galleryonedrive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.luckypray.dexkit.query.enums.StringMatchType

class GalleryDalTest {
    private val database = "com.samsung.android.gallery.database.dal"
    private val module = "com.samsung.android.gallery.module.dal"
    private val targets = mapOf(
        DalClass.QUERY_PARAMS to "abstraction.query.QueryParams",
        DalClass.PROVIDER_MAP to "ProviderMap",
        DalClass.DB_COMPAT to "DbCompat",
        DalClass.LOCAL_ALBUMS_API to "local.LocalAlbumsApi",
        DalClass.SEC_MP_COMPAT to "mp.SecMpCompat",
    )

    private class RecordingLoader(private val available: Map<String, Class<*>>) : ClassLoader() {
        val attempts = mutableListOf<String>()

        override fun loadClass(name: String): Class<*> {
            attempts += name
            return available[name] ?: throw ClassNotFoundException(name)
        }
    }

    @Test
    fun prefersDatabaseWhenBothPackagesExist() {
        for ((target, suffix) in targets) {
            val loader = RecordingLoader(mapOf(
                "$database.$suffix" to String::class.java,
                "$module.$suffix" to Any::class.java,
            ))
            assertEquals(String::class.java, loader.loadDalClass(null, target))
            assertEquals(listOf("$database.$suffix"), loader.attempts)
        }
    }

    @Test
    fun fallsBackToModuleForAllFiveClassesAfterStaleBinding() {
        for ((target, suffix) in targets) {
            val loader = RecordingLoader(mapOf("$module.$suffix" to String::class.java))
            val stale = "$database.old.$suffix"
            assertEquals(String::class.java, loader.loadDalClass(stale, target))
            assertEquals(listOf(stale, "$database.$suffix", "$module.$suffix"), loader.attempts)
        }
    }

    @Test
    fun keepsResolvedNameFirstWithoutRetryingIt() {
        val known = "$module.ProviderMap"
        val other = "$database.ProviderMap"
        assertEquals(listOf(known, other), dalClassCandidates(known, DalClass.PROVIDER_MAP))
        assertEquals(listOf(other, known), dalClassCandidates(other, DalClass.PROVIDER_MAP))
        val resolved = "$module.custom.QueryOwner"
        val loader = RecordingLoader(mapOf(resolved to String::class.java))
        loader.withDalClass(resolved, DalClass.PROVIDER_MAP, DalClass.DB_COMPAT) { it }
        assertEquals(listOf(resolved), loader.attempts)
    }

    @Test
    fun dexKitSearchRequiresExactOwnerNamesInBothPackages() {
        for (target in listOf(DalClass.PROVIDER_MAP, DalClass.DB_COMPAT)) {
            val search = GalleryDexResolvers.dalQueryOwnerSearch(target, "$module.abstraction.query.QueryParams")
            assertEquals(listOf(database, module), search.searchPackages?.toList())
            val names = search.matcher?.anyOfMatchers.orEmpty().map { checkNotNull(it.classNameMatcher) }
            val suffix = targets.getValue(target)
            assertEquals(listOf("$database.$suffix", "$module.$suffix"), names.map { it.value })
            for (name in names) {
                assertEquals(StringMatchType.Equals, name.matchType)
                assertFalse(name.ignoreCase)
            }
        }
    }

    @Test
    fun dbCompatFallbackUsesTheSameDalPackageAsQueryParams() {
        for (root in listOf(database, module)) {
            val params = "$root.abstraction.query.QueryParams"
            assertEquals("$root.DbCompat", DalClass.DB_COMPAT.forQueryParams(params))
        }
        assertNull(DalClass.DB_COMPAT.forQueryParams("${module}Extra.abstraction.query.QueryParams"))
    }

    private class QueryOwner {
        fun query(params: String) = params
    }

    @Test
    fun triesDbCompatWhenProviderMapLacksTheMatchingQuery() {
        val loader = RecordingLoader(mapOf(
            "$database.ProviderMap" to Any::class.java,
            "$module.DbCompat" to QueryOwner::class.java,
        ))
        val method = loader.withDalClass(null, DalClass.PROVIDER_MAP, DalClass.DB_COMPAT) {
            it.getDeclaredMethod("query", String::class.java)
        }
        assertEquals(QueryOwner::class.java, method.declaringClass)
        assertEquals(
            listOf("$database.ProviderMap", "$module.ProviderMap", "$database.DbCompat", "$module.DbCompat"),
            loader.attempts,
        )
    }

    @Test
    fun rejectsSimilarClassNamesWhenNoExactCandidateExists() {
        val loader = RecordingLoader(mapOf(
            "$database.DbCompatGroup" to QueryOwner::class.java,
            "$module.other.DbCompat" to QueryOwner::class.java,
        ))
        assertThrows(ClassNotFoundException::class.java) {
            loader.loadDalClass(null, DalClass.DB_COMPAT)
        }
        assertEquals(listOf("$database.DbCompat", "$module.DbCompat"), loader.attempts)
    }
}
