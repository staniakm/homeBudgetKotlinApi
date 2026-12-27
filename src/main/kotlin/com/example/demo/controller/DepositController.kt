package com.example.demo.controller

import com.example.demo.entity.CloseDepositRequest
import com.example.demo.entity.ClosedDeposit
import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.DepositDetails
import com.example.demo.entity.UpdateDepositRequest
import com.example.demo.service.DepositService
import com.example.demo.service.RequestKeyService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@CrossOrigin
@RequestMapping("/api/deposits")
@RestController
class DepositController(
    private val depositService: DepositService,
    private val requestKeyService: RequestKeyService
) {

    @GetMapping
    fun getDeposits(): ResponseEntity<List<DepositDetails>> =
        ResponseEntity.ok(depositService.findAll().map(depositService::withProfit))

    @GetMapping("/closed")
    fun getClosedDeposits(): ResponseEntity<List<ClosedDeposit>> = ResponseEntity.ok(depositService.findClosed())

    @PostMapping
    fun createDeposit(
        @RequestBody request: CreateDepositRequest,
        @RequestHeader("Idempotency-Key", required = false) key: String?
    ): ResponseEntity<DepositDetails> =
        ResponseEntity.ok(depositService.withProfit(requestKeyService.createDeposit(key, request)))

    @PutMapping("/{id}")
    fun updateDeposit(@PathVariable id: Long, @RequestBody request: UpdateDepositRequest): ResponseEntity<DepositDetails> =
        ResponseEntity.ok(depositService.withProfit(depositService.updateAutoRenew(id, request)))

    @PostMapping("/{id}/close")
    fun closeDeposit(
        @PathVariable id: Long,
        @RequestBody(required = false) request: CloseDepositRequest?
    ): ResponseEntity<ClosedDeposit> = ResponseEntity.ok(depositService.close(id, request ?: CloseDepositRequest()))
}
