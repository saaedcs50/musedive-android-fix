// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

/** Reads back the `/fs/upload` form that [UploadForm] builds: the target path and the file's bytes. */
object MultipartUpload {
    fun parse(contentType: String, body: ByteArray): Pair<String, ByteArray>? {
        val boundary = contentType.substringAfter("boundary=", "").ifEmpty { return null }
        val text = String(body, Charsets.ISO_8859_1)
        val path = Regex("name=\"path\"\r\n\r\n([^\r]*)\r\n").find(text)?.groupValues?.get(1) ?: return null
        val fileHeader = text.indexOf("name=\"file\"").takeIf { it >= 0 } ?: return null
        val start = text.indexOf("\r\n\r\n", fileHeader).takeIf { it >= 0 }?.plus(4) ?: return null
        val end = text.lastIndexOf("\r\n--$boundary--").takeIf { it >= start } ?: return null
        return path to body.copyOfRange(start, end)
    }
}
