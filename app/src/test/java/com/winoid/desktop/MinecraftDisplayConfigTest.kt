package com.winoid.desktop

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MinecraftDisplayConfigTest {
    @Test fun migratesForcedDisplayOnceAndPreservesLaterPlayerChoices() {
        val profile = Files.createTempDirectory("minecraft-display").toFile()
        try {
            val options = File(profile, "options.txt")
            options.writeText("overrideWidth:1024\noverrideHeight:768\nfullscreen:true\nguiScale:1\nlang:zh_cn\nrenderDistance:8\n")
            MinecraftDisplayConfig.prepare(profile)
            assertEquals(listOf("lang:zh_cn", "renderDistance:8", "overrideWidth:0", "overrideHeight:0", "fullscreen:false", "guiScale:0"), options.readLines())
            options.writeText(options.readText().replace("guiScale:0", "guiScale:3"))
            MinecraftDisplayConfig.prepare(profile)
            assertEquals(1, options.readLines().count { it.startsWith("guiScale:") })
            assertTrue(options.readLines().contains("guiScale:3"))
            assertTrue(options.readLines().contains("lang:zh_cn"))
        } finally { profile.deleteRecursively() }
    }
}
