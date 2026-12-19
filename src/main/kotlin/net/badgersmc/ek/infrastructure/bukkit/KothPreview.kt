package net.badgersmc.ek.infrastructure.bukkit

import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.enthusia.tags.TagService

/** Tags owns the private sample and its navigation guard. KOTH only rebuilds its own views. */
internal object KothPreview {
    fun tag(player: Player, id: String, resume: () -> Unit) {
        val service = tags() ?: return unavailable(player)
        play(player, service, 48L, resume) {
            val tag = service.registry.get(id) ?: return@play false
            if (!service.canSample(player, tag)) return@play false
            service.previewTags(player, listOf(tag))
            true
        }
    }

    fun cosmetic(player: Player, id: String, index: Int, resume: () -> Unit) {
        val service = tags() ?: return unavailable(player)
        play(player, service, 40L, resume) { service.previewKothCosmetic(player, id, index) }
    }

    fun guild(player: Player, id: String, resume: () -> Unit, show: (String) -> Unit) {
        val sample = {
            player.closeInventory()
            show(id)
            true
        }
        val service = tags()
        if (service == null) sample() else play(player, service, if (id == "dynasty") 57L else 40L, resume, sample)
    }

    // Resolve the optional API before constructing any lambda whose JVM signature needs it.
    private fun tags(): TagService? = try {
        Bukkit.getServicesManager().load(TagService::class.java)
    } catch (_: NoClassDefFoundError) { null }

    private fun unavailable(player: Player) {
        player.sendMessage(MenuStyle.text("Preview unavailable. Check your Tags and Cosmetics access."))
    }

    private fun play(player: Player, service: TagService, ticks: Long, resume: () -> Unit, sample: () -> Boolean) {
        var started = false
        var shown = false
        val play = Runnable {
            started = true
            shown = sample()
        }
        try {
            try {
                service.previewMenu(player, ticks, play, Runnable { if (shown) resume() })
            } catch (legacy: NoSuchMethodError) {
                // A rolling update with the old provider can still play, just not auto-return.
                if (started) throw legacy
                play.run()
            }
        } catch (_: LinkageError) {
            shown = false
        } catch (_: RuntimeException) {
            shown = false
        }
        if (!shown) unavailable(player)
    }
}
