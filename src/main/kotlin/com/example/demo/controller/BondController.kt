package com.example.demo.controller

import com.example.demo.entity.Bond
import com.example.demo.entity.CreateBondRequest
import com.example.demo.service.BondService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@CrossOrigin
@RequestMapping("/api/bonds")
@RestController
class BondController(private val bondService: BondService) {

    @GetMapping
    fun getBonds(): ResponseEntity<List<Bond>> = ResponseEntity.ok(bondService.findAll())

    @PostMapping
    fun createBond(@RequestBody request: CreateBondRequest): ResponseEntity<Bond> =
        ResponseEntity.ok(bondService.create(request))
}
