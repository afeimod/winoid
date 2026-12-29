package com.winoid.desktop

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaMimeTest {
    @Test fun installerUsesApeSuffixEvenWhenAndroidReportsAnAudioFile() {
        val pattern = Regex("[a-z-]+/[a-z*.-]+")
        for (raw in listOf(".ape", "application/x-winoid-ape", ".ape,application/x-winoid-ape", "audio/ape,application/x-winoid-ape")) {
            val types = desktopPickerTypes(listOf(raw), pattern)
            assertEquals(listOf(".ape"), types)
            for (name in listOf("植物大战僵尸-1.0.0.ape", "试用.APE", "a.ApE")) {
                assertEquals(true, matchesPickerType(types, name) { "audio/ape" })
            }
            for (name in listOf("game.ape.1", "game.ape.zip", "game.txt", "game.json")) {
                assertEquals(false, matchesPickerType(types, name) { "audio/ape" })
            }
        }
        assertEquals(listOf("image/*"), desktopPickerTypes(listOf("image/*"), pattern))
        assertEquals(true, matchesPickerType(listOf("image/*"), "x.png") { "image/png" })
    }

    @Test fun textNamesResolveWithoutDependingOnProviderMimeOrPlatformExtensionTables() {
        for ((name, expected) in listOf(
            "notes.TXT" to "text/plain", "lyrics.LRC" to "text/plain",
            "script.py" to "text/x-python", "settings.JSON" to "application/json",
            "events.yaml" to "text/yaml", "captions.srt" to "text/plain"
        )) {
            for (reported in listOf(null, "application/octet-stream", "binary/octet-stream", "application/unknown", "application/x-python")) {
                assertEquals("$name reported as $reported", expected, resolvedStorageMime(name, reported))
            }
        }
    }

    @Test fun declaredTextMimesRemainNormalizedWhenNoKnownExtensionIsPresent() {
        assertEquals("application/json", resolvedStorageMime("data", " Application/JSON; charset=utf-8 "))
        assertEquals("text/plain", resolvedStorageMime("notes", "TEXT/PLAIN"))
    }

    @Test fun existingAudioFallbackStillCorrectsGenericAndWrongProviderMimes() {
        assertEquals("audio/mpeg", resolvedStorageMime("song.MP3", "application/octet-stream"))
        assertEquals("audio/flac", resolvedStorageMime("song.flac", "text/plain"))
        assertEquals("audio/mp4", resolvedStorageMime("song.m4a", null))
        assertEquals("audio/ogg", resolvedStorageMime("song.opus", "application/unknown"))
    }
}
