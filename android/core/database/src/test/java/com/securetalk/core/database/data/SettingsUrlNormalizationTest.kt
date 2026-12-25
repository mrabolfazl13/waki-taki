package com.securetalk.core.database.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsUrlNormalizationTest {

    @Test
    fun `bare host gets https scheme`() {
        assertEquals("https://chat.example.com", SettingsRepository.normalizeServerUrl("chat.example.com"))
    }

    @Test
    fun `strips api v1 suffix and trailing slashes`() {
        assertEquals(
            "https://wakitaki.example.ir",
            SettingsRepository.normalizeServerUrl("  https://wakitaki.example.ir/api/v1/  "),
        )
    }

    @Test
    fun `keeps explicit http scheme for local IP servers`() {
        assertEquals("http://192.168.1.10:8000", SettingsRepository.normalizeServerUrl("http://192.168.1.10:8000/"))
        assertEquals("https://192.168.1.10:8000", SettingsRepository.normalizeServerUrl("192.168.1.10:8000/"))
    }

    @Test
    fun `upgrades cleartext http for public hosts to https`() {
        assertEquals(
            "https://wakitaki.sadsirco.ir",
            SettingsRepository.normalizeServerUrl("http://wakitaki.sadsirco.ir/"),
        )
        assertEquals(
            "https://chat.example.com",
            SettingsRepository.normalizeServerUrl("http://chat.example.com/api/v1"),
        )
    }

    @Test
    fun `blank falls back to default`() {
        assertEquals("https://wakitaki.sadsirco.ir", SettingsRepository.normalizeServerUrl("   "))
    }
}
