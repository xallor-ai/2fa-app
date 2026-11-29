pluginManagement {
    // Resolve known plugins as Maven modules. Under parallel Android matrix load the
    // plugin portal markers flake; google()/mavenCentral host the real artifacts.
    // Content filters (not exclusiveContent excludeGroup) keep each module off the
    // wrong host so Kotlin does not thrash Google and AGP does not thrash Central.
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx\\..*")
            }
        }
        mavenCentral {
            content {
                includeGroup("org.jetbrains.kotlin")
                includeGroupByRegex("org\\.jetbrains\\..*")
            }
        }
        gradlePluginPortal()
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

