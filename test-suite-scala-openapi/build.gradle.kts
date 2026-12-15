plugins {
    id("io.micronaut.build.internal.convention-scala-test-suite")
}

description = "Functional tests for micronaut-openapi and JSON schema generation from Scala sources"

dependencies {
    implementation(libs.scala3.library)
    implementation(libs.micronaut.context)
    implementation(libs.micronaut.http)
    implementation(projects.micronautRuntimeScala)

    implementation(libs.micronaut.openapi.annotations)
    compileOnly(libs.micronaut.openapi)

    implementation(libs.micronaut.json.schema.annotations)
    compileOnly(libs.micronaut.json.schema.processor)

    testImplementation(libs.spock) { exclude(module = "groovy-all") }
    testImplementation(libs.groovy.core)
}
