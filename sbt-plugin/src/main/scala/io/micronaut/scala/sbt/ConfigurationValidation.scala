/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.scala.sbt

import io.micronaut.scala.sbt.MicronautPlugin.autoImport.*
import sbt.*
import sbt.Keys.*
import sbt.internal.util.MessageOnlyException
import sbt.util.Logger

import java.io.File.pathSeparator

/**
 * Checks the application's configuration against the schemas of the libraries it uses, with the validator of
 * Micronaut JSON Schema.
 */
private[sbt] object ConfigurationValidation:

  val Validator: Configuration = config("micronautValidator").hide

  private val MainClass = "io.micronaut.jsonschema.configuration.validator.cli.ConfigurationJsonSchemaValidatorCli"
  private val DependencyInjection = "--validate-dependency-injection"

  def globalSettings: Seq[Setting[?]] = Seq(
    micronautValidationEnabled := true,
    micronautValidationEnvironments := Nil,
    micronautValidationOptions := Nil
  )

  def projectSettings: Seq[Setting[?]] =
    Seq(
      libraryDependencies +=
        "io.micronaut.jsonschema" % "micronaut-json-schema-configuration-validator" % "*" % Validator,
      Test / micronautValidationEnvironments := Seq("test"),
      MicronautDev / micronautValidationEnvironments := Seq("dev")
    ) ++
      validation(Compile, Runtime) ++
      validation(MicronautDev, MicronautDev) ++
      validation(Test, Test) ++
      Seq(
        micronautValidateConfiguration := (Compile / micronautValidateConfiguration).value,
        Compile / run := (Compile / run).dependsOn(automatic(Compile)).evaluated,
        Compile / runMain := (Compile / runMain).dependsOn(automatic(Compile)).evaluated,
        // Every task that runs tests reads its options, and nothing else does.
        Test / testOptions := (Test / testOptions).dependsOn(automatic(Test)).value
      )

  /** Validates the configuration, unless the build switched that off. */
  def automatic(c: Configuration): Def.Initialize[Task[Unit]] = Def.taskDyn {
    if micronautValidationEnabled.value then Def.task((c / micronautValidateConfiguration).value)
    else Def.task(())
  }

  private def validation(c: Configuration, classpath: Configuration): Seq[Setting[?]] = Seq(
    c / micronautValidateConfiguration := Def.uncached {
      val converter = fileConverter.value
      val classes = Application.classDirectories(classpath).value
      // The client would ask the Test Resources server for what the configuration lacks, and the server does not run yet.
      val client = TestResources.clientJar(update.value, classpath)
      val jars = Application.libraries(classpath).value.filterNot(jar => client.contains(converter.toPath(jar.data).toFile))
      val validator = Application.managedJars(Validator).value
      val base = baseDirectory.value
      val resources = Application.resourceDirectories(classpath).value
      val options = micronautValidationOptions.value
      val report = target.value / "micronaut" / "validation" / c.name
      val logging = report / "logging.properties"

      val arguments =
        Seq("--classpath", (classes ++ Application.files(jars, converter)).mkString(pathSeparator)) ++
          (c / micronautValidationEnvironments).value.flatMap(Seq("--env", _)) ++
          Seq("--project-base-dir", base.toString, "--resources-dirs", resources.mkString(",")) ++
          Seq("--out", report.toString) ++
          options
      val program = JavaProgram(
        java = JavaProgram.executable(javaHome.value),
        // It has no logging library, and says the same again through the logging of the JDK.
        options = Seq("-Dslf4j.internal.verbosity=ERROR", "-Djava.util.logging.config.file=" + logging),
        classpath = Application.files(validator, converter),
        mainClass = MainClass,
        arguments = arguments,
        directory = base
      )

      // What the validator reads. The classes of the application matter only when it validates the injection of beans,
      // so that a change to a method does not start it again.
      val withClasses = options.contains(DependencyInjection)
      val inputs = (validator ++ jars).map(_.data.contentHashStr) ++
        Application.contents(classes)(withClasses || !Set("class", "tasty")(_)) ++
        arguments ++
        Application.environment
      Application.unlessUnchanged(report / "valid", inputs) {
        validate(program, report, streams.value.log)
        streams.value.log.info(s"The ${c.name} configuration is valid")
      }
    }
  )

  private def validate(program: JavaProgram, report: File, log: Logger): Unit =
    IO.write(report / "logging.properties", "")
    val (status, lines) = program.command(report / "arguments").run()
    if status == 0 then lines.foreach(log.debug(_))
    else
      lines.foreach(log.error(_))
      throw MessageOnlyException(
        s"The configuration of the application is not valid. The report is in ${report / "configuration-errors.html"}"
      )
