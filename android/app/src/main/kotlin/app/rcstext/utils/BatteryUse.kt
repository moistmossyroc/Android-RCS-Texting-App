package app.rcstext.utils

import android.content.Context
import android.os.health.HealthStats
import android.os.health.SystemHealthManager
import android.os.health.UidHealthStats
import java.util.Locale

/** What Android has counted for this app since the last full charge. [milliampHours] is 0 on phones that don't tell. */
data class BatteryUse(val onBatteryMs: Long, val awakeMs: Long, val workingMs: Long, val milliampHours: Double, val bytes: Long)

fun readBatteryUse(context: Context): BatteryUse? = runCatching {
    val counted = context.getSystemService(SystemHealthManager::class.java).takeMyUidSnapshot()
    fun number(key: Int) = if (counted.hasMeasurement(key)) counted.getMeasurement(key) else 0L
    val power = number(UidHealthStats.MEASUREMENT_CPU_POWER_MAMS) + number(UidHealthStats.MEASUREMENT_MOBILE_POWER_MAMS) + number(UidHealthStats.MEASUREMENT_WIFI_POWER_MAMS)
    BatteryUse(
        onBatteryMs = number(UidHealthStats.MEASUREMENT_REALTIME_BATTERY_MS),
        awakeMs = awakeTime(counted),
        workingMs = number(UidHealthStats.MEASUREMENT_USER_CPU_TIME_MS) + number(UidHealthStats.MEASUREMENT_SYSTEM_CPU_TIME_MS),
        milliampHours = power / 3_600_000.0,
        bytes = listOf(
            UidHealthStats.MEASUREMENT_MOBILE_RX_BYTES, UidHealthStats.MEASUREMENT_MOBILE_TX_BYTES, UidHealthStats.MEASUREMENT_WIFI_RX_BYTES, UidHealthStats.MEASUREMENT_WIFI_TX_BYTES,
        ).sumOf(::number),
    )
}.onFailure { EventLog.addError("reading the battery use", it) }.getOrNull()

private fun awakeTime(counted: HealthStats): Long =
    if (counted.hasTimers(UidHealthStats.TIMERS_WAKELOCKS_PARTIAL)) counted.getTimers(UidHealthStats.TIMERS_WAKELOCKS_PARTIAL).values.sumOf { it.time } else 0

fun describeBattery(use: BatteryUse, sizeOf: (Long) -> String): String = listOfNotNull(
    if (use.milliampHours >= 0.1) "%.1f mAh".format(Locale.US, use.milliampHours) else null,
    "kept the phone awake for ${durationOf(use.awakeMs)}", "worked for ${durationOf(use.workingMs)}", "moved ${sizeOf(use.bytes)} of data",
).joinToString(", ").replaceFirstChar { it.uppercase() } + "."
