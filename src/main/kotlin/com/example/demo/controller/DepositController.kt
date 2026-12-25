package com.example.demo.controller

import com.example.demo.entity.CreateDepositRequest
import com.example.demo.entity.Deposit
import com.example.demo.service.DepositService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@CrossOrigin
@RequestMapping("/api/deposits")
@RestController
class DepositController(private val depositService: DepositService) {

    @GetMapping
    fun getDeposits(): ResponseEntity<List<Deposit>> = ResponseEntity.ok(depositService.findAll())

    @PostMapping
    fun createDeposit(@RequestBody request: CreateDepositRequest): ResponseEntity<Deposit> =
        ResponseEntity.ok(depositService.create(request))
}
