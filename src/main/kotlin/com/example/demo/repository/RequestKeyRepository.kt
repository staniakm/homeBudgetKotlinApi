package com.example.demo.repository

import com.example.demo.entity.RequestOperation
import com.example.demo.entity.SavedRequest
import org.springframework.stereotype.Repository

@Repository
class RequestKeyRepository(private val helper: RepositoryHelper) {

    /** False when the key is already taken. */
    fun reserve(key: String, operation: RequestOperation, contentHash: String): Boolean =
        helper.updateJdbc(SqlQueries.RESERVE_REQUEST_KEY) {
            setString(1, key)
            setString(2, operation.name)
            setString(3, contentHash)
        } == 1

    fun find(key: String): SavedRequest? =
        helper.jdbcQueryGetFirst(SqlQueries.GET_REQUEST_KEY, { setString(1, key) }) { row, _ ->
            SavedRequest(
                RequestOperation.valueOf(row.getString("operation")),
                row.getString("content_hash"),
                row.getLong("object_id")
            )
        }

    fun complete(key: String, objectId: Long): Boolean =
        helper.updateJdbc(SqlQueries.COMPLETE_REQUEST_KEY) {
            setLong(1, objectId)
            setString(2, key)
        } == 1
}
