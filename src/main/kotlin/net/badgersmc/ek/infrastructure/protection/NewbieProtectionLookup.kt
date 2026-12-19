package net.badgersmc.ek.infrastructure.protection

import org.bukkit.plugin.Plugin
import java.lang.reflect.Method
import java.util.UUID

enum class NewbieProtectionState { ACTIVE, INACTIVE, UNAVAILABLE }

/** Reads osNewbie's own live protection state, not playtime or a localized placeholder. */
class NewbieProtectionLookup(
    private val provider: () -> Plugin?,
    private val warn: (String) -> Unit,
) {
    private var providerClass: Class<*>? = null
    private var checkMethod: Method? = null
    private var warned = false

    fun state(id: UUID): NewbieProtectionState {
        // osNewbie is optional on installations without newcomer protection.
        val plugin = provider() ?: return NewbieProtectionState.INACTIVE
        if (!plugin.isEnabled) return unavailable()
        val type = plugin.javaClass
        if (providerClass !== type) {
            providerClass = type
            checkMethod = runCatching { type.getMethod("isProtected", UUID::class.java) }.getOrNull()
        }
        val active = runCatching { checkMethod?.invoke(plugin, id) as? Boolean }.getOrNull()
            ?: return unavailable()
        warned = false
        return if (active) NewbieProtectionState.ACTIVE else NewbieProtectionState.INACTIVE
    }

    private fun unavailable(): NewbieProtectionState {
        if (!warned) {
            warn("Cannot verify osNewbie protection; capture point entry is paused until protection can be checked.")
            warned = true
        }
        return NewbieProtectionState.UNAVAILABLE
    }
}
