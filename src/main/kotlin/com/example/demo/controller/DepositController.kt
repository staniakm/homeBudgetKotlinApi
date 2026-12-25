package com.example.demo.controller

import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.DepositDetails
import com.example.demo.service.DepositService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@CrossOrigin
@RequestMapping("/api/deposits")
@RestController
class DepositController(private val depositService: DepositService) {

    @GetMapping
    fun getDeposits(): ResponseEntity<List<DepositDetails>> =
        ResponseEntity.ok(depositService.findAll().map(depositService::withProfit))

    @PostMapping
    fun createDeposit(@RequestBody request: CreateDepositRequest): ResponseEntity<DepositDetails> =
        ResponseEntity.ok(depositService.withProfit(depositService.create(request)))
}
