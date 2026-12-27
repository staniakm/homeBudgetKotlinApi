package com.example.demo.service

/** Data of a public source which cannot be read or trusted. */
class PublicDataException(message: String) : RuntimeException(message)
