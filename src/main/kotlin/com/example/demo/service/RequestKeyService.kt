package com.example.demo.service

import com.example.demo.entity.Bond
import com.example.demo.entity.ClosedBond
import com.example.demo.entity.CreateBondRequest
import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.Deposit
import com.example.demo.entity.RedeemBondRequest
import com.example.demo.entity.RequestOperation
import com.example.demo.repository.RequestKeyRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val KEY_FORMAT = Regex("[A-Za-z0-9_-]{16,100}")

/** Saves a request with an Idempotency-Key only once; without a key it just runs the operation. */
@Service
class RequestKeyService(
    private val requestKeyRepository: RequestKeyRepository,
    private val depositService: DepositService,
    private val bondService: BondService
) {

    @Transactional(transactionManager = "transactionManager")
    fun createDeposit(key: String?, request: CreateDepositRequest): Deposit {
        if (key == null) return depositService.create(request)
        return saveOnce(
            key, RequestOperation.DEPOSIT, RequestContent.hash(request),
            save = { depositService.create(request) }, idOf = { it.id }, find = depositService::findById
        )
    }

    @Transactional(transactionManager = "transactionManager")
    fun createBond(key: String?, request: CreateBondRequest): Bond {
        if (key == null) return bondService.create(request)
        return saveOnce(
            key, RequestOperation.BOND, RequestContent.hash(request),
            save = { bondService.create(request) }, idOf = { it.id }, find = bondService::findById
        )
    }

    @Transactional(transactionManager = "transactionManager")
    fun redeemBond(key: String?, id: Long, request: RedeemBondRequest): ClosedBond {
        if (key == null) return bondService.redeem(id, request)
        return saveOnce(
            key, RequestOperation.BOND_REDEMPTION, RequestContent.hash(id, request),
            save = { bondService.redeem(id, request) }, idOf = { it.redemptionId }, find = bondService::findRedemption
        )
    }

    // The key is reserved before anything else, so the lock order is always key, bond, account.
    // A failure of the operation rolls back the whole transaction, together with the key.
    private fun <T : Any> saveOnce(
        key: String,
        operation: RequestOperation,
        contentHash: String,
        save: () -> T,
        idOf: (T) -> Long,
        find: (Long) -> T?
    ): T {
        require(KEY_FORMAT.matches(key)) {
            "Idempotency-Key must have 16 to 100 letters, digits, hyphens or underscores"
        }

        if (requestKeyRepository.reserve(key, operation, contentHash)) {
            val created = save()
            check(requestKeyRepository.complete(key, idOf(created))) { "Request key was not completed" }
            return created
        }

        // A separate statement, so it sees a row committed while reserve was waiting for it.
        val saved = checkNotNull(requestKeyRepository.find(key)) { "Taken request key not found" }
        if (saved.operation != operation || saved.contentHash != contentHash) {
            throw RequestKeyConflictException("Idempotency-Key was already used for a different request")
        }
        return find(saved.objectId)
            ?: throw RequestKeyConflictException("The item saved with this Idempotency-Key was deleted")
    }
}
