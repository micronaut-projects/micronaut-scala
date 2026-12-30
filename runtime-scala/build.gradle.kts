plugins {
    id("io.micronaut.build.internal.convention-library")
}

description = "Micronaut Scala runtime support"

micronautBuild {
    descriptor {
        // The compiler plugin is the root published module for this repository; this
        // artifact hangs off it rather than being a parent of anything.
        parentModuleId = "io.micronaut.scala:micronaut-inject-scala_${libs.versions.scala3.get()}"
    }
    binaryCompatibility.enabledAfter("1.0.0")
}

// The application-side half of Scala support, published on its own so that a user does not
// have to put the compiler plugin on a running application's classpath to get Scala
// collection conversion. The plugin jar bundles Micronaut and ASM at original package paths,
// so `runtimeOnly` on it dragged both into the running application.
//
// A distinct package from the plugin, deliberately: `io.micronaut.scala.processing` exists in
// the plugin jar, and the same package in two jars is a split package.
dependencies {
    api(libs.micronaut.core)

    // This artifact is not crossed by Scala version: one jar serves every compiler variant. It
    // is Java, so it carries no TASTy and only links against the standard library's classes,
    // which keep the 2.13 binary API across the Scala 3 lines. It therefore declares the oldest
    // supported line. Declaring the primary 3.9.0 instead upgraded a Scala 3.3 project's
    // scala3-library_3 (and, through it, scala-library from 2.13 to 3.9), whose TASTy the 3.3
    // compiler cannot read, and Gradle's Scala plugin then inferred a 3.9 compiler that the
    // 3.3 compiler plugin does not load in. The oldest line never wins against a consumer's own
    // version: Gradle takes the highest, and Maven the nearest.
    api(libs.scala3.lts.library)

    // Serialization support is compiled against but not required at runtime: the beans declare
    // `@Requires(classes = ...)`, so an application that does not serialize never loads them and
    // never needs the dependency.
    compileOnly(platform(libs.test.boms.micronaut.serde))
    compileOnly(libs.micronaut.serde.api)
    // `@Requires` and `@Singleton` on those beans. They were reaching the compile classpath only
    // through micronaut-serde-api; any application that loads the beans has a context, and with
    // it micronaut-inject.
    compileOnly(libs.micronaut.inject)
    annotationProcessor(libs.micronaut.inject.java)

    // `Future` is an asynchronous type to Core's reactive module when that is present, and the
    // execution context bean uses the executors of the context module.
    compileOnly(libs.micronaut.core.reactive)
    compileOnly(libs.micronaut.context)
    // A unit value is a body without content where there is HTTP.
    compileOnly(libs.micronaut.http)

    // Validation support is optional in the same way.
    compileOnly(platform(libs.test.boms.micronaut.validation))
    compileOnly(libs.micronaut.validation) {
        exclude(group = "io.micronaut")
    }

    // The converter tests run against a full conversion service: micronaut-context registers
    // the java.time converters the Scala duration converters build on.
    testImplementation(libs.micronaut.context)
    testImplementation(libs.micronaut.core.reactive)
    testRuntimeOnly(libs.junit.platform.launcher)
}
