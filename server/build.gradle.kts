plugins { application; kotlin("jvm") }
kotlin { jvmToolchain(17) }
application { mainClass.set("com.xallor.server.ServerMainKt") }
distributions.main {
    contents {
        from(listOf(rootProject.file("scripts/server-backup.py"), rootProject.file("scripts/server_backup.py"))) { into("ops") }
        from(rootProject.file("docs/server-operations.md")) { into("docs") }
    }
}
apply(from = rootProject.file("gradle/third-party.gradle"))
dependencies {
    testImplementation(project(":core:crypto"))
    implementation(project(":protocol"))
    implementation("io.ktor:ktor-server-cio-jvm:3.6.1")
    implementation("org.xerial:sqlite-jdbc:3.54.1.0")
    implementation("org.eclipse.angus:jakarta.mail:2.0.5")
    implementation("org.bouncycastle:bcprov-jdk18on:1.83")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.17")
    testImplementation(project(":core:account"))
    testImplementation(project(":core:account-client"))
    testImplementation(project(":core:sync"))
    testImplementation(project(":extension:profile-storage"))
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}
tasks.register("deviceHarnessClasspath") {
    dependsOn(tasks.testClasses)
    inputs.property("runtimeClasspath", providers.provider { sourceSets.test.get().runtimeClasspath.asPath })
    val destination = layout.buildDirectory.file("device-harness-classpath.txt")
    outputs.file(destination)
    doLast { destination.get().asFile.writeText(sourceSets.test.get().runtimeClasspath.asPath) }
}
tasks.test {
    maxHeapSize = "512m"
    dependsOn(tasks.installDist)
    doFirst {
        // Production-process tests execute the actual shipped jars, not test/runtime class dirs.
        systemProperty("xallor.server.classpath", layout.buildDirectory.dir("install/server/lib").get().asFile.resolve("*").path)
        systemProperty("xallor.server.distribution", layout.buildDirectory.dir("install/server").get().asFile.absolutePath)
    }
}
