package net.badgersmc.ek.application

import net.badgersmc.ek.config.CaptureSoundsConfig
import net.badgersmc.ek.config.SoundCueConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KothSoundsTest {
    private val defaults = CaptureSoundsConfig()

    @Test fun `names and aliases resolve, anything else does not`() {
        assertEquals("victory", KothSounds.resolve("WIN"))
        assertEquals("start", KothSounds.resolve("opening"))
        assertEquals("lost", KothSounds.resolve("lost"))
        assertNull(KothSounds.resolve("defeat"))
        assertNull(KothSounds.resolve(null))
    }

    @Test fun `every named sound has notes with the defaults`() {
        KothSounds.NAMES.forEach { assertTrue(KothSounds.cue(it, defaults).isNotEmpty(), it) }
        assertEquals(KothSounds.OPENING, KothSounds.cue("start", defaults))
    }

    @Test fun `overtime preview is the exact in-match horn thunder and two falling bells`() {
        val notes = KothSounds.cue("overtime", defaults)
        assertEquals(KothSounds.OVERTIME, notes)
        assertTrue("overtime" in KothSounds.NAMES)
        assertEquals(listOf(
            SoundLayer("minecraft:item.goat_horn.sound.1", 0.75f, 0.8f),
            SoundLayer("minecraft:entity.lightning_bolt.thunder", 0.4f, 0.65f, 4),
            SoundLayer("minecraft:block.bell.use", 0.7f, 0.75f, 12),
            SoundLayer("minecraft:block.bell.use", 0.6f, 0.55f, 26),
        ), notes)
    }

    @Test fun `the victory sound is Triumph by default`() {
        assertEquals(KothSounds.cue("victory-triumph", defaults), KothSounds.cue("victory", defaults))
        assertEquals(11, KothSounds.cue("victory", defaults).size)
    }

    @Test fun `an empty victory list plays the older win slots in order and skips switched-off ones`() {
        val sounds = defaults.copy(victory = emptyList(), winAccent2 = SoundCueConfig("", 0f, 1f, 0), winAccent3 = SoundCueConfig("minecraft:x.y", 0f, 1f, 9))
        val notes = KothSounds.cue("victory", sounds)
        assertEquals(listOf(defaults.win.sound, defaults.winAccent.sound), notes.map { it.sound })
        assertEquals(listOf(0L, defaults.winAccent.delayTicks), notes.map { it.delayTicks })
    }

    @Test fun `every victory draft resolves and stays inside what the game can play`() {
        assertEquals(listOf("victory-triumph", "victory-coronation", "victory-storm", "victory-fireworks", "victory-ascension"), KothSounds.DRAFT_NAMES)
        KothSounds.DRAFT_NAMES.forEach { name ->
            assertEquals(name, KothSounds.resolve(name.uppercase()))
            val notes = KothSounds.cue(name, defaults)
            assertTrue(notes.isNotEmpty(), name)
            notes.forEach { note ->
                assertTrue(note.sound.matches(Regex("minecraft:[a-z0-9_.]+")), note.sound)
                assertTrue(note.pitch in 0.5f..2.0f && note.volume in 0.01f..1.0f && note.delayTicks in 0L..100L, "$name $note")
            }
        }
        assertNull(KothSounds.resolve("victory-nonsense"))
    }

    @Test fun `a sound with every note off is silent rather than unknown`() {
        val sounds = defaults.copy(lost = SoundCueConfig("", 0f, 1f))
        assertTrue(KothSounds.cue("lost", sounds).isEmpty())
        assertTrue(KothSounds.cue("nonsense", sounds).isEmpty())
    }
}
