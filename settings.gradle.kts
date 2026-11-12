pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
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

