package com.erictran.sleepsounds

import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

val UTC: ZoneId = ZoneId.of("UTC")
const val MINUTE = 60_000L
const val HOUR = 60 * MINUTE

fun at(text: String, zone: ZoneId = UTC) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

fun event(
    type: SoundType,
    startedAt: Long,
    durationMs: Long,
    file: File = File("clip_$startedAt.m4a"),
    bouts: List<Bout> = emptyList(),
) = SoundEvent(type, startedAt, durationMs, file, durationMs, peakDb = -20f, floorDb = -60f, count = 1, bouts = bouts)

fun night(startedAt: Long, durationMs: Long, events: List<SoundEvent> = emptyList(), tags: Set<String> = emptySet()) =
    Night("night", File("night"), startedAt, startedAt + durationMs, durationMs, emptyList(), events, 0, tags = tags)
