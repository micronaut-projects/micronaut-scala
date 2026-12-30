plugins {
    id("io.micronaut.build.internal.convention-scala-test-suite")
}

description = "Functional tests for Micronaut Data repositories written in Scala"

// Micronaut Data is the heaviest consumer of the Element API there is: it reads entity shapes,
// resolves generics through the repository hierarchy, and derives queries from method names and
// return types. A repository is also introduction advice, so a working one exercises the whole
// pipeline at once. H2 in memory keeps that to one dependency and no external service.
dependencies {
    implementation(libs.scala3.library)
    implementation(libs.micronaut.context)
    implementation(projects.micronautRuntimeScala)

    implementation(platform(libs.test.boms.micronaut.data))
    implementation(libs.micronaut.data.jdbc)
    implementation(libs.micronaut.data.runtime)
    // The processor maps the standard `@Transactional` to the advice this declares, which is a
    // runtime dependency of the others and so not on the compilation classpath.
    implementation(libs.micronaut.data.tx)
    compileOnly(libs.micronaut.data.processor)
    runtimeOnly(libs.micronaut.jdbc.hikari)
    runtimeOnly(libs.h2)

    // A Java repository of the same shape, compiled by Micronaut Data's annotation processor,
    // so the artifacts the reference implementation generates can be compared with ours.
    annotationProcessor(libs.micronaut.inject.java)
    annotationProcessor(libs.micronaut.data.processor)

    // The beans under src/test/scala are compiled the same way.
    testCompileOnly(libs.micronaut.data.processor)

    testImplementation(libs.spock) { exclude(module = "groovy-all") }
    testImplementation(libs.groovy.core)
}

// The specs use the beans under src/test/scala, which Gradle does not put on the Groovy
// compiler's classpath.
tasks.named<GroovyCompile>("compileTestGroovy") {
    classpath += files(sourceSets["test"].extensions.getByType<ScalaSourceDirectorySet>().classesDirectory)
}
