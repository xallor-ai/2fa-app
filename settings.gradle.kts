pluginManagement {
    // Resolve known plugins as Maven modules from google()/mavenCentral only.
    // Under parallel Android matrix load the plugin portal flakes and can monopolize
    // resolve (jobs sit ~15–20m then fail with "searched Gradle Central Plugin Repository").
    repositories {
        google()
        mavenCentral()
        exclusiveContent {
            forRepository { gradlePluginPortal() }
            filter {
                excludeGroup("org.jetbrains.kotlin")
                excludeGroup("org.jetbrains.kotlin.jvm")
                excludeGroup("org.jetbrains.kotlin.plugin.serialization")
                excludeGroup("org.jetbrains.kotlin.plugin.compose")
                excludeGroup("com.android.application")
                excludeGroup("com.android.test")
                excludeGroup("com.android.tools.build")
            }
        }
    }
    resolutionStrategy {
        eachPlugin {
            when (requested.id.id) {
                "com.android.application", "com.android.test" ->
                    useModule("com.android.tools.build:gradle:${requested.version}")
                "org.jetbrains.kotlin.jvm" ->
                    useModule("org.jetbrains.kotlin:kotlin-gradle-plugin:${requested.version}")
                "org.jetbrains.kotlin.plugin.serialization" ->
                    useModule("org.jetbrains.kotlin:kotlin-serialization:${requested.version}")
                "org.jetbrains.kotlin.plugin.compose" ->
                    useModule("org.jetbrains.kotlin:compose-compiler-gradle-plugin:${requested.version}")
            }
        }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "Xallor"
include(":core:model", ":core:otp", ":core:import")
include(":core:crypto")
include(":core:vault")
include(":core:backup")
include(":protocol", ":core:account")
include(":server")
include(":core:account-client")
include(":core:sync")
include(":extension:profile")
include(":extension:profile-storage")
include(":provider:github")
if (!providers.gradleProperty("coreOnly").isPresent) include(":app", ":device-tests")

