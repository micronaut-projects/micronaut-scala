lazy val root = (project in file("."))
  .enablePlugins(MicronautPlugin)
  .settings(
    name := "application",
    organization := "example",
    version := "0.1",
    scalaVersion := "3.9.0",
    micronautVersion := "0-test",
    libraryDependencies ++= Seq(
      "io.micronaut" % "micronaut-http-validation" % "*" % AnnotationProcessor,
      "io.micronaut" % "micronaut-http-client" % "*",
      "io.micronaut" % "micronaut-http-server-netty" % "*",
      "io.micronaut" % "micronaut-jackson-databind" % "*",
      "ch.qos.logback" % "logback-classic" % "*" % Runtime,
      "io.micronaut.test" % "micronaut-test-junit5" % "*" % Test,
      "org.junit.jupiter" % "junit-jupiter-api" % "*" % Test,
      "org.junit.jupiter" % "junit-jupiter-engine" % "*" % Test,
      "com.github.sbt.junit" % "jupiter-interface" % JupiterKeys.jupiterVersion.value % Test
    )
  )
