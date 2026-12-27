package com.example.demo.service

import java.net.URI

/** Reads a public file or API response. */
fun interface PublicDataClient {
    fun get(uri: URI): ByteArray
}
