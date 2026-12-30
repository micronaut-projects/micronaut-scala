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

/**
 * What a build sees once it enables [[MicronautPlugin]].
 */
trait MicronautKeys:

  val AnnotationProcessor: Configuration = config("annotationProcessor").hide
  val TestAnnotationProcessor: Configuration = config("testAnnotationProcessor").extend(AnnotationProcessor).hide

  /** What development mode adds to the application's runtime classpath. */
  val MicronautDev: Configuration = config("micronautDev").extend(Runtime).hide

  /** What continuous testing adds to the classpath of the tests. */
  val MicronautDevTest: Configuration = config("micronautDevTest").extend(Test, Optional, Provided).hide

  /** What a build adds to the classpath of the Test Resources server. */
  val TestResourcesService: Configuration = config("testResourcesService").hide

  val micronautVersion = settingKey[String]("The version of the Micronaut platform.")
  val micronautScalaVersion = settingKey[String]("The version of Micronaut Scala, by default the version of this plugin.")

  val micronautValidateConfiguration = taskKey[Unit]("Validates the configuration of the application and writes a report.")
  val micronautValidationEnabled = settingKey[Boolean](
    "Whether the configuration is validated before the application runs, before its tests and before a native build."
  )
  val micronautValidationEnvironments = settingKey[Seq[String]]("The environments the configuration is validated for.")
  val micronautValidationOptions = settingKey[Seq[String]]("Further options of the configuration validator.")

  // Transient: sbt caches what a task returns, and these are about a process that is running now.
  @transient
  val micronautDevReload = taskKey[Unit](
    "Compiles the application, and starts it in development mode or tells it to reload. Watched by the micronautDev command."
  )
  @transient
  val micronautTestReload = taskKey[Unit](
    "Compiles the tests, and starts continuous testing or runs the affected tests. Watched by the micronautTest command."
  )
  val micronautDevSettings = settingKey[Map[String, String]](
    "Entries for the manifest of development mode, without their micronaut.dev. prefix."
  )
  val micronautLiveReloadEnabled = settingKey[Boolean]("Whether development mode refreshes the browser after a change.")
  val micronautControlPanelEnabled = settingKey[Boolean]("Whether development mode adds Micronaut Control Panel.")

  val micronautTestResourcesEnabled = settingKey[Boolean](
    "Whether the tests and development mode use Micronaut Test Resources."
  )
  val micronautTestResourcesVersion = settingKey[String]("The version of Micronaut Test Resources.")
  val micronautTestResourcesModules = settingKey[Seq[String]](
    "Modules of Micronaut Test Resources to add to the ones the application's dependencies call for, such as \"kafka\"."
  )
  @transient
  val micronautTestResourcesStart = taskKey[Unit]("Starts a Test Resources server that runs until micronautTestResourcesStop.")
  @transient
  val micronautTestResourcesStop = taskKey[Unit]("Stops the Test Resources server.")

  val micronautAotEnabled = settingKey[Boolean]("Whether the packaged application is optimised by Micronaut AOT.")
  val micronautAot = taskKey[File]("Generates the classes of Micronaut AOT, and returns the directory they are in.")
  val micronautAotRuntime = settingKey[String](
    "What the packaged application is optimised for: jit or native. The executables that this build makes are always optimised for native."
  )
  val micronautAotPackage = settingKey[String]("The package of the generated classes.")
  val micronautAotSettings = settingKey[Map[String, String]]("The configuration of Micronaut AOT.")

  val micronautNativeImageOptions = settingKey[Seq[String]]("The arguments that a Micronaut application adds to native-image.")

  val micronautDockerNative = settingKey[Boolean](
    "Whether the Docker image holds the native executable of the application instead of its JARs."
  )
