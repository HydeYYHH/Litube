package com.hhst.youtubelite.extractor

import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.GZIPOutputStream

/** Known-payload reference matching NanoHTTPD2.3.1's default encoding; never a claimed wire observation. */
internal fun expectedNanoEncodedBodyBytes(mime:String,body:ByteArray,acceptEncoding:String):Long {
    val type=mime.lowercase(Locale.ROOT)
    if(!acceptEncoding.contains("gzip") || !(type.contains("text/")||type.contains("/json")))return body.size.toLong()
    return ByteArrayOutputStream().use {out ->
        GZIPOutputStream(out).use {it.write(body)}
        out.size().toLong()
    }
}
