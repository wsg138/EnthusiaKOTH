package net.badgersmc.ek.application

import java.util.UUID
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HillInvisibilityTest {
    private val player = UUID.randomUUID()
    private val held = HillInvisibility<String>()

    @Test fun `leaving restores original metadata and only unelapsed ticks once`() {
        held.save(player, "ambient II", 600, 100)
        assertEquals("ambient II" to 380, held.take(player, 320))
        assertNull(held.take(player, 321))
    }

    @Test fun `expiry and death never refund a potion`() {
        held.save(player, "short", 20, 10)
        assertNull(held.take(player, 30))
        held.save(player, "long", 500, 40)
        held.discard(player)
        assertNull(held.take(player, 41))
    }

    @Test fun `infinite duration and tick counter rollover are safe`() {
        held.save(player, "forever", -1, 0)
        assertEquals("forever" to -1, held.take(player, 5000))
        held.save(player, "finite", 100, Int.MAX_VALUE - 5)
        assertEquals("finite" to 90, held.take(player, Int.MIN_VALUE + 4))
    }
}
