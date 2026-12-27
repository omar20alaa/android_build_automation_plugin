package io.github.androidbuildautomation

import com.intellij.openapi.project.Project
import org.jetbrains.plugins.gradle.action.GradleExecuteTaskAction.runGradle
import java.io.File
import java.util.concurrent.TimeUnit

data class BuildVariant(
    val name: String,
    val assembleTask: String
)

data class ApplicationModule(
    val name: String,
    val gradlePath: String,
    val variants: List<BuildVariant>
)

class GradleVariantDiscovery(private val project: Project) {

    private val projectDirectory: File
        get() = File(
            project.basePath
                ?: throw IllegalStateException("Project path not found")
        )

    private val isWindows: Boolean
        get() = System.getProperty("os.name")
            .toLowerCase()
            .contains("win")

    private val gradleWrapper: File
        get() = File(
            projectDirectory,
            if (isWindows) "gradlew.bat" else "gradlew"
        )

    fun discover(): List<ApplicationModule> {
        if (!gradleWrapper.exists()) {
            throw IllegalStateException(
                "Gradle Wrapper not found: ${gradleWrapper.absolutePath}"
            )
        }

        val projectsOutput = runGradle("projects", "--console=plain")

        val projectRegex = Regex("""Project\s+'(:[^']+)'""")

        val modulePaths = projectRegex.findAll(projectsOutput)
            .map { it.groupValues[1] }
            .distinct()
            .toList()

        if (modulePaths.isEmpty()) {
            throw IllegalStateException(
                "No Gradle modules detected.\n\n" +
                        "Project path: ${projectDirectory.absolutePath}\n\n" +
                        "Gradle output:\n$projectsOutput"
            )
        }

        val results = mutableListOf<ApplicationModule>()
        val diagnostics = StringBuilder()

        for (modulePath in modulePaths) {
            val module = discoverModuleVariants(modulePath)

            if (module != null) {
                results.add(module)
            } else {
                diagnostics.appendln("$modulePath: No variants detected")
            }
        }

        if (results.isEmpty()) {
            throw IllegalStateException(
                "Gradle modules found: $modulePaths\n\n" +
                        "But no application variants were detected.\n\n" +
                        diagnostics
            )
        }

        return results
    }
    /**
     * Gets included Gradle module paths from the actual Gradle project.
     */
    private fun discoverModulePaths(): List<String> {
        val output = runGradle("projects", "--console=plain")

        val projectRegex = Regex("""Project '(:[^']+)'""")

        return projectRegex.findAll(output)
            .map { it.groupValues[1] }
            .distinct()
            .toList()
    }


    private fun discoverModuleVariants(
        modulePath: String
    ): ApplicationModule? {

        val output = runGradle(
            "$modulePath:tasks",
            "--all",
            "--console=plain"
        )

        val assembleRegex = Regex(
            """^\s*(assemble[A-Z][A-Za-z0-9]*)\s+-\s+Assembles main output for variant\s+([A-Za-z0-9]+)""",
            RegexOption.IGNORE_CASE
        )

        val variants = output.lineSequence()
            .mapNotNull { line ->
                val match = assembleRegex.find(line) ?: return@mapNotNull null

                val taskName = match.groupValues[1]
                val variantName = match.groupValues[2]

                // Ignore Android instrumentation and unit-test tasks.
                if (
                    variantName.endsWith("AndroidTest", ignoreCase = true) ||
                    variantName.endsWith("UnitTest", ignoreCase = true)
                ) {
                    return@mapNotNull null
                }

                BuildVariant(
                    name = variantName,
                    assembleTask = "$modulePath:$taskName"
                )
            }
            .distinctBy { it.name }
            .sortedBy { it.name }
            .toList()

        if (variants.isEmpty()) return null

        return ApplicationModule(
            name = modulePath.substringAfterLast(":"),
            gradlePath = modulePath,
            variants = variants
        )
    }


    private fun runGradle(vararg arguments: String): String {
        val command = mutableListOf<String>()

        if (isWindows) {
            command.add("cmd")
            command.add("/c")
        }

        command.add(gradleWrapper.absolutePath)
        command.addAll(arguments)

        val process = ProcessBuilder(command)
            .directory(projectDirectory)
            .redirectErrorStream(true)
            .start()

        val outputFuture = java.util.concurrent.CompletableFuture.supplyAsync {
            process.inputStream.bufferedReader().use { it.readText() }
        }

        val completed = process.waitFor(5, TimeUnit.MINUTES)

        if (!completed) {
            process.destroyForcibly()
            throw IllegalStateException("Gradle command timed out")
        }

        val output = outputFuture.get(10, TimeUnit.SECONDS)

        if (process.exitValue() != 0) {
            throw IllegalStateException(
                "Gradle command failed:\n$output"
            )
        }

        return output
    }

}