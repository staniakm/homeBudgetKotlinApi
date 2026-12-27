package com.example.demo.controller

import com.example.demo.entity.BondDetails
import com.example.demo.entity.ClosedBond
import com.example.demo.entity.CreateBondRequest
import com.example.demo.entity.RedeemBondRequest
import com.example.demo.entity.UpdateBondRatesRequest
import com.example.demo.service.BondService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@CrossOrigin
@RequestMapping("/api/bonds")
@RestController
class BondController(private val bondService: BondService) {

    @GetMapping
    fun getBonds(): ResponseEntity<List<BondDetails>> =
        ResponseEntity.ok(bondService.findAll().map(bondService::withValuation))

    @GetMapping("/closed")
    fun getClosedBonds(): ResponseEntity<List<ClosedBond>> = ResponseEntity.ok(bondService.findClosed())

    @PostMapping
    fun createBond(@RequestBody request: CreateBondRequest): ResponseEntity<BondDetails> =
        ResponseEntity.ok(bondService.withValuation(bondService.create(request)))

    @PutMapping("/{id}/rates")
    fun updateRates(@PathVariable id: Long, @RequestBody request: UpdateBondRatesRequest): ResponseEntity<BondDetails> =
        ResponseEntity.ok(bondService.withValuation(bondService.updateRates(id, request)))

    @PostMapping("/{id}/redeem")
    fun redeemBond(@PathVariable id: Long, @RequestBody request: RedeemBondRequest): ResponseEntity<ClosedBond> =
        ResponseEntity.ok(bondService.redeem(id, request))

    @DeleteMapping("/{id}")
    fun deleteBond(@PathVariable id: Long): ResponseEntity<Unit> {
        bondService.delete(id)
        return ResponseEntity.ok().build()
    }
}
