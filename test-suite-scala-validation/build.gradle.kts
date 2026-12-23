plugins {
    id("io.micronaut.build.internal.convention-scala-test-suite")
}

description = "Functional tests for Micronaut Validation from Scala sources"

dependencies {
    implementation(libs.scala3.library)
    implementation(libs.micronaut.context)
    implementation(projects.micronautRuntimeScala)

    implementation(platform(libs.test.boms.micronaut.validation))
    implementation(libs.micronaut.validation)
    compileOnly(libs.micronaut.validation.processor) {
        exclude(group = "io.micronaut")
    }

    testImplementation(libs.spock) { exclude(module = "groovy-all") }
    testImplementation(libs.groovy.core)
}
