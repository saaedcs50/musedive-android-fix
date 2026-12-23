// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `core` must stay plain JVM Kotlin so all of it runs in `./gradlew test` on a Mac. */
class NoAndroidImportsTest {
    @Test
    fun coreSourcesImportNothingFromAndroid() {
        val root = File("src/main/kotlin")
        assertTrue(root.isDirectory, "run from the core module directory")
        val offenders = root.walkTopDown().filter { it.extension == "kt" }.filter { file ->
            file.readLines().any { it.startsWith("import android.") || it.startsWith("import androidx.") }
        }.map { it.name }.toList()
        assertEquals(emptyList(), offenders)
    }

    @Test
    fun sourceFilesStayAroundThreeHundredLines() {
        val long = File("src").walkTopDown().filter { it.extension == "kt" && it.readLines().size > 340 }.map { it.name }.toList()
        assertEquals(emptyList(), long)
    }
}
