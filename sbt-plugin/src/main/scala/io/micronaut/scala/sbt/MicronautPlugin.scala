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

import sbt.*
import sbt.Keys.*
import sbt.util.Digest

import java.nio.charset.StandardCharsets.UTF_8

/**
 * Builds a Micronaut application written in Scala.
 *
 * {{{
 * lazy val root = (project in file("."))
 *   .enablePlugins(MicronautPlugin)
 *   .settings(
 *     scalaVersion := "3.9.0",
 *     micronautVersion := "5.3.0"
 *   )
 * }}}
 */
object MicronautPlugin extends AutoPlugin:

  object autoImport extends MicronautKeys
  import autoImport.*

  override def requires: Plugins = plugins.JvmPlugin

  override def trigger: PluginTrigger = noTrigger

  override def projectConfigurations: Seq[Configuration] =
    Seq(AnnotationProcessor, TestAnnotationProcessor, MicronautDev, MicronautDevTest, TestResourcesService) ++
      Seq(ConfigurationValidation.Validator, Aot.Optimizer)

  override def globalSettings: Seq[Setting[?]] =
    Seq(micronautScalaVersion := Versions.micronautScala) ++
      ConfigurationValidation.globalSettings ++
      DevMode.globalSettings ++
      TestResources.globalSettings ++
      Aot.globalSettings

  override def projectSettings: Seq[Setting[?]] =
    applicationSettings ++
      ConfigurationValidation.projectSettings ++
      DevMode.projectSettings ++
      TestResources.projectSettings ++
      Aot.projectSettings

  private def applicationSettings: Seq[Setting[?]] = Seq(
    libraryDependencies ++= Seq(
      // The platform supplies the version of every dependency declared with "*".
      ("io.micronaut.platform" % "micronaut-platform" % micronautVersion.value).pomOnly(),
      "io.micronaut.scala" % "micronaut-runtime-scala" % micronautScalaVersion.value % Runtime,
      compilerPlugin(
        ("io.micronaut.scala" % "micronaut-inject-scala" % micronautScalaVersion.value).cross(CrossVersion.full)
      )
    ),
    // The compiler plugin finds the annotation processors on the compile classpath.
    Compile / managedClasspath ++= Application.managedJars(AnnotationProcessor).value,
    Test / managedClasspath ++= Application.managedJars(TestAnnotationProcessor).value,
    run / fork := true,
    Test / fork := true,
    // Without this, sbt loses the results of a test when an interrupted thread logs:
    // https://github.com/sbt/sbt/issues/10225
    Test / testPersistentWorker := true,
    // sbt takes the result of a test from its cache until a class changes that the test refers to. A test of a Micronaut
    // application uses beans that it does not refer to.
    Test / extraTestDigests += Def.uncached {
      val classes = Application.contents(Application.classDirectories(Test).value)(_ => true)
      Digest.sha256Hash(classes.mkString("\n").getBytes(UTF_8))
    }
  )
