package gg.neighbor.musedive.bridge

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The encoder from the "-mobile" model package aborts the process on its first chunk
 * (ONNX Reshape /downsample/Reshape_1, sherpa-onnx issue 4443). This pins the encoder
 * from the full package, which was run over 20 chunks before being committed.
 */
class WakeModelTest {
    @Test fun encoderIsTheOneThatRuns() {
        val model = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/assets/kws/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx") }
            .first { it.isFile }
        val hash = MessageDigest.getInstance("SHA-256").digest(model.readBytes())
            .joinToString("") { "%02x".format(it) }
        assertEquals("1e721676515bcd42a186979733981213c66c80db680e1cc582dfedf3be76e678", hash)
    }
}
