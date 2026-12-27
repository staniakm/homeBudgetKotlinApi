package com.example.demo.service

/** The Idempotency-Key was already used and the request cannot be answered with its result. */
class RequestKeyConflictException(message: String) : RuntimeException(message)
