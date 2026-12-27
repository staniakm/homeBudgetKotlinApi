package com.example.demo.service

/** Data of a public source which cannot be read or trusted. */
open class PublicDataException(message: String) : RuntimeException(message)

/** The source has no data at the address. */
class PublicDataNotFoundException(message: String) : PublicDataException(message)
