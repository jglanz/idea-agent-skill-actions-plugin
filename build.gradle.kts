import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel

plugins {
    kotlin("jvm") version "2.5.0"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "org.threeform.idea.plugins"
version = providers.environmentVariable("PLUGIN_VERSION").map { it.removePrefix("v") }
    .orElse(providers.gradleProperty("pluginVersion")).get()

val localIde = providers.gradleProperty("localIde")
val platformVersion = providers.gradleProperty("platformVersion")
val minimumBuild = providers.gradleProperty("minimumBuild")
val verifyIdes = providers.gradleProperty("verifyIdes")
val verifyProduct = providers.gradleProperty("verifyProduct")

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

kotlin { jvmToolchain(25) }

dependencies {
    intellijPlatform {
        if (localIde.isPresent) local(localIde.get()) else intellijIdea(platformVersion.get())
        bundledPlugin("com.intellij.air")
        testFramework(TestFrameworkType.Platform)
    }
    testImplementation("junit:junit:4.13.2")
}

intellijPlatform {
    buildSearchableOptions = false
    pluginConfiguration {
        ideaVersion {
            sinceBuild = minimumBuild
            untilBuild = provider { null }
        }
    }
    pluginVerification {
        failureLevel = listOf(
            FailureLevel.COMPATIBILITY_PROBLEMS,
            FailureLevel.INVALID_PLUGIN,
            FailureLevel.MISSING_DEPENDENCIES,
            FailureLevel.OVERRIDE_ONLY_API_USAGES,
            FailureLevel.NON_EXTENDABLE_API_USAGES,
            FailureLevel.SCHEDULED_FOR_REMOVAL_API_USAGES,
        )
        ides {
            when {
                verifyIdes.isPresent -> verifyIdes.get().split(File.pathSeparator).forEach { local(it) }
                verifyProduct.isPresent -> create(verifyProduct.get(), platformVersion.get())
                else -> current()
            }
        }
    }
}

// Permit only the reviewed Air integration. Retain the full reports for every build.
tasks.verifyPlugin {
    val internalReport = "internal-api-usages.txt"
    val airApi = Regex("""^Internal \w+ com\.intellij\.air\.""")
    val adapterPackage = "org.threeform.idea.plugins.skills.air."
    doLast {
        verificationReportsDirectory.get().asFile.walkTopDown().filter { it.name == internalReport }.forEach { report ->
            val usages = report.readLines().filter { it.isNotBlank() }
            val unexpected = usages.filterNot { airApi.containsMatchIn(it) && adapterPackage in it }
            check(unexpected.isEmpty()) { "Unexpected internal APIs in $report\n" + unexpected.joinToString("\n") }
            logger.lifecycle("Reviewed Air adapter surface: {} references in {}", usages.size, report)
        }
    }
}
