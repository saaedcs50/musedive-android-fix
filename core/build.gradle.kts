plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    // The fake Muse (src/testFixtures) serves core's tests and, on the host, the app's emulator tests.
    `java-test-fixtures`
}

// Same bytecode level as the app module, so D8 can take core's classes as they are.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.bouncycastle.prov)

    testFixturesImplementation(libs.kotlinx.coroutines.core)
    testFixturesImplementation(libs.kotlinx.serialization.json)
    testFixturesApi(libs.okhttp)
    testFixturesImplementation(libs.okhttp.mockwebserver)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<JavaExec>("fakeMuse") {
    classpath = sourceSets["testFixtures"].runtimeClasspath
    mainClass.set("gg.neighbor.musedive.core.fake.FakeMuseMainKt")
    args("18556")
}
