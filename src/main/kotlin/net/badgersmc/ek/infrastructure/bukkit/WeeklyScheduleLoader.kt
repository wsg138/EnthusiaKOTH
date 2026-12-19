package net.badgersmc.ek.infrastructure.bukkit

import net.badgersmc.ek.config.BlitzRule
import net.badgersmc.ek.config.WeeklySchedule
import net.badgersmc.ek.domain.TeamMode
import org.bukkit.configuration.file.FileConfiguration
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Strict only when opted in; never fall back to the additive calendar on a malformed weekly profile. */
internal fun weeklySchedule(config: FileConfiguration, zone: ZoneId): WeeklySchedule? {
    val section = "schedule.weekly"
    if (!config.contains(section)) return null
    require(config.isConfigurationSection(section) && config.isBoolean("$section.enabled")) {
        "$section.enabled must be true or false"
    }
    if (!config.getBoolean("$section.enabled")) return null
    require(config.getBoolean("schedule.blitz.enabled")) { "Weekly rotation requires schedule.blitz.enabled" }
    require(config.getString("general.timezone")?.trim()?.let { ZoneId.of(it) } == zone) {
        "Weekly rotation requires an explicit, valid general.timezone"
    }
    fun entries(path: String): List<String> {
        val list = config.getList(path).orEmpty()
        require(list.isNotEmpty() && list.all { it is String && it.isNotBlank() }) {
            "$path must list explicit values; wildcard rotation is not supported"
        }
        val clean = list.map { it.toString().trim() }
        require(clean.toSet().size == clean.size) { "Duplicate entries in $path" }
        return clean
    }
    val days = entries("schedule.blitz.days").map { DayOfWeek.valueOf(it.uppercase()) }.toSet()
    val times = entries("$section.times").map {
        require(it.matches(Regex("""\d{2}:\d{2}"""))) { "$section.times must use quoted HH:mm" }
        LocalTime.parse(it)
    }.sorted()
    fun cutoff(key: String): Instant {
        val raw = requireNotNull(config.getString("$section.$key")) { "Missing $section.$key" }
        val wall = LocalDateTime.parse(raw.trim())
        require(wall.toLocalTime() in times) { "$key must coincide with a weekly slot" }
        val offset = requireNotNull(zone.rules.getValidOffsets(wall).singleOrNull()) { "$key is a missing or ambiguous local time" }
        return wall.toInstant(offset)
    }
    val normal = cutoff("normal-from")
    val blitz = cutoff("blitz-from")
    require(normal < blitz && blitz.atZone(zone).dayOfWeek in days) {
        "blitz-from must be later than normal-from and land on a selected Blitz day"
    }
    val moving = "$section.allow-moving"
    require(!config.contains(moving) || config.isBoolean(moving)) { "$moving must be true or false" }
    val seedKey = "$section.normal-mode-seed"
    val seed = config.get(seedKey)?.let {
        require(it is Int || it is Long) { "$seedKey must be an integer" }
        config.getLong(seedKey)
    }
    val rotationKey = "$section.blitz-rotation"
    val fromKey = "$section.blitz-rotation-from"
    require(config.contains(rotationKey) == config.contains(fromKey)) {
        "$rotationKey and $fromKey must be configured together"
    }
    val roundPlans = config.getConfigurationSection(rotationKey)?.let { section ->
        val keys = section.getKeys(false)
        require(keys == days.map { it.name.lowercase() }.toSet()) {
            "$rotationKey needs exactly the configured Blitz weekdays (lowercase)"
        }
        days.associateWith { day ->
            val key = "$rotationKey.${day.name.lowercase()}"
            val rounds = config.getList(key).orEmpty()
            require(rounds.size == config.getInt("schedule.blitz.rounds", 4).coerceIn(1, 48) &&
                rounds.all { it is String }) { "$key must contain one explicit rule per round" }
            rounds.map { BlitzRule.valueOf(it.toString().trim().uppercase()) }
        }
    }.orEmpty()
    val rotationFrom = if (config.contains(fromKey)) {
        val date = config.getString(fromKey)?.takeIf { config.isString(fromKey) }
        requireNotNull(date?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }) {
            "$fromKey must be a quoted yyyy-MM-dd date"
        }
    } else null
    require(!config.contains(rotationKey) || roundPlans.isNotEmpty() && rotationFrom != null &&
        rotationFrom >= blitz.atZone(zone).toLocalDate() && rotationFrom.dayOfWeek in days) {
        "$fromKey must be a Blitz date on or after the original launch"
    }
    val profile = WeeklySchedule(normal, blitz, times, entries("$section.normal-arenas"), config.getBoolean(moving),
        normalModeSeed = seed, blitzRotationFrom = rotationFrom, blitzRotation = roundPlans)
    val arenas = ArenaConfigLoader.load(config)
    if (seed != null) {
        val venue = profile.normalArenas.singleOrNull()?.let(arenas::get)
        require(venue != null && !venue.ignoreFactions && venue.family.equals("conquest", true)) {
            "$seedKey requires one regular Conquest arena with guilds enabled"
        }
    }
    val rotation = entries("schedule.blitz.arenas")
    (profile.normalArenas + rotation).forEach { id ->
        val arena = arenas[id]
        require(arena != null && arena.enabled && profile.permits(id, arena.family)) {
            "Weekly roster arena '$id' is missing, disabled or held"
        }
        require(arena.captureFootprint == null || arena.fixedFootprint() != null) {
            "Weekly roster arena '$id' has an invalid or non-static capture-footprint"
        }
    }
    if (roundPlans.isNotEmpty()) {
        require(config.getBoolean("match-resolution.enabled")) { "$rotationKey requires objective resolution" }
        require(rotation.all { id ->
            val arena = arenas.getValue(id)
            !arena.ignoreFactions && arena.family.lowercase() in setOf("conquest", "capture")
        }) { "$rotationKey requires static capture/conquest venues with both team modes" }
    }
    val locations = rotation.map { id ->
        val venue = arenas.getValue(id)
        val center = venue.center
        require(venue.world.isNotBlank() && center.x.isFinite() && center.y.isFinite() && center.z.isFinite()) {
            "Blitz arena '$id' must have a valid world and center"
        }
        venue.world to listOf(center.x, center.y, center.z).map { kotlin.math.floor(it).toInt() }
    }
    require(locations.toSet().size == locations.size) { "Different Blitz arena IDs must use different capture locations" }
    val seconds = config.getInt("schedule.blitz.round-seconds", 300).coerceIn(30, 7200).toLong() +
        config.getInt("schedule.blitz.break-seconds", 60).coerceIn(0, 3600)
    val span = seconds * config.getInt("schedule.blitz.rounds", 4).coerceIn(1, 48)
    times.forEachIndexed { index, time ->
        val end = times.getOrNull(index + 1)?.toSecondOfDay() ?: 86400
        require(time.toSecondOfDay() + span <= end) { "Blitz would overlap another slot or local midnight" }
    }
    val key = "$section.blitz-pioneer-mode"
    if (!config.contains(key)) return profile
    val setting = requireNotNull(config.getString(key)) { "$key must be OFF, SOLO or GUILD" }.trim().uppercase()
    if (setting == "OFF") return profile
    val mode = TeamMode.valueOf(setting)
    require(config.getBoolean("match-resolution.enabled") && config.getBoolean("reward-protection.enabled") &&
        config.getBoolean("reward-protection.require-opposition", true) &&
        config.getInt("reward-protection.minimum-opposition-seconds", 30) > 0) {
        "Blitz Pioneer requires objective resolution and verified opposition"
    }
    require(config.getInt("schedule.blitz.rounds", 4) in 2..48) {
        "Blitz Pioneer requires at least two rounds"
    }
    for (id in rotation) {
        val a = arenas.getValue(id)
        require(a.family.lowercase() in setOf("capture", "conquest", "score", "moving") &&
            !(mode == TeamMode.SOLO && a.family.equals("conquest", true)) &&
            !(mode == TeamMode.GUILD && a.ignoreFactions)) {
            "Blitz venue '$id' cannot support the configured $mode series"
        }
    }
    require(roundPlans.isEmpty() || roundPlans.values.any { plan -> plan.distinct().singleOrNull()?.team == mode }) {
        "$rotationKey must preserve at least one uniform $mode Pioneer series per week"
    }
    return profile.copy(pioneerMode = mode)
}
