import java.net.URI
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption

plugins { kotlin("jvm") }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jsoup:jsoup:1.23.2")
    implementation("org.mozilla:rhino:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation("junit:junit:4.13.2")
}
// Test-only reference files stay in Gradle's local working directory.
val upstreamRevision = "76f74a623d69d107d727ca719706b440ed78614f"
val fixtureManifest = layout.projectDirectory.file("fixtures.sha256")
val fixtureRoot = File(gradle.gradleUserHomeDir, "masao-fixtures/$upstreamRevision")
val prepareRuntimeFixtures by tasks.registering {
    inputs.file(fixtureManifest)
    outputs.dir(fixtureRoot)
    outputs.upToDateWhen { false }
    doLast {
        fixtureManifest.asFile.readLines().filter { it.isNotBlank() }.forEach { line ->
            val (expected, path) = line.split("  ", limit = 2)
            require(path.split('/').none { it == ".." } && !File(path).isAbsolute)
            val target = File(fixtureRoot, path)
            fun digest(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                .joinToString("") { "%02x".format(it) }
            if (!target.isFile || digest(target) != expected) {
                check(!gradle.startParameter.isOffline) { "Missing verified upstream fixture: $path" }
                target.parentFile.mkdirs()
                val pending = Files.createTempFile(target.parentFile.toPath(), "fixture", ".part")
                try {
                    val url = URI("https://raw.githubusercontent.com/Ryo-9399/mc_canvas/$upstreamRevision/$path").toURL()
                    val request = url.openConnection().apply { connectTimeout = 15000; readTimeout = 30000 }
                    request.getInputStream().use { src -> Files.copy(src, pending, StandardCopyOption.REPLACE_EXISTING) }
                    check(digest(pending.toFile()) == expected) { "Fixture checksum mismatch: $path" }
                    Files.move(pending, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    Files.deleteIfExists(pending)
                }
            }
        }
    }
}
tasks.test {
    dependsOn(prepareRuntimeFixtures)
    inputs.file(fixtureManifest)
    systemProperty("masao.projectRoot", rootProject.projectDir.absolutePath)
    val requestedEvidence = providers.gradleProperty("masaoEvidenceDir").orNull
    val sourceRoot = rootProject.projectDir.canonicalFile.toPath()
    doFirst {
        val dir = requestedEvidence?.let { File(it).canonicalFile }
            ?: Files.createTempDirectory("masao-evidence-").toFile()
        require(!dir.toPath().startsWith(sourceRoot)) { "Choose an evidence directory outside the source tree." }
        require(dir.isDirectory || dir.mkdirs()) { "Cannot create evidence directory." }
        systemProperty("masao.evidence", dir.absolutePath)
    }
    systemProperty("phase7.webCheck", providers.gradleProperty("phase7Web").orNull ?: "false")
    systemProperty("phase8.webCheck", providers.gradleProperty("phase8Web").orNull ?: "false")
    systemProperty("masao.runtimeSource", fixtureRoot.absolutePath)
    testLogging { events("passed", "failed", "skipped") }
}

