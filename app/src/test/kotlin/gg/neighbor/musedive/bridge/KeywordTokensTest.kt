package gg.neighbor.musedive.bridge

import java.io.File
import org.junit.Test
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse

/** Every keyword token must exist in the model vocabulary, or sherpa-onnx can crash the app. */
class KeywordTokensTest {
    @Test fun keywordTokensExistInModelVocabulary() {
        val dir = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/assets/kws") }
            .first { it.isDirectory }
        val vocab = File(dir, "tokens.txt").readLines(Charsets.UTF_8)
            .mapNotNull { it.substringBeforeLast(' ', "").takeIf { s -> s.isNotEmpty() } }.toSet()
        assertTrue(vocab.isNotEmpty())
        File(dir, "keywords.txt").readLines(Charsets.UTF_8).filter { it.isNotBlank() }.forEach { line ->
            line.substringBefore(':').trim().split(Regex("\\s+")).forEach { token ->
                assertTrue("keyword token '$token' is not in tokens.txt (line: $line)", token in vocab)
            }
        }
    }

    /** Bare "LANA" must never return: saying the name in ordinary speech
     *  (even dictating to Muse) reopened Muse and killed the recording. */
    @Test fun noBareLanaKeyword() {
        val dir = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/assets/kws") }
            .first { it.isDirectory }
        File(dir, "keywords.txt").readLines(Charsets.UTF_8).filter { it.isNotBlank() }.forEach { line ->
            val tokens = line.substringBefore(':').trim().split(Regex("\\s+"))
            assertFalse("bare LANA keyword line must not ship: $line",
                tokens == listOf("▁LA", "N", "A"))
        }
    }
}
