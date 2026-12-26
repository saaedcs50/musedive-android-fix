package gg.neighbor.musedive.bridge

import java.io.File
import org.junit.Test
import org.junit.Assert.assertTrue

/**
 * The wake service loads native ONNX Runtime code; a native crash there killed the
 * whole app and closed the Bridge screen (test17). It must stay in its own process.
 */
class WakeIsolationTest {
    @Test fun wakeServiceRunsInIsolatedProcess() {
        val manifest = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/AndroidManifest.xml") }
            .first { it.isFile }
        val text = manifest.readText(Charsets.UTF_8)
        val wakeBlock = text.substringAfter(".bridge.WakeWordService").substringBefore("/>")
        assertTrue(
            "WakeWordService must declare android:process=\":wake\"",
            wakeBlock.contains("android:process=\":wake\""),
        )
    }
}
