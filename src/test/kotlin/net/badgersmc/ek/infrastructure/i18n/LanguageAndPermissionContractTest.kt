package net.badgersmc.ek.infrastructure.i18n

import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class LanguageAndPermissionContractTest {
    @Test fun `normal player bundle grants participation and not manual starts or flare use`() {
        val descriptor = YamlConfiguration.loadConfiguration(File("src/main/resources/paper-plugin.yml"))
        val perms = "permissions.enthusiakoth"
        assertTrue(descriptor.getBoolean("$perms.player.default"))
        assertTrue(descriptor.getBoolean("$perms.player.children.enthusiakoth.command"))
        for (node in listOf("start.basic","start.advanced","flare.use","admin","test.start","privatetest")) {
            assertTrue(!descriptor.getBoolean("$perms.player.children.enthusiakoth.$node"), node)
            assertTrue(descriptor.getString("$perms.$node.default").equals("op", true), node)
        }
    }
    @Test fun `all guided setup readiness errors have configurable language entries`() {
        val language = YamlConfiguration.loadConfiguration(File("src/main/resources/lang/en_US.yml"))
        val missing = net.badgersmc.ek.application.SetupIssue.entries.filterNot { language.contains("setup.error.${it.name.lowercase()}") }
        assertTrue(missing.isEmpty(), "Missing setup error translations: $missing")
    }
    @Test
    fun `every literal language key referenced by Kotlin exists`() {
        val language = YamlConfiguration.loadConfiguration(File("src/main/resources/lang/en_US.yml"))
        val keyPattern = Regex("(?:lang|langService)\\.(?:msg|raw)\\(\\s*\"([^\"]+)\"")
        val references = File("src/main/kotlin").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file -> keyPattern.findAll(file.readText()).map { it.groupValues[1] } }
            .filterNot { '$' in it }
            .toSortedSet()
        val missing = references.filterNot(language::contains)
        assertTrue(missing.isEmpty(), "Missing language keys: $missing")
    }

    @Test
    fun `every literal source permission is declared`() {
        val descriptor = YamlConfiguration.loadConfiguration(File("src/main/resources/paper-plugin.yml"))
        val permissionPattern = Regex("hasPermission\\(\\s*\"(enthusiakoth\\.[^\"]+)\"")
        val references = File("src/main/kotlin").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file -> permissionPattern.findAll(file.readText()).map { it.groupValues[1] } }
            .toSortedSet()
        val missing = references.filterNot { descriptor.contains("permissions.$it") }
        assertTrue(missing.isEmpty(), "Missing permission declarations: $missing")
    }

    @Test
    fun `required maintenance bypass defaults to operators`() {
        val descriptor = YamlConfiguration.loadConfiguration(File("src/main/resources/paper-plugin.yml"))
        assertTrue(descriptor.contains("permissions.enthusiakoth.protection.bypass"))
        assertTrue(descriptor.getString("permissions.enthusiakoth.protection.bypass.default").equals("op", true))
    }
}
