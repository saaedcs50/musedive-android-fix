package gg.neighbor.musedive.bridge

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wake phrase runs a custom openWakeWord model (ya_lana.onnx, trained for
 * «يا لانا») on the openWakeWord front-end. All three ONNX files must ship
 * in assets/wake, and the old sherpa-onnx engine must stay gone.
 */
class WakeModelAssetsTest {
    private fun projectFile(path: String): File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, path) }
            .firstOrNull { it.exists() }
            ?: File(path)

    @Test fun wakeModelsPresent() {
        for (name in listOf("melspectrogram.onnx", "embedding_model.onnx", "ya_lana.onnx")) {
            val f = projectFile("app/src/main/assets/wake/$name")
            assertTrue("missing wake model $name", f.isFile && f.length() > 10_000)
        }
    }

    @Test fun sherpaEngineRemoved() {
        assertTrue("sherpa AAR must be deleted",
            !projectFile("app/libs/sherpa-onnx.aar").exists())
        assertTrue("kws assets must be deleted",
            !projectFile("app/src/main/assets/kws/keywords.txt").exists())
        val service = projectFile(
            "app/src/main/kotlin/gg/neighbor/musedive/bridge/WakeWordService.kt").readText()
        assertTrue("WakeWordService must not reference sherpa",
            !service.contains("sherpa", ignoreCase = true))
    }
}
