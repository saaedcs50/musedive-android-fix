// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import java.io.ByteArrayOutputStream
import java.util.UUID

/** The multipart body of `POST /fs/upload`, field for field as MuseDive for iPhone sends it. */
class UploadForm private constructor(val contentType: String, val body: ByteArray) {
    companion object {
        fun build(
            path: String,
            data: ByteArray,
            filename: String,
            mimeType: String,
            boundary: String = "musedive-" + UUID.randomUUID().toString().replace("-", ""),
        ): UploadForm {
            val out = ByteArrayOutputStream(data.size + 512)
            fun text(s: String) = out.write(s.encodeToByteArray())
            fun field(name: String, value: String) =
                text("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
            field("path", path)
            field("overwrite", "true")
            field("create_parent", "true")
            text("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\nContent-Type: $mimeType\r\n\r\n")
            out.write(data)
            text("\r\n--$boundary--\r\n")
            return UploadForm("multipart/form-data; boundary=$boundary", out.toByteArray())
        }
    }
}
