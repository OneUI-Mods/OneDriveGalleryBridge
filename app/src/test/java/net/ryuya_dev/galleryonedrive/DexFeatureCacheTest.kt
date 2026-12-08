package net.ryuya_dev.galleryonedrive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DexFeatureCache の世代キー拡充・commit 永続化・古いエントリのみの削除挙動を検証するテスト。 */
class DexFeatureCacheTest {
    @Test
    fun buildKeyIncludesAllHostAndApkDimensionsAndNormalizesSplitOrder() {
        val base = DexFeatureCache.ApkFileIdentity("/data/app/base.apk", 1000L, 2000L)
        val splitA = DexFeatureCache.ApkFileIdentity("/data/app/split_a.apk", 300L, 400L)
        val splitB = DexFeatureCache.ApkFileIdentity("/data/app/split_b.apk", 500L, 600L)

        val key1 = DexFeatureCache.buildKey(
            feature = "gallery_query",
            schemaVersion = 2,
            moduleVersion = 33,
            sdkInt = 37,
            fingerprint = "samsung/test/fp1",
            hostVersionCode = 150000L,
            hostLastUpdateTime = 999999L,
            apks = listOf(base, splitB, splitA),
        )
        val keySameOrderNormalized = DexFeatureCache.buildKey(
            feature = "gallery_query",
            schemaVersion = 2,
            moduleVersion = 33,
            sdkInt = 37,
            fingerprint = "samsung/test/fp1",
            hostVersionCode = 150000L,
            hostLastUpdateTime = 999999L,
            apks = listOf(splitA, base, splitB),
        )
        assertEquals(key1, keySameOrderNormalized)
        assertTrue(key1.startsWith("gallery_query|"))

        // 各要素が 1 つでも変化すれば別キーになる
        assertNotEquals(
            key1,
            DexFeatureCache.buildKey("gallery_query", 3, 33, 37, "samsung/test/fp1", 150000L, 999999L, listOf(base, splitA, splitB)),
        )
        assertNotEquals(
            key1,
            DexFeatureCache.buildKey("gallery_query", 2, 34, 37, "samsung/test/fp1", 150000L, 999999L, listOf(base, splitA, splitB)),
        )
        assertNotEquals(
            key1,
            DexFeatureCache.buildKey("gallery_query", 2, 33, 38, "samsung/test/fp1", 150000L, 999999L, listOf(base, splitA, splitB)),
        )
        assertNotEquals(
            key1,
            DexFeatureCache.buildKey("gallery_query", 2, 33, 37, "samsung/test/fp2", 150000L, 999999L, listOf(base, splitA, splitB)),
        )
        assertNotEquals(
            key1,
            DexFeatureCache.buildKey("gallery_query", 2, 33, 37, "samsung/test/fp1", 150001L, 999999L, listOf(base, splitA, splitB)),
        )
        assertNotEquals(
            key1,
            DexFeatureCache.buildKey("gallery_query", 2, 33, 37, "samsung/test/fp1", 150000L, 999998L, listOf(base, splitA, splitB)),
        )
        assertNotEquals(
            key1,
            DexFeatureCache.buildKey("gallery_query", 2, 33, 37, "samsung/test/fp1", 150000L, 999999L, listOf(base, splitA)),
        )
    }

    @Test
    fun writeToPreferencesCommitsAndEvictsOnlyOldestEntriesAtLimit() {
        val prefs = InMemorySharedPreferences()
        val limit = DexFeatureCache.MAX_STORED_ENTRIES

        // 64 件の異なる機能キーを時系列順に保存
        for (i in 0 until limit) {
            val committed = DexFeatureCache.writeToPreferences(
                prefs = prefs,
                key = "feat_$i|v1",
                state = DexFeatureCache.STATE_READY,
                keys = listOf("cls"),
                values = listOf("com.example.C$i"),
                nowMs = 10_000L + i * 100L,
                maxEntries = limit,
            )
            assertTrue(committed)
        }
        assertEquals(limit, prefs.all.size)
        assertEquals(limit, prefs.commitCount)
        assertEquals(0, prefs.applyCount)
        assertEquals(0, prefs.clearCount)

        // 65 件目を追加 -> 全消去 (clear) せず最古の feat_0 のみ削除する
        DexFeatureCache.writeToPreferences(
            prefs = prefs,
            key = "feat_new|v1",
            state = DexFeatureCache.STATE_READY,
            keys = listOf("cls"),
            values = listOf("com.example.New"),
            nowMs = 50_000L,
            maxEntries = limit,
        )
        assertEquals(0, prefs.clearCount)
        assertEquals(limit, prefs.all.size)
        assertNull(DexFeatureCache.readFromPreferences(prefs, "feat_0|v1"))
        assertNotNull(DexFeatureCache.readFromPreferences(prefs, "feat_1|v1"))
        assertNotNull(DexFeatureCache.readFromPreferences(prefs, "feat_new|v1"))
    }

    @Test
    fun writeToPreferencesReplacesOlderGenerationOfSameFeature() {
        val prefs = InMemorySharedPreferences()
        DexFeatureCache.writeToPreferences(
            prefs, "gallery_query|old", DexFeatureCache.STATE_READY, listOf("a"), listOf("1"), nowMs = 1_000L,
        )
        DexFeatureCache.writeToPreferences(
            prefs, "gallery_thumbnail|keep", DexFeatureCache.STATE_READY, listOf("b"), listOf("2"), nowMs = 1_500L,
        )
        DexFeatureCache.writeToPreferences(
            prefs, "gallery_query|new", DexFeatureCache.STATE_READY, listOf("a"), listOf("3"), nowMs = 2_000L,
        )

        assertNull(DexFeatureCache.readFromPreferences(prefs, "gallery_query|old"))
        assertEquals("3", DexFeatureCache.readFromPreferences(prefs, "gallery_query|new")?.bindings?.get("a"))
        assertEquals("2", DexFeatureCache.readFromPreferences(prefs, "gallery_thumbnail|keep")?.bindings?.get("b"))
    }

    @Test
    fun decodeSupportsBothTimestampedAndLegacyEntries() {
        val encoded = DexFeatureCache.encode(
            DexFeatureCache.CachedEntry(
                state = DexFeatureCache.STATE_READY,
                bindings = mapOf("params" to "P", "owner" to "O"),
                updatedAtMs = 123456L,
            ),
        )
        val decoded = DexFeatureCache.decode(encoded)
        assertNotNull(decoded)
        assertEquals(DexFeatureCache.STATE_READY, decoded!!.state)
        assertEquals(123456L, decoded.updatedAtMs)
        assertEquals(mapOf("params" to "P", "owner" to "O"), decoded.bindings)

        // 旧形式（タイムスタンプなし）も後方互換で復元できる
        val legacy = DexFeatureCache.decode("ready\nparams=P\nowner=O")
        assertNotNull(legacy)
        assertEquals(0L, legacy!!.updatedAtMs)
        assertEquals(mapOf("params" to "P", "owner" to "O"), legacy.bindings)
    }

    @Test
    fun resolversDeclareAllEightFeatures() {
        assertEquals(8, GalleryDexResolvers.ALL_FEATURES.size)
        assertEquals(8, GalleryDexResolvers.ALL_FEATURES.distinct().size)
    }
}
