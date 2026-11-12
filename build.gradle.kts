import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import groovy.json.JsonOutput
import org.gradle.api.artifacts.dsl.LockMode
import org.gradle.api.artifacts.result.UnresolvedDependencyResult

plugins {
    base
    id("com.android.application") version "9.1.1" apply false
    id("com.android.test") version "9.1.1" apply false
    kotlin("jvm") version "2.2.21" apply false
    kotlin("plugin.serialization") version "2.2.21" apply false
    kotlin("plugin.compose") version "2.2.21" apply false
}

allprojects {
    group = "com.xallor"
    version = "0.1.0-dev"

    dependencyLocking {
        lockAllConfigurations()
        lockMode.set(LockMode.STRICT)
        // Optional modules may change the external graph. Keep the two
        // supported distributions independent rather than weakening locking.
        val mode = if (providers.gradleProperty("profileExtensions").orElse("true").get().toBooleanStrict()) "enabled" else "disabled"
        val moduleName = if (project.path == ":") "root" else project.path.drop(1).replace(':', '-')
        lockFile.set(rootProject.layout.projectDirectory.file("gradle/locks/$mode/$moduleName.lockfile"))
    }
}

// AGP 9.1.1's aapt2 revision. Both CI hosts must verify their executable
// classifier, including when the initial metadata is bootstrapped on Windows.
val crossPlatformAapt2 by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    crossPlatformAapt2("com.android.tools.build:aapt2:9.1.1-14792394:windows@jar")
    crossPlatformAapt2("com.android.tools.build:aapt2:9.1.1-14792394:linux@jar")
}

tasks.register("resolveDependencyBaseline") {
    group = "verification"
    description = "Resolve task dependency graphs; only explicit --write-locks updates the reviewed locks."
    notCompatibleWithConfigurationCache("Traverses all projects to record the complete dependency baseline")
    doLast {
        val visited = mutableSetOf<String>()
        while (true) {
            // Some AGP boot-classpath graphs are registered while another
            // graph is being resolved. Continue until no new graph remains.
            val pending = allprojects.sortedBy { it.path }.flatMap { target ->
            // Kotlin's declaration-metadata configurations contain partial
            // versionless declarations, not task input graphs (e.g. Compose
            // constraints live on the compile/runtime graph). Do not resolve
            // them in isolation. No unresolved task graph is ignored.
                target.configurations.filter { it.isCanBeResolved && !it.name.endsWith("DependenciesMetadata") && "${target.path}:${it.name}" !in visited }
                    .sortedBy { it.name }.map { target to it }
            }
            if (pending.isEmpty()) break
            if (visited.size + pending.size > 4096) throw GradleException("Dependency graph registration did not converge")
            pending.forEach { (target, configuration) ->
                visited += "${target.path}:${configuration.name}"
                // AGP exposes multiple artifacts for a project component;
                // selecting raw files without its task-specific artifact view
                // is ambiguous. Lock the complete component graph instead.
                val result = configuration.incoming.resolutionResult
                val failures = result.allDependencies.filterIsInstance<UnresolvedDependencyResult>()
                if (failures.isNotEmpty()) throw GradleException(
                    "Unresolved dependency in ${target.path}:${configuration.name}", failures.first().failure)
                logger.lifecycle("Locked graph ${target.path}:${configuration.name}: ${result.allComponents.size} components")
            }
        }
        crossPlatformAapt2.resolve()
    }
}

// JUnit ignores Kotlin expression-body tests whose inferred result is non-Unit.
// A successful test task alone cannot detect that a method was never discovered.
val auditJvmTestDiscovery = tasks.register<Exec>("auditJvmTestDiscovery") {
    group = "verification"
    description = "Reject compiled JVM tests with signatures JUnit cannot discover"
    workingDir(rootDir)
    val python = providers.gradleProperty("pythonExecutable").getOrElse(
        if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3")
    commandLine(python, rootProject.file("scripts/audit-junit-discovery.py").absolutePath)
}

subprojects {
    apply(plugin = "jacoco")
    extensions.configure<JacocoPluginExtension> { toolVersion = "0.8.13" }
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        testLogging { events("failed", "skipped"); showStandardStreams = false }
    }
    tasks.withType<JacocoReport>().configureEach {
        dependsOn(tasks.withType<Test>())
        reports { xml.required.set(true); html.required.set(true) }
    }
    tasks.withType<JacocoCoverageVerification>().configureEach {
        dependsOn(tasks.withType<Test>())
        violationRules {
            rule {
                limit { counter = "LINE"; minimum = "0.90".toBigDecimal() }
            }
        }
    }
    plugins.withId("org.jetbrains.kotlin.jvm") {
        val compiledTests = tasks.named("testClasses")
        auditJvmTestDiscovery.configure { dependsOn(compiledTests) }
        tasks.named("check") { dependsOn("jacocoTestCoverageVerification") }
    }
}

tasks.named("check") {
    dependsOn(auditJvmTestDiscovery)
    dependsOn(subprojects.map { it.tasks.matching { task -> task.name == "check" } })
}

// Resolve the actual shipped runtime graphs; do not infer attribution from direct dependencies.
tasks.register("thirdPartyInventory") {
    group = "verification"
    description = "Export resolved Android and server runtime artifacts for third-party notice auditing."
    val destination = layout.buildDirectory.file("reports/third-party/inventory.json")
    outputs.file(destination)
    outputs.upToDateWhen { false }
    doLast {
        val targets = listOf(":app" to "debugRuntimeClasspath", ":app" to "releaseRuntimeClasspath", ":server" to "runtimeClasspath")
        val result = linkedMapOf<String, Any>()
        targets.forEach { (module, configuration) ->
            val target = findProject(module) ?: return@forEach
            val artifacts = target.configurations.getByName(configuration).resolvedConfiguration.resolvedArtifacts
                .filter { it.id.componentIdentifier is ModuleComponentIdentifier }
                .sortedBy { it.moduleVersion.id.toString() + it.file.name }
                .map { artifact ->
                    val id = artifact.moduleVersion.id
                    mapOf("coordinate" to "${id.group}:${id.name}:${id.version}", "file" to artifact.file.absolutePath,
                        "sha256" to java.security.MessageDigest.getInstance("SHA-256").digest(artifact.file.readBytes()).joinToString("") { "%02x".format(it) })
                }.distinctBy { it.getValue("coordinate") + it.getValue("sha256") }
            result["$module:$configuration"] = artifacts
        }
        destination.get().asFile.apply { parentFile.mkdirs(); writeText(JsonOutput.prettyPrint(JsonOutput.toJson(result)) + "\n") }
    }
}

