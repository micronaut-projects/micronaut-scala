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

import java.io.File.pathSeparator
import java.util.{Locale, Properties}
import scala.jdk.CollectionConverters.*

/**
 * Optimises the packaged application with Micronaut AOT, which does at build time some of what the application does
 * when it starts.
 */
private[sbt] object Aot:

  val Optimizer: Configuration = config("micronautOptimizer").hide

  private val MainClass = "io.micronaut.aot.cli.Main"
  private val Services = "META-INF/services/"

  /** Optional types that Micronaut looks for when it starts. */
  private val optionalTypes = Seq(
    "io.reactivex.Observable",
    "reactor.core.publisher.Flux",
    "kotlinx.coroutines.flow.Flow",
    "io.reactivex.rxjava3.core.Flowable",
    "io.reactivex.rxjava3.core.Observable",
    "io.reactivex.Single",
    "reactor.core.publisher.Mono",
    "io.reactivex.Maybe",
    "io.reactivex.rxjava3.core.Single",
    "io.reactivex.rxjava3.core.Maybe",
    "io.reactivex.Completable",
    "io.reactivex.rxjava3.core.Completable",
    "io.methvin.watchservice.MacOSXListeningWatchService",
    "io.micronaut.core.async.publisher.CompletableFuturePublisher",
    "io.micronaut.core.async.publisher.Publishers.JustPublisher",
    "io.micronaut.core.async.subscriber.Completable"
  )

  def globalSettings: Seq[Setting[?]] = Seq(
    micronautAotEnabled := false,
    micronautAotRuntime := "jit",
    micronautAotPackage := "io.micronaut.aot.generated"
  )

  def projectSettings: Seq[Setting[?]] = Seq(
    libraryDependencies ++= {
      if micronautAotEnabled.value then
        Seq("micronaut-aot-cli", "micronaut-aot-api", "micronaut-aot-std-optimizers")
          .map("io.micronaut.aot" % _ % "*" % Optimizer)
      else Nil
    },
    micronautAotSettings := Map(
      "graalvm.config.enabled" -> micronautAotRuntime.value.equalsIgnoreCase("native").toString,
      "cached.environment.enabled" -> "true",
      "precompute.environment.properties.enabled" -> "true",
      "deduce.environment.enabled" -> "true",
      "netty.properties.enabled" -> "true",
      "scan.reactive.types.enabled" -> "true",
      "known.missing.types.enabled" -> "true",
      "known.missing.types.list" -> optionalTypes.mkString(",")
    ),
    micronautAot := Def.uncached(generate.value),
    Compile / packageBin / mappings := Def.taskDyn {
      val plain = (Compile / packageBin / mappings).value
      if micronautAotEnabled.value then
        Def.task(optimized(plain, micronautAot.value, target.value / "micronaut" / "aot-services", fileConverter.value))
      else Def.task(plain)
    }.value
  ) ++ inConfig(Compile)(
    // The tests run against the application as it was compiled, and so do the projects that depend on it. sbt gives them
    // a JAR of their own, but with the contents of the one that it packages.
    packageInternal / mappings := {
      if micronautAotEnabled.value then Defaults.packageBinMappings.value else (packageInternal / mappings).value
    }
  )

  private def generate: Def.Initialize[Task[File]] = Def.task {
    if !micronautAotEnabled.value then
      throw MessageOnlyException("Micronaut AOT is off. To use it, set micronautAotEnabled := true")
    val converter = fileConverter.value
    val classes = Application.classDirectories(Runtime).value
    val libraries = Application.libraries(Runtime).value
    val optimizers = Application.managedJars(Optimizer).value
    val optimizer = Application.files(optimizers, converter)
    val directory = target.value / "micronaut" / "aot"
    val output = directory / "output"
    val configuration = directory / "aot.properties"
    val settings = micronautAotSettings.value.toSeq.sorted
    val program = JavaProgram(
      java = JavaProgram.executable(javaHome.value),
      options = Nil,
      classpath = optimizer,
      mainClass = MainClass,
      arguments = Seq(
        "--classpath",
        (optimizer ++ classes ++ Application.files(libraries, converter)).mkString(pathSeparator),
        "--runtime",
        micronautAotRuntime.value.toUpperCase(Locale.ROOT),
        "--package",
        micronautAotPackage.value,
        "--config",
        configuration.toString,
        "--output",
        output.toString
      ),
      directory = baseDirectory.value,
      environment = Map.empty
    )
    // The optimizers deduce the environments and look for properties in the variables.
    val inputs = (optimizers ++ libraries).map(_.data.contentHashStr) ++ Application.contents(classes)(_ => true) ++
      program.arguments ++ settings.map(_ + "=" + _) ++ Application.environment
    Application.unlessUnchanged(directory / "generated", inputs, Some(output)) {
      streams.value.log.info(s"Optimising the application for the ${micronautAotRuntime.value} runtime ...")
      IO.delete(output)
      val properties = Properties()
      settings.foreach(properties.setProperty(_, _))
      IO.write(properties, null, configuration)
      val (status, lines) = program.command(directory).run()
      if status != 0 then
        lines.foreach(streams.value.log.error(_))
        throw MessageOnlyException(s"Micronaut AOT failed with status $status")
      lines.foreach(streams.value.log.debug(_))
    }
    output / "classes"
  }

  /**
   * The contents of the optimised JAR: the generated classes, and the application without the resources they replace.
   */
  private def optimized(
      application: Seq[(xsbti.HashedVirtualFileRef, String)],
      generated: File,
      services: File,
      converter: xsbti.FileConverter
  ): Seq[(xsbti.HashedVirtualFileRef, String)] =
    def reference(file: File): xsbti.HashedVirtualFileRef = converter.toVirtualFile(file.toPath)
    val added = generated.allPaths.get().filter(_.isFile).map { file =>
      reference(file) -> IO.relativize(generated, file).get.replace('\\', '/')
    }
    val replaced =
      val list = generated.getParentFile / "logs" / "resource-filter.txt"
      if list.isFile then IO.readLines(list).map(_.replace('\\', '/')).toSet else Set.empty
    val kept = application.filterNot((_, path) => replaced(path))
    // Both may name implementations of the same service.
    val (serviceFiles, others) = (added ++ kept).partition(_._2.startsWith(Services))
    val merged = serviceFiles.groupBy(_._2).toSeq.sortBy(_._1).map {
      case (path, Seq((file, _))) => file -> path
      case (path, files) =>
        val file = services / path
        IO.writeLines(file, files.flatMap((part, _) => IO.readLines(converter.toPath(part).toFile)).distinct)
        reference(file) -> path
    }
    merged ++ others.distinctBy(_._2)
