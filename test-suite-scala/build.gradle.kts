plugins {
    id("io.micronaut.build.internal.convention-scala-test-suite")
}

description = "Compiled Scala examples included by the guide"

// The guide's Scala shows up here rather than inside the AsciiDoc, so that every line
// printed in the documentation is a line this build compiles with the plugin and this
// module's tests run. `snippet::` in `src/main/docs/guide` resolves against the directory
// name and `source=main`, so neither may be renamed without updating the guide.
dependencies {
    implementation(libs.scala3.library)
    implementation(libs.micronaut.context)
    implementation(projects.micronautRuntimeScala)

    // Serialization is not part of the plugin: it is micronaut-serde reading the
    // introspection the plugin generates. The published serde release resolves the
    // Micronaut modules it needs at its own line, so the io.micronaut ones are excluded
    // and taken from this build's version instead.
    implementation(platform(libs.test.boms.micronaut.serde))
    implementation(libs.micronaut.serde.jackson) {
        exclude(group = "io.micronaut")
    }
    implementation(libs.micronaut.json.core)
    implementation(libs.micronaut.jackson.core)
    implementation(libs.micronaut.http)
    compileOnly(libs.slf4j.simple)
    implementation(libs.jackson.databind)

    testImplementation(libs.spock) {
        exclude(module = "groovy-all")
    }
    testImplementation(libs.groovy.core)
}
