import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.scala.ScalaCompile
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension

plugins {
    id("io.micronaut.build.internal.convention-library")
    id("scala")
}

// sbt looks a plugin up under the binary version of sbt and of the Scala it runs on, and adds
// this suffix itself: users write `"io.micronaut.scala" % "sbt-micronaut"`.
val sbtArtifactId = "sbt-micronaut_sbt2_3"

description = "Micronaut Scala plugin for sbt"

micronautBuild {
    descriptor {
        parentModuleId = "io.micronaut.scala:micronaut-inject-scala_${libs.versions.scala3.get()}"
    }
    binaryCompatibility.enabledAfter("1.0.0")
}

// The launchers of the sbt versions that the tests run. In one configuration, Gradle would keep only the newest.
val sbtLaunchers = files(listOf(libs.sbt.launch.oldest, libs.sbt.launch.latest).map { launcher ->
    configurations.detachedConfiguration(dependencies.create(launcher.get())).apply { isTransitive = false }
})

dependencies {
    // sbt supplies itself and the Scala library to every plugin. Compiling against the oldest
    // supported sbt keeps the plugin from using an API that only a newer one has.
    compileOnly(libs.sbt.oldest)
    compileOnly(libs.scala3.library)

    // Their settings are part of the build of whoever uses this plugin, so both are in the
    // plugin's API. Neither does anything until a build enables it.
    api(libs.sbt.native.image)
    api(libs.sbt.native.packager)

    implementation(libs.graalvm.reachability.metadata)
    implementation(libs.micronaut.test.resources.build.tools)

    // For a library that the tests add to the Test Resources server.
    testImplementation(libs.micronaut.test.resources.core)
    testImplementation(libs.micronaut.core)
}

configurations.configureEach {
    // Zinc, which Gradle resolves for itself, runs on Scala 2.13.
    if (name == "zinc") {
        return@configureEach
    }
    resolutionStrategy.eachDependency {
        if (requested.group == "org.scala-lang" && (requested.name.startsWith("scala3-") || requested.name == "tasty-core_3")) {
            useVersion(libs.versions.scala3.get())
            because("sbt ${libs.versions.sbt.oldest.get()} and later run plugins on Scala ${libs.versions.scala3.get()}")
        }
    }
}

tasks.withType<ScalaCompile>().configureEach {
    scalaCompileOptions.additionalParameters = listOf("-release:25", "-deprecation", "-feature", "-Werror")
}

tasks.processResources {
    val versions = mapOf(
        "micronautScala" to project.version.toString(),
        "reachabilityMetadata" to libs.versions.graalvm.reachability.metadata.get()
    )
    inputs.properties(versions)
    filesMatching("io/micronaut/scala/sbt/versions.properties") {
        expand(versions)
    }
}

tasks.processTestResources {
    // Not `micronaut-platform` itself: no release of it has Micronaut 5.3 yet.
    val versions = mapOf(
        "micronaut" to libs.versions.micronaut.asProvider().get(),
        "aot" to libs.versions.micronaut.aot.get(),
        "controlPanel" to libs.versions.micronaut.control.panel.get(),
        "data" to libs.versions.micronaut.data.get(),
        "jsonSchema" to libs.versions.micronaut.json.schema.validator.get(),
        "logging" to libs.versions.micronaut.logging.get(),
        "sql" to libs.versions.micronaut.sql.get(),
        "test" to libs.versions.micronaut.test.asProvider().get()
    )
    inputs.properties(versions)
    filesMatching("**/platform.pom") {
        expand(versions)
    }
}

// Runs real builds, with the plugin and what it adds to an application taken from a repository.
fun Test.runsSbt() {
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    val publications = listOf(project, project(":micronaut-inject-scala-compiler"), project(":micronaut-runtime-scala"))
    dependsOn(publications.map { "${it.path}:publishAllPublicationsToBuildRepository" })
    val applications = layout.projectDirectory.dir("src/test/sbt")
    inputs.dir(applications).withPropertyName("applications").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(sbtLaunchers).withPropertyName("sbtLaunchers").withNormalizer(ClasspathNormalizer::class)
    publications.forEach { inputs.files(it.tasks.named("jar")) }

    val properties = mapOf(
        "micronaut.scala.version" to project.version.toString(),
        "micronaut.scala.repository" to rootProject.layout.buildDirectory.dir("repo").get().asFile.path,
        "sbt.applications" to applications.asFile.path,
        "sbt.work" to layout.buildDirectory.dir("sbt").get().asFile.path,
        "maven.central" to providers.gradleProperty("mavenCentralMirrorUrl").getOrElse("https://repo1.maven.org/maven2/")
    )
    properties.forEach { (name, value) -> systemProperty(name, value) }
    val launchers = sbtLaunchers
    doFirst {
        systemProperty("sbt.launchers", launchers.asPath)
    }
}

val functionalTest = tasks.register<Test>("functionalTest") {
    group = "verification"
    description = "Runs the plugin in sbt builds"
    filter {
        includeTestsMatching("*FunctionalSpec")
    }
    runsSbt()
    doFirst {
        // The plugin runs in sbt, and part of it in what sbt starts. Gradle only gives the agent to the tests.
        val coverage = extensions.getByType<JacocoTaskExtension>()
        if (coverage.isEnabled) {
            val agent = coverage.asJvmArg.substringBefore('=')
            systemProperty("sbt.java.options", "$agent=destfile=${coverage.destinationFile},includes=io.micronaut.scala.sbt.*")
        }
    }
}

// The GraalVM workflow runs every task of this name, on GraalVM. Each of these tests builds a native executable.
tasks.register<Test>("nativeTest") {
    group = "verification"
    description = "Builds native executables with the plugin in sbt builds"
    filter {
        includeTestsMatching("*NativeSpec")
    }
    runsSbt()
}

tasks.test {
    filter {
        excludeTestsMatching("*FunctionalSpec")
        excludeTestsMatching("*NativeSpec")
        isFailOnNoMatchingTests = false
    }
}

tasks.check {
    dependsOn(functionalTest)
}

// The report of the whole build only asks for the coverage of the task `test`.
configurations.named("coverageDataElementsForTest") {
    outgoing.artifact(functionalTest.map { it.the<JacocoTaskExtension>().destinationFile!! }) {
        type = ArtifactTypeDefinition.BINARY_DATA_TYPE
    }
}

tasks.named<Jar>("jar") {
    archiveBaseName.set(sbtArtifactId)
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        artifactId = sbtArtifactId
    }
}
