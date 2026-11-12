plugins { `java-library`; kotlin("jvm") }
kotlin { jvmToolchain(17) }
dependencies {
    api(project(":protocol"))
    api(project(":core:sync"))
    // Keep platform selection transitive: JVM tests use okhttp-jvm, Android uses
    // okhttp-android with its platform TLS/network-policy integration and rules.
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}
