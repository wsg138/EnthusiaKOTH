package net.badgersmc.ek.infrastructure.bukkit

import net.badgersmc.ek.config.ArenaConfig
import net.badgersmc.ek.config.EnthusiaKothConfig
import net.badgersmc.ek.domain.CaptureLeaveBehavior
import net.badgersmc.ek.domain.CaptureShape
import net.badgersmc.ek.domain.CaptureZone
import net.badgersmc.ek.domain.KothArena
import net.badgersmc.ek.domain.LockState
import net.badgersmc.ek.infrastructure.restriction.MaceRule
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.configuration.file.FileConfiguration
import org.bukkit.plugin.java.JavaPlugin
import java.time.ZoneId

internal val DEFAULT_KOTH_ZONE: ZoneId = ZoneId.of("America/New_York")

internal fun parseZoneId(value: String?, warning: (String) -> Unit): ZoneId {
    val configured = value?.trim().orEmpty().ifBlank { DEFAULT_KOTH_ZONE.id }
    return runCatching { ZoneId.of(configured) }.getOrElse {
        warning("EnthusiaKOTH: invalid general.timezone '$configured'; using ${DEFAULT_KOTH_ZONE.id}")
        DEFAULT_KOTH_ZONE
    }
}

class ConfigLoader(private val plugin: JavaPlugin) {
    fun load(): EnthusiaKothConfig {
        val config = plugin.config
        val zone = parseZoneId(config.getString("general.timezone"), plugin.logger::warning)
        val configVersion = config.getInt("config-version", 0)
        if (configVersion != 8) {
            plugin.logger.warning("EnthusiaKOTH: config-version is $configVersion; current version is 8. Review config.yml before production use.")
        }
        return EnthusiaKothConfig(
            configVersion = configVersion,
            conquestOvertime = boolean(config, "conquest-overtime.enabled", false),
            presenceScoring = config.contains("presence-scoring.enabled", true) && config.getBoolean("presence-scoring.enabled"),
            teamObjectives = config.getBoolean("team-objectives.enabled", false),
            guildPresence = boolean(config, "guild-presence.enabled", false),
            matchResolution = boolean(config, "match-resolution.enabled", false),
            maxConcurrentEvents = integer(config, "events.max-concurrent", 1).coerceIn(1, 16),
            seasonStart = config.getString("leaderboards.season-start")?.takeIf { it.isNotBlank() },
            serverFirstsEnabled = config.getBoolean("leaderboards.server-firsts", false),
            timezone = zone,
            manualStart = ManualStartConfigLoader.load(config),
            schedule = ScheduleConfigLoader.load(config, zone),
            flares = FlareConfigLoader.load(config),
            progressBar = ProgressBarConfigLoader.load(config),
            reminders = ReminderConfigLoader.load(config),
            arenas = ArenaConfigLoader.load(config),
            rewards = RewardConfigLoader.load(config),
            discord = DiscordConfigLoader.load(config),
            display = DisplayConfigLoader.load(config),
            rules = RulesConfigLoader.load(config),
            privateTesting = PrivateTestingConfigLoader.load(config),
            locks = LockConfigLoader.load(config),
            captureNotificationRegions = if (config.contains("notifications.capture-regions"))
                strings(config, "notifications.capture-regions").map(String::trim).filter(String::isNotEmpty).distinct()
                else listOf("spawn", "warzone", "market"),
            captureSounds = CaptureSoundConfigLoader.load(config),
            arenaBuild = net.badgersmc.ek.config.ArenaBuildConfig(
                enabled = boolean(config, "arena-build.enabled", true),
                buildSeconds = integer(config, "arena-build.build-seconds", 4).coerceIn(1, 60),
                teardownSeconds = integer(config, "arena-build.teardown-seconds", 3).coerceIn(1, 60),
                previewSeconds = integer(config, "arena-build.preview-seconds", 10).coerceIn(1, 300),
                below = integer(config, "arena-build.below", 8).coerceIn(0, 128),
                above = integer(config, "arena-build.above", 24).coerceIn(0, 256),
                margin = integer(config, "arena-build.margin", 16).coerceIn(0, 128),
                maxBlocks = integer(config, "arena-build.max-blocks", 20_000).coerceIn(1, 500_000),
                maxScanBlocks = integer(config, "arena-build.max-scan-blocks", 2_000_000).toLong().coerceIn(1, 20_000_000),
                victoryHoldSeconds = integer(config, "arena-build.victory-hold-seconds", 8).coerceIn(0, 120),
            ),
            fairness = net.badgersmc.ek.config.FairnessConfig(
                contributorMinimumPercent = decimal(config, "fairness.contributor-minimum-percent", 10.0).let { if (it.isFinite()) it.coerceIn(0.0, 100.0) else 10.0 },
                starterCooldownSeconds = integer(config, "fairness.starter-cooldown-seconds", 0).coerceAtLeast(0),
                minimumOnlineTeams = integer(config, "fairness.minimum-online-teams", 0).coerceAtLeast(0),
                minimumParticipatingTeams = integer(config, "fairness.minimum-participating-teams", 0).coerceAtLeast(0),
            ),
            followWarzoneCombat = boolean(config, "combat.follow-warzone-rotation", true),
            rewardProtection = net.badgersmc.ek.application.RewardProtectionConfig(
                enabled = boolean(config, "reward-protection.enabled", false),
                requireOpposition = boolean(config, "reward-protection.require-opposition", true),
                allowUnopposedStandardWins = boolean(config, "reward-protection.allow-unopposed-standard-wins", false),
                minimumOppositionSeconds = integer(config, "reward-protection.minimum-opposition-seconds", 30).coerceAtLeast(1),
                minimumAccountAgeDays = integer(config, "reward-protection.minimum-account-age-days", 7).coerceAtLeast(0),
                minimumPlaytimeMinutes = integer(config, "reward-protection.minimum-playtime-minutes", 120).coerceAtLeast(0),
                maximumRecipientCommands = integer(config, "reward-protection.maximum-recipient-commands", 1).coerceIn(0, 100),
                repeatedOpponentWindowHours = integer(config, "reward-protection.repeated-opponent-window-hours", 24).coerceAtLeast(1),
                maximumRepeatedWins = integer(config, "reward-protection.maximum-repeated-wins", 2).coerceAtLeast(0),
            ),
        )
    }

    fun loadArenas(): Map<String, KothArena> {
        val cfg = load()
        return cfg.arenas.filterValues { it.enabled }.mapNotNull { (id, arenaConfig) ->
            val world = Bukkit.getWorld(arenaConfig.world) ?: run {
                plugin.logger.warning("EnthusiaKOTH: world '${arenaConfig.world}' not found for arena '$id'")
                return@mapNotNull null
            }
            val movingHalf = if (arenaConfig.family.equals("moving", true)) arenaConfig.movingSquareSize / 2.0 else arenaConfig.radius
            val footprint = arenaConfig.fixedFootprint()
            if (arenaConfig.captureFootprint != null && footprint == null) {
                plugin.logger.warning("EnthusiaKOTH: invalid or non-static capture-footprint for arena '$id'; skipping arena")
                return@mapNotNull null
            }
            val captureZone = CaptureZone(
                id = id,
                worldName = arenaConfig.world,
                corner1 = Location(world, arenaConfig.center.x - movingHalf, arenaConfig.center.y - arenaConfig.radius, arenaConfig.center.z - movingHalf),
                corner2 = Location(world, arenaConfig.center.x + movingHalf, arenaConfig.center.y + arenaConfig.radius, arenaConfig.center.z + movingHalf),
                radius = arenaConfig.radius,
                footprint = footprint,
                shape = CaptureShape.parse(arenaConfig.captureShape) ?: run {
                    plugin.logger.warning("EnthusiaKOTH: invalid capture-shape '${arenaConfig.captureShape}' for arena '$id'; using square")
                    CaptureShape.SQUARE
                },
            )
            val protectedRegion = CaptureZone(
                id = "${id}_protected",
                worldName = arenaConfig.world,
                corner1 = Location(world, arenaConfig.protectedRegion.corner1.x, arenaConfig.protectedRegion.corner1.y, arenaConfig.protectedRegion.corner1.z),
                corner2 = Location(world, arenaConfig.protectedRegion.corner2.x, arenaConfig.protectedRegion.corner2.y, arenaConfig.protectedRegion.corner2.z),
            )
            id to KothArena(
                id = id,
                family = arenaConfig.family,
                zone = captureZone,
                protectedRegion = protectedRegion,
                worldGuardRegion = arenaConfig.worldGuardRegion,
                durationSeconds = arenaConfig.durationSeconds.coerceAtLeast(1),
                captureSeconds = arenaConfig.captureSeconds.coerceAtLeast(1),
                leaveBehavior = runCatching { CaptureLeaveBehavior.valueOf(arenaConfig.leaveBehavior.uppercase()) }
                    .getOrElse {
                        plugin.logger.warning("EnthusiaKOTH: invalid leave-behavior '${arenaConfig.leaveBehavior}' for arena '$id'; using RESET")
                        CaptureLeaveBehavior.RESET
                    },
                decayPerSecond = arenaConfig.decayPerSecond.coerceAtLeast(0.0),
                movingSquareSize = arenaConfig.movingSquareSize.coerceAtLeast(0.1),
                movingSpeedBlocksPerSecond = arenaConfig.movingSpeedBlocksPerSecond.coerceAtLeast(0.0),
                ignoreFactions = arenaConfig.ignoreFactions,
                contestWhenMultipleCappers = arenaConfig.contestWhenMultipleCappers,
                alliesHelp = arenaConfig.alliesHelp,
                flaresMustBePlacedOnCap = arenaConfig.flaresMustBePlacedOnCap,
                schedule = arenaConfig.schedule,
                rewards = arenaConfig.rewards,
                chancedRewards = arenaConfig.chancedRewards,
                captureSpeedBonuses = arenaConfig.captureSpeedBonuses,
                keepInventory = arenaConfig.keepInventory,
                keepExperience = arenaConfig.keepExperience,
                rewardFamily = arenaConfig.rewardFamily,
                displayName = arenaConfig.displayName,
            )
        }.toMap()
    }

    fun reload() = plugin.reloadConfig()
}

private fun section(config: ConfigurationSection, path: String): ConfigurationSection? = config.getConfigurationSection(path)
private fun boolean(config: ConfigurationSection, path: String, default: Boolean): Boolean = if (config.contains(path)) config.getBoolean(path) else default
private fun integer(config: ConfigurationSection, path: String, default: Int): Int = if (config.contains(path)) config.getInt(path) else default
private fun decimal(config: ConfigurationSection, path: String, default: Double): Double = if (config.contains(path)) config.getDouble(path) else default
private fun string(config: ConfigurationSection, path: String, default: String): String = config.getString(path) ?: default
private fun strings(config: ConfigurationSection, path: String): List<String> = config.getStringList(path)

private fun position(config: ConfigurationSection, path: String, x: Double = 0.0, y: Double = 80.0, z: Double = 0.0) =
    section(config, path)?.let { point ->
        net.badgersmc.ek.config.PositionConfig(decimal(point, "x", x), decimal(point, "y", y), decimal(point, "z", z))
    } ?: net.badgersmc.ek.config.PositionConfig(x, y, z)

private object ManualStartConfigLoader {
    fun load(config: FileConfiguration) = net.badgersmc.ek.config.ManualStartConfig(
        enabled = boolean(config, "manual-start.enabled", true),
        basicCost = decimal(config, "manual-start.basic-cost", 0.0).coerceAtLeast(0.0),
        advancedCost = decimal(config, "manual-start.advanced-cost", 0.0).coerceAtLeast(0.0),
        delaySeconds = integer(config, "manual-start.delay-seconds", 0).coerceAtLeast(0),
    )
}

internal object ScheduleConfigLoader {
    fun load(config: FileConfiguration, zone: ZoneId) = net.badgersmc.ek.config.ScheduleConfig(
        enabled = boolean(config, "schedule.enabled", false),
        zone = zone,
        preStartWarningSeconds = integer(config, "schedule.pre-start-warning-seconds", 300).coerceAtLeast(0),
        times = strings(config, "schedule.times"),
        weekly = weeklySchedule(config, zone),
        blitz = net.badgersmc.ek.config.BlitzConfig(
            enabled = boolean(config, "schedule.blitz.enabled", false),
            days = if (config.contains("schedule.blitz.days")) strings(config, "schedule.blitz.days").mapNotNull { day ->
                runCatching { java.time.DayOfWeek.valueOf(day.trim().uppercase()) }.getOrNull()
            }.toSet() else setOf(java.time.DayOfWeek.SATURDAY, java.time.DayOfWeek.SUNDAY),
            startTimes = if (config.contains("schedule.blitz.start-times")) strings(config, "schedule.blitz.start-times") else listOf("18:00"),
            rounds = integer(config, "schedule.blitz.rounds", 4).coerceIn(1, 48),
            roundSeconds = integer(config, "schedule.blitz.round-seconds", 300).coerceIn(30, 7200),
            captureSeconds = integer(config, "schedule.blitz.capture-seconds", 60).coerceIn(5, 7200),
            breakSeconds = integer(config, "schedule.blitz.break-seconds", 60).coerceIn(0, 3600),
            arenas = strings(config, "schedule.blitz.arenas").map(String::trim).filter(String::isNotEmpty).distinct(),
        ),
    )
}

private object FlareConfigLoader {
    fun load(config: FileConfiguration) = net.badgersmc.ek.config.FlareConfig(
        enabled = boolean(config, "flares.enabled", true),
        item = net.badgersmc.ek.config.FlareItemConfig(
            material = string(config, "flares.item.material", "REDSTONE_TORCH"),
            name = string(config, "flares.item.name", "&c{KOTH} Koth Flare"),
            lore = strings(config, "flares.item.lore").ifEmpty { listOf("&7Right-Click to start a &c{KOTH} &7koth!") },
        ),
    )
}

private object ProgressBarConfigLoader {
    fun load(config: FileConfiguration) = net.badgersmc.ek.config.ProgressBarConfig(
        enabled = boolean(config, "progress-bar.enabled", true),
        length = integer(config, "progress-bar.length", 10).coerceIn(1, 100),
        character = string(config, "progress-bar.character", "|").ifEmpty { "|" },
    )
}

private object ReminderConfigLoader {
    fun load(config: FileConfiguration) = net.badgersmc.ek.config.ReminderConfig(
        enabled = boolean(config, "reminders.enabled", true),
        intervalSeconds = integer(config, "reminders.interval-seconds", 300).coerceAtLeast(1),
    )
}

internal object ArenaConfigLoader {
    fun load(config: FileConfiguration): Map<String, ArenaConfig> {
        val arenas = section(config, "arenas") ?: return emptyMap()
        return arenas.getKeys(false).associateWith { id ->
            val arena = arenas.getConfigurationSection(id) ?: return@associateWith ArenaConfig()
            ArenaConfig(
                enabled = boolean(arena, "enabled", true),
                family = string(arena, "family", "capture").lowercase(),
                world = string(arena, "world", "world"),
                center = position(arena, "center"),
                protectedRegion = net.badgersmc.ek.config.ProtectedRegionConfig(
                    corner1 = position(arena, "protected-region.corner-1", -32.0, -64.0, -32.0),
                    corner2 = position(arena, "protected-region.corner-2", 32.0, 320.0, 32.0),
                ),
                worldGuardRegion = arena.getString("worldguard-region")?.trim()?.takeIf { it.isNotEmpty() },
                radius = decimal(arena, "radius", 5.0).coerceAtLeast(0.1),
                durationSeconds = integer(arena, "duration-seconds", 900).coerceAtLeast(1),
                captureSeconds = integer(arena, "capture-seconds", 120).coerceAtLeast(1),
                leaveBehavior = string(arena, "leave-behavior", "RESET"),
                decayPerSecond = decimal(arena, "decay-per-second", 1.0).coerceAtLeast(0.0),
                movingSquareSize = decimal(arena, "square-size", 20.0).coerceAtLeast(0.1),
                movingSpeedBlocksPerSecond = decimal(arena, "speed-blocks-per-second", 1.0).coerceAtLeast(0.0),
                ignoreFactions = boolean(arena, "ignore-factions", false),
                contestWhenMultipleCappers = boolean(arena, "contest-when-multiple-cappers", true),
                alliesHelp = boolean(arena, "allies-help", false),
                captureShape = string(arena, "capture-shape", "square").trim().lowercase(),
                captureFootprint = if (arena.contains("capture-footprint")) arena.getList("capture-footprint").orEmpty() else null,
                flaresMustBePlacedOnCap = boolean(arena, "flares-must-be-placed-on-cap", true),
                schedule = strings(arena, "schedule"),
                rewards = strings(arena, "rewards"),
                chancedRewards = chancedRewards(arena, "chanced-rewards"),
                captureSpeedBonuses = if (config.getBoolean("team-objectives.enabled", false) &&
                    !arena.contains("capture-speed-bonuses", true) &&
                    string(arena, "family", "capture").lowercase() in setOf("capture", "conquest"))
                    captureBonuses(config, "conquest.capture-speed-bonuses")
                else captureBonuses(arena, "capture-speed-bonuses"),
                keepInventory = boolean(arena, "keep-inventory", false),
                keepExperience = boolean(arena, "keep-experience", true),
                displayName = try { net.badgersmc.ek.domain.ArenaName.parse(arena.getString("display-name")) }
                    catch (error: IllegalArgumentException) { throw IllegalArgumentException("Invalid arenas.$id.display-name: ${error.message}", error) },
                rewardFamily = arena.getString("reward-family")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
            )
        }
    }

    private fun chancedRewards(config: ConfigurationSection, path: String): Map<String, Double> {
        if (config.isList(path)) return config.getMapList(path).mapNotNull { row ->
            val command = row["command"] as? String ?: return@mapNotNull null
            val chance = (row["chance"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it in 0.0..100.0 } ?: return@mapNotNull null
            command to chance
        }.toMap()
        val values = section(config, path) ?: return emptyMap()
        return buildMap {
            // A chance such as "20.0" is split at its dot into a "20" section holding "0", so read the full nested key
            // back as the chance rather than taking only the top-level keys.
            values.getKeys(true).filterNot(values::isConfigurationSection).forEach { chanceText ->
                val command = values.getString(chanceText) ?: return@forEach
                val chance = chanceText.toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: return@forEach
                put(command, chance)
            }
        }
    }

    private fun captureBonuses(config: ConfigurationSection, path: String): Map<Int, Double> {
        val values = section(config, path) ?: return emptyMap()
        return buildMap {
            values.getKeys(false).forEach { countText ->
                val count = countText.toIntOrNull()?.takeIf { it > 0 } ?: return@forEach
                val multiplier = decimal(values, countText, 1.0).takeIf { it > 0.0 } ?: return@forEach
                put(count, multiplier)
            }
        }
    }
}

private object RewardConfigLoader {
    fun load(config: FileConfiguration): Map<String, net.badgersmc.ek.config.RewardConfig> {
        val rewards = section(config, "rewards") ?: return emptyMap()
        return rewards.getKeys(false).associateWith { family ->
            val values = rewards.getConfigurationSection(family)
            net.badgersmc.ek.config.RewardConfig(
                soloVaultMoney = values?.let { decimal(it, "solo-vault-money", 0.0) }?.coerceAtLeast(0.0) ?: 0.0,
                guildVaultMoney = values?.let { decimal(it, "guild-vault-money", 0.0) }?.coerceAtLeast(0.0) ?: 0.0,
            )
        }
    }
}

internal object DiscordConfigLoader {
    fun load(config: FileConfiguration) = net.badgersmc.ek.config.DiscordConfig(
        enabled = boolean(config, "discord.enabled", false),
        webhookUrl = string(config, "discord.webhook-url", ""),
        preStartPingMinutes = integer(config, "discord.pre-start-ping-minutes", 10).coerceAtLeast(0),
        liveUpdateSeconds = integer(config, "discord.live-update-seconds", 60).coerceAtLeast(1),
        startRoleId = embedString(config, "discord.start-role-id", "").trim().also {
            require(it.isEmpty() || it.matches(Regex("[1-9][0-9]{16,19}"))) { "discord.start-role-id must be blank or a quoted Discord role ID" }
        },
        embeds = net.badgersmc.ek.config.DiscordMessageType.entries.associateWith { type ->
            val defaults = net.badgersmc.ek.config.DiscordEmbedDefaults.templates.getValue(type)
            val path = "discord.embeds.${type.key}"
            require(!config.contains(path) || config.isConfigurationSection(path)) { "$path must be a mapping" }
            val colorText = embedString(config, "$path.color", "#%06X".format(defaults.color)).removePrefix("#")
            require(colorText.matches(Regex("[0-9a-fA-F]{6}"))) { "$path.color must be a six-digit hex color" }
            val fields = if (config.contains("$path.fields")) {
                val list = config.getList("$path.fields") ?: throw IllegalArgumentException("$path.fields must be a list")
                require(list.size <= 25) { "$path.fields must have at most 25 fields" }
                list.mapIndexed { index, value ->
                    val row = value as? Map<*, *> ?: throw IllegalArgumentException("$path.fields[$index] must be a mapping")
                    val name = row["name"] as? String ?: throw IllegalArgumentException("$path.fields[$index].name must be text")
                    val content = row["value"] as? String ?: throw IllegalArgumentException("$path.fields[$index].value must be text")
                    require(name.isNotBlank() && content.isNotBlank()) { "$path.fields[$index] must have a name and value" }
                    require(name.length <= 256 && content.length <= 1024) { "$path.fields[$index] exceeds Discord field limits" }
                    val inline = row["inline"] ?: false
                    require(inline is Boolean) { "$path.fields[$index].inline must be true or false" }
                    net.badgersmc.ek.config.DiscordEmbedField(name, content, inline)
                }
            } else defaults.fields
            val title = embedString(config, "$path.title", defaults.title)
            val description = embedString(config, "$path.description", defaults.description)
            require(title.isNotBlank() && title.length <= 256) { "$path.title must contain 1..256 characters" }
            require(description.length <= 4096) { "$path.description exceeds 4096 characters" }
            net.badgersmc.ek.config.DiscordEmbedTemplate(
                enabled = embedBoolean(config, "$path.enabled", defaults.enabled), title = title,
                description = description, color = colorText.toInt(16), fields = fields,
                timestamp = embedBoolean(config, "$path.timestamp", defaults.timestamp),
            )
        },
    )
    private fun embedString(config: FileConfiguration, path: String, default: String): String {
        require(!config.contains(path) || config.isString(path)) { "$path must be text" }
        return config.getString(path) ?: default
    }
    private fun embedBoolean(config: FileConfiguration, path: String, default: Boolean): Boolean {
        require(!config.contains(path) || config.isBoolean(path)) { "$path must be true or false" }
        return if (config.contains(path)) config.getBoolean(path) else default
    }
}

private object PrivateTestingConfigLoader {
    fun load(config: FileConfiguration) = net.badgersmc.ek.config.PrivateTestingConfig(
        lobbySeconds = integer(config, "private-testing.lobby-seconds", 0).coerceAtLeast(0),
        quickMatchDurationSeconds = integer(config, "private-testing.quick-match-duration-seconds", 120).coerceAtLeast(1),
        quickCaptureSeconds = integer(config, "private-testing.quick-capture-seconds", 15).coerceAtLeast(1),
        showObjectiveParticles = boolean(config, "private-testing.show-objective-particles", true),
    )
}

private object LockConfigLoader {
    fun load(config: FileConfiguration) = net.badgersmc.ek.config.LockConfig(
        state = runCatching { LockState.valueOf(string(config, "locks.state", "UNLOCKED").uppercase()) }.getOrDefault(LockState.UNLOCKED),
    )
}

private object DisplayConfigLoader {
    fun load(config: FileConfiguration) = net.badgersmc.ek.config.DisplayConfig(
        zoneBorder = boolean(config, "display.zone-border", true),
        bossbar = boolean(config, "display.bossbar", true), actionbar = boolean(config, "display.actionbar", true),
        hologram = boolean(config, "display.hologram", false), scoreboard = boolean(config, "display.scoreboard", false),
        movingFloor = boolean(config, "display.moving-floor", true),
        startTitle = boolean(config, "display.start-title", true),
        startEffects = boolean(config, "display.start-effects", true),
        championBanners = boolean(config, "display.champion-banners", true),
        bossbarColor = string(config, "display.bossbar-color", "RED"), bossbarOverlay = string(config, "display.bossbar-overlay", "PROGRESS"),
        bossbarTitle = string(config, "display.bossbar-title", ""),
    )
}

private object RulesConfigLoader {
    fun load(config: FileConfiguration) = net.badgersmc.ek.config.FamilyRulesConfig(
        rules = mapOf(
            "capture" to ruleSet(config, "rules.defaults.capture"),
            "score" to ruleSet(config, "rules.defaults.score"),
            "moving" to ruleSet(config, "rules.defaults.moving"),
            "conquest" to ruleSet(config, "rules.defaults.conquest"),
        ),
    )

    private fun ruleSet(config: FileConfiguration, path: String): net.badgersmc.ek.infrastructure.restriction.RuleSet {
        val values = section(config, path) ?: return net.badgersmc.ek.infrastructure.restriction.RuleSet.PERMISSIVE
        return net.badgersmc.ek.infrastructure.restriction.RuleSet(
            elytraAllowed = boolean(values, "elytra", true),
            maceRule = runCatching { MaceRule.valueOf(string(values, "mace", "FULLY_ALLOWED").uppercase()) }
                .getOrDefault(MaceRule.FULLY_ALLOWED),
            spearAllowed = boolean(values, "spear", true),
            enderPearlAllowed = boolean(values, "ender-pearl", true),
            windChargeAllowed = boolean(values, "wind-charge", true),
            maceCooldownSeconds = integer(values, "mace-cooldown-seconds", 0).coerceAtLeast(0),
            spearCooldownSeconds = integer(values, "spear-cooldown-seconds", 0).coerceAtLeast(0),
            enderPearlCooldownSeconds = integer(values, "ender-pearl-cooldown-seconds", 0).coerceAtLeast(0),
            windChargeCooldownSeconds = integer(values, "wind-charge-cooldown-seconds", 0).coerceAtLeast(0),
        )
    }
}

/** Empty sound names intentionally disable a specific cue. */
internal object CaptureSoundConfigLoader {
    fun load(config: ConfigurationSection): net.badgersmc.ek.config.CaptureSoundsConfig {
        val defaults = net.badgersmc.ek.config.CaptureSoundsConfig()
        fun cue(path: String, fallback: net.badgersmc.ek.config.SoundCueConfig): net.badgersmc.ek.config.SoundCueConfig {
            val name = config.getString("sounds.$path.sound", fallback.sound)?.trim() ?: fallback.sound
            fun bounded(key: String, default: Float, min: Double, max: Double): Float {
                val value = decimal(config, "sounds.$path.$key", default.toDouble())
                return if (value.isFinite()) value.coerceIn(min, max).toFloat() else default
            }
            return net.badgersmc.ek.config.SoundCueConfig(
                if (name.isBlank() || name.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+"))) name else "",
                bounded("volume", fallback.volume, 0.0, 1.0), bounded("pitch", fallback.pitch, 0.5, 2.0),
                if (path == "lost") 0L else integer(config, "sounds.$path.delay-ticks", fallback.delayTicks.toInt()).coerceIn(0, 100).toLong(),
            )
        }
        return net.badgersmc.ek.config.CaptureSoundsConfig(
            enabled = boolean(config, "sounds.enabled", defaults.enabled),
            cooldownSeconds = integer(config, "sounds.control-cooldown-seconds", defaults.cooldownSeconds).coerceIn(0, 300),
            capture = cue("capture", defaults.capture), captureAccent = cue("capture-accent", defaults.captureAccent),
            captureAccent2 = cue("capture-accent-2", defaults.captureAccent2), captureAccent3 = cue("capture-accent-3", defaults.captureAccent3),
            lost = cue("lost", defaults.lost), win = cue("win", defaults.win),
            winAccent = cue("win-accent", defaults.winAccent), winAccent2 = cue("win-accent-2", defaults.winAccent2),
            winAccent3 = cue("win-accent-3", defaults.winAccent3),
            // A missing list keeps the default victory sound; an empty one goes back to the four win slots.
            victory = if (!config.contains("sounds.victory")) defaults.victory
                else config.getMapList("sounds.victory").take(MAX_VICTORY_NOTES).mapNotNull(::victoryNote),
        )
    }

    private const val MAX_VICTORY_NOTES = 32

    /** One note of sounds.victory. A note with an invalid sound or no volume is dropped. */
    private fun victoryNote(raw: Map<*, *>): net.badgersmc.ek.config.SoundCueConfig? {
        val name = (raw["sound"] as? String)?.trim().orEmpty()
        if (!name.matches(Regex("[a-z0-9_.-]+:[a-z0-9_./-]+"))) return null
        fun bounded(key: String, default: Double, min: Double, max: Double): Float =
            ((raw[key] as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: default).coerceIn(min, max).toFloat()
        val volume = bounded("volume", 0.5, 0.0, 1.0)
        if (volume <= 0f) return null
        val delay = ((raw["delay-ticks"] as? Number)?.toLong() ?: 0L).coerceIn(0L, 100L)
        return net.badgersmc.ek.config.SoundCueConfig(name, volume, bounded("pitch", 1.0, 0.5, 2.0), delay)
    }
}
