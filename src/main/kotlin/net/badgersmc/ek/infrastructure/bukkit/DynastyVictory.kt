package net.badgersmc.ek.infrastructure.bukkit

import org.bukkit.Color
import org.bukkit.Particle
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitRunnable
import kotlin.math.cos
import kotlin.math.sin

internal object DynastyVictory {
    private val colors = listOf(0xA352FF, 0xFFCD45).map { Particle.DustOptions(Color.fromRGB(it),1.1f) }

    fun play(plugin: JavaPlugin, champion: Player, privatePreview: Boolean = false) {
        val origin = champion.location
        val world = champion.world
        val viewers = if (privatePreview) listOf(champion) else world.players.filter { it.location.distanceSquared(origin) <= 256 && it.canSee(champion) }.take(32)
        object : BukkitRunnable() {
            var tick = 0
            override fun run() {
                if (tick >= 56 || !champion.isOnline || champion.world != world ||
                    !world.isChunkLoaded(origin.blockX shr 4, origin.blockZ shr 4)) {
                    cancel()
                    return
                }
                for (viewer in viewers) {
                    if (!viewer.isOnline || viewer.world != world || !viewer.canSee(champion) ||
                        viewer.location.distanceSquared(origin) > 256) continue
                    if (tick < 36) colors.forEachIndexed { i, color ->
                        val angle = tick * 0.35 + i * Math.PI
                        val point = origin.clone().add(cos(angle),0.15 + tick * 0.09,sin(angle))
                        viewer.spawnParticle(Particle.DUST,point,1,0.0,0.0,0.0,0.0,color)
                    } else {
                        val peak = origin.clone().add(0.0,3.4,0.0)
                        if (tick == 36) viewer.spawnParticle(Particle.FIREWORK,peak,24,0.4,0.2,0.4,0.08)
                        if (tick % 3 == 0) viewer.spawnParticle(Particle.CHERRY_LEAVES,peak,5,0.8,0.2,0.8,0.02)
                    }
                }
                tick++
            }
        }.runTaskTimer(plugin,1L,1L)
    }
}
