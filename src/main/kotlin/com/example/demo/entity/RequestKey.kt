package com.example.demo.entity

/** The operation saved with an Idempotency-Key. */
enum class RequestOperation { DEPOSIT, BOND, BOND_REDEMPTION }

/** A committed request; [objectId] is the id of the deposit, bond or redemption it created. */
data class SavedRequest(val operation: RequestOperation, val contentHash: String, val objectId: Long)
