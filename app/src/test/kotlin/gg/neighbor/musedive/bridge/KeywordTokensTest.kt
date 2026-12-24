package gg.neighbor.musedive.bridge

import java.io.File
import org.junit.Test
import org.junit.Assert.assertTrue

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
}
