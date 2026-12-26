package com.example.demo.service

import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

@Component
class ClockProvider(private val clock: Clock = Clock.systemUTC()) : ClockProviderInterface {

    override fun getTime(): LocalDateTime {
        return LocalDateTime.ofInstant(clock.instant(), ZoneId.of("GMT+2"))
    }

    override fun getDate(): LocalDate {
        return LocalDate.ofInstant(clock.instant(), ZoneId.of("Europe/Warsaw"))
    }

    override val getDateFromMonth: (Long) -> LocalDate = { month ->
        getDate()
            .plusMonths(month)
    }}

interface ClockProviderInterface {
    fun getTime(): LocalDateTime
    fun getDate(): LocalDate
    val getDateFromMonth: (Long) -> LocalDate
}