plugins { kotlin("jvm"); kotlin("plugin.serialization") }
kotlin { jvmToolchain(17) }
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}
tasks.test {
    systemProperty("java.library.path", rootProject.file("../../target/debug").absolutePath)
    systemProperty("annex.requireNative",providers.gradleProperty("requireNative").orElse("false").get())
    systemProperty("annex.fixtures",rootProject.file("../../tests/fixtures").absolutePath)
}
