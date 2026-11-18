plugins { `java-library`; kotlin("jvm"); kotlin("plugin.serialization") }
kotlin { jvmToolchain(17) }
dependencies {
    api(project(":core:vault"))
    api(project(":core:account"))
    implementation(project(":core:crypto"))
    testImplementation(kotlin("test"))
    testImplementation(project(":core:backup"))
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
}
tasks.test {
    doFirst { systemProperty("xallor.sync.testClasspath", sourceSets.test.get().runtimeClasspath.asPath) }
}
