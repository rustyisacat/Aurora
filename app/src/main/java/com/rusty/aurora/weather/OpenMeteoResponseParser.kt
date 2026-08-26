package com.rusty.aurora.weather

import kotlinx.serialization.json.Json
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * Pure JSON -> WeatherSnapshot conversion, kept separate from [OpenMeteoClient]
 * so malformed/unexpected response shapes can be exercised in a unit test
 * without any real network call.
 */
internal object OpenMeteoResponseParser {

    private val json = Json { ignoreUnknownKeys = true }

    // Below this, "might rain" isn't worth an umbrella nudge - Open-Meteo's
    // hourly probabilities are frequently in the 10-30% range for a mostly
    // dry day, and a warning that fires half the time trains you to ignore it.
    private const val RAIN_PROBABILITY_THRESHOLD = 50

    // How far ahead findRainStartingSoon() looks - beyond this, rainExpectedAt
    // (today's hourly forecast) already covers it; this field is only meant
    // for "grab an umbrella before you walk out the door right now."
    private const val RAIN_STARTING_SOON_WINDOW_MINUTES = 120

    fun parse(rawJson: String): WeatherSnapshot {
        val response = json.decodeFromString(OpenMeteoResponse.serializer(), rawJson)
        return WeatherSnapshot(
            temperature = response.current.temperature.roundToInt(),
            condition = WeatherConditionMapper.toCondition(response.current.weatherCode),
            high = response.daily.high.first().roundToInt(),
            low = response.daily.low.first().roundToInt(),
            timezone = response.timezone,
            sunrise = response.daily.sunrise.firstOrNull()?.let(::extractTimeOfDay),
            sunset = response.daily.sunset.firstOrNull()?.let(::extractTimeOfDay),
            rainExpectedAt = findRainExpectedAt(response),
            precipitationProbability = findTodayMaxPrecipitationProbability(response),
            rainStartsInMinutes = findRainStartingSoon(response),
            feelsLike = response.current.feelsLike?.roundToInt(),
            windSpeedMph = response.current.windSpeed?.roundToInt(),
            humidityPercent = response.current.humidity,
            uvIndex = response.current.uvIndex?.roundToInt(),
            dailyForecast = buildDailyForecast(response.daily)
        )
    }

    /** Today plus whatever additional days the response's daily block
     *  includes (see WeatherConfig.FORECAST_DAYS) - zips time/high/low/
     *  weatherCode by index, stopping at the shortest of the four in case
     *  Open-Meteo ever returns mismatched lengths. */
    private fun buildDailyForecast(daily: OpenMeteoResponse.DailyBlock): List<DailyForecastEntry> {
        val count = minOf(daily.time.size, daily.high.size, daily.low.size, daily.weatherCode.size)
        return (0 until count).map { i ->
            DailyForecastEntry(
                date = daily.time[i],
                high = daily.high[i].roundToInt(),
                low = daily.low[i].roundToInt(),
                condition = WeatherConditionMapper.toCondition(daily.weatherCode[i])
            )
        }
    }

    /** "2026-07-27T06:15" -> "06:15" */
    private fun extractTimeOfDay(isoDateTime: String): String? =
        isoDateTime.substringAfter('T', missingDelimiterValue = "").ifEmpty { null }

    /** First hour from now through the end of today whose precipitation
     *  probability clears [RAIN_PROBABILITY_THRESHOLD] - null if none does.
     *  ISO 8601 datetime strings sort chronologically as plain strings, so
     *  this needs no date parsing to compare against [current time][isoNow].
     *  Explicitly bounded to today's date prefix - now that the request
     *  covers several forecast days (see WeatherConfig.FORECAST_DAYS), the
     *  hourly array spans more than just today, and this is meant to stay
     *  a same-day "bring an umbrella" nudge, not a several-days-out one. */
    private fun findRainExpectedAt(response: OpenMeteoResponse): String? {
        val isoNow = response.current.time
        val today = isoNow.substringBefore('T')
        val hourly = response.hourly
        for (i in hourly.time.indices) {
            val hour = hourly.time[i]
            if (!hour.startsWith(today)) continue
            if (hour < isoNow) continue
            val probability = hourly.precipitationProbability.getOrNull(i) ?: continue
            if (probability >= RAIN_PROBABILITY_THRESHOLD) return extractTimeOfDay(hour)
        }
        return null
    }

    /** Minutes from now until the first upcoming 15-minute interval (within
     *  [RAIN_STARTING_SOON_WINDOW_MINUTES]) whose precipitation probability
     *  clears the threshold - null if none does. Unlike [findRainExpectedAt],
     *  this parses actual datetimes (rather than comparing ISO strings) since
     *  it needs a minute count, not just a chronological ordering; the
     *  minutely_15 array is already sorted ascending, so once an entry falls
     *  outside the window every later one does too. */
    private fun findRainStartingSoon(response: OpenMeteoResponse): Int? {
        val isoNow = response.current.time
        if (isoNow.isEmpty()) return null
        val now = runCatching { LocalDateTime.parse(isoNow) }.getOrNull() ?: return null

        val minutely = response.minutely15
        for (i in minutely.time.indices) {
            val time = runCatching { LocalDateTime.parse(minutely.time[i]) }.getOrNull() ?: continue
            if (time.isBefore(now)) continue
            val minutesUntil = ChronoUnit.MINUTES.between(now, time)
            if (minutesUntil > RAIN_STARTING_SOON_WINDOW_MINUTES) break
            val probability = minutely.precipitationProbability.getOrNull(i) ?: continue
            if (probability >= RAIN_PROBABILITY_THRESHOLD) return minutesUntil.toInt()
        }
        return null
    }

    /** Highest hourly probability from now through the end of today - same
     *  today-only bounding as [findRainExpectedAt], just reported as the
     *  peak number rather than a threshold-crossing time. */
    private fun findTodayMaxPrecipitationProbability(response: OpenMeteoResponse): Int? {
        val isoNow = response.current.time
        val today = isoNow.substringBefore('T')
        val hourly = response.hourly
        var max: Int? = null
        for (i in hourly.time.indices) {
            val hour = hourly.time[i]
            if (!hour.startsWith(today)) continue
            if (hour < isoNow) continue
            val probability = hourly.precipitationProbability.getOrNull(i) ?: continue
            if (max == null || probability > max) max = probability
        }
        return max
    }
}
