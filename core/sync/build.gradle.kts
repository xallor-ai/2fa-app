plugins { `java-library`; kotlin("jvm"); kotlin("plugin.serialization") }
kotlin { jvmToolchain(17) }
dependencies {
    api(project(":core:vault"))
    api(project(":core:account"))
    implementation(project(":core:crypto"))
    testImplementation(kotlin("test"))
    testImplementation(project(":core:backup"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}
tasks.test {
    doFirst { systemProperty("xallor.sync.testClasspath", sourceSets.test.get().runtimeClasspath.asPath) }
}
