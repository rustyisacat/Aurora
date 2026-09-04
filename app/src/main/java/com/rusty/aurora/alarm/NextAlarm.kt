package com.rusty.aurora.alarm

import kotlinx.serialization.Serializable

@Serializable
data class NextAlarm(
    val time: String,
    val enabled: Boolean,
    // Real epoch trigger time, alongside the already-formatted [time] - a
    // client showing this on a specific day (not just "at some point") needs
    // the actual date, which "HH:mm" alone can't provide once the alarm is
    // more than a day out.
    val triggerAtMillis: Long
)
