plugins {
    id("io.micronaut.build.internal.convention-scala-test-suite")
}

description = "Functional tests for asynchronous HTTP controllers and clients written in Scala"

// `scala.concurrent.Future` only means anything to Micronaut where something waits for it: a
// controller, a declarative client, a filter, or advice such as `@Retryable`. Each of those
// decides for itself what an asynchronous type is, so they are run here against a real server.
dependencies {
    implementation(libs.scala3.library)
    implementation(libs.micronaut.context)
    implementation(projects.micronautRuntimeScala)
    implementation(libs.micronaut.http.client)
    implementation(libs.micronaut.http.server.netty)
    implementation(libs.micronaut.retry)

    // The guide's examples of using these libraries through a `Future` or a `Publisher`.
    implementation(libs.cats.effect)
    implementation(libs.pekko.actor.typed)
    implementation(libs.pekko.stream)
    implementation(libs.zio)

    implementation(platform(libs.test.boms.micronaut.serde))
    implementation(libs.micronaut.serde.jackson) {
        exclude(group = "io.micronaut")
    }
    implementation(libs.micronaut.json.core)
    implementation(libs.micronaut.jackson.core)
    implementation(libs.jackson.databind)
    compileOnly(libs.micronaut.serde.processor)
    // serde-processor declares these as provided, so they do not arrive transitively; its
    // source-generating visitor cannot initialise without them.
    compileOnly(libs.micronaut.sourcegen.annotations)
    compileOnly(libs.micronaut.sourcegen.generator)
    compileOnly(libs.micronaut.sourcegen.generator.java)

    testImplementation(libs.spock) { exclude(module = "groovy-all") }
    testImplementation(libs.groovy.core)
}

// The specs use the fixtures under src/test/scala, which Gradle does not put on the Groovy
// compiler's classpath.
tasks.named<GroovyCompile>("compileTestGroovy") {
    classpath += files(sourceSets["test"].extensions.getByType<ScalaSourceDirectorySet>().classesDirectory)
}
