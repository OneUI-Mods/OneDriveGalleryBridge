package net.ryuya_dev.galleryonedrive

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GalleryHook の 10 ロケール表示文字列の分岐を検証するテスト。
 */
class GalleryHookLocaleTest {

    @Test
    fun distinguishesTraditionalAndSimplifiedChinese() {
        assertTrue(isTraditionalChinese(Locale.forLanguageTag("zh-TW")))
        assertTrue(isTraditionalChinese(Locale.forLanguageTag("zh-Hant")))
        assertTrue(isTraditionalChinese(Locale.forLanguageTag("zh-Hant-TW")))
        assertFalse(isTraditionalChinese(Locale.forLanguageTag("zh-CN")))
        assertFalse(isTraditionalChinese(Locale.forLanguageTag("zh-Hans")))
        assertFalse(isTraditionalChinese(Locale.ENGLISH))
    }

    @Test
    fun resolvesAllTenLocalesForSyncTitleAndError() {
        val expectedTitles = mapOf(
            "en" to "Sync with OneDrive",
            "ja" to "OneDriveと同期",
            "ko" to "OneDrive와 동기화",
            "zh-CN" to "与 OneDrive 同步",
            "zh-TW" to "與 OneDrive 同步",
            "zh-Hant" to "與 OneDrive 同步",
            "ru" to "Синхронизация с OneDrive",
            "pt-BR" to "Sincronizar com o OneDrive",
            "id" to "Sinkronkan dengan OneDrive",
            "in" to "Sinkronkan dengan OneDrive",
            "tr" to "OneDrive ile eşitle",
            "es" to "Sincronizar con OneDrive",
        )
        for ((tag, expected) in expectedTitles) {
            val locale = Locale.forLanguageTag(tag)
            assertEquals("tag=$tag", expected, localizedSyncTitle(locale))
            assertTrue("tag=$tag error must not be blank", localizedSettingsOpenError(locale).isNotBlank())
        }
        // インドネシア語は id と in の両方で同じメッセージを返すこと
        assertEquals(
            localizedSettingsOpenError(Locale.forLanguageTag("id")),
            localizedSettingsOpenError(Locale.forLanguageTag("in")),
        )
    }
}
