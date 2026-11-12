plugins { `java-library`; kotlin("jvm") }
kotlin { jvmToolchain(17) }
dependencies {
    api(project(":protocol"))
    api(project(":core:model"))
    implementation(project(":core:crypto"))
    implementation("org.bouncycastle:bcprov-jdk18on:1.83")
    testImplementation(kotlin("test"))
    testImplementation(project(":core:vault"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}
