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

  /**
   * The application for the native executable of a builder, which is the configuration that this is in. It is not the JAR
   * that the build packages, because one build can make an executable and also run the application on the JVM. Nor do two
   * builders share it, because the build may have added something to the classpath of only one.
   */
  val micronautAotNativeJar: TaskKey[xsbti.HashedVirtualFileRef] =
    taskKey[xsbti.HashedVirtualFileRef]("The JAR of the application that Micronaut AOT optimises for native executables.")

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
      "cached.environment.enabled" -> "true",
      "precompute.environment.properties.enabled" -> "true",
      "deduce.environment.enabled" -> "true",
      "netty.properties.enabled" -> "true",
      "scan.reactive.types.enabled" -> "true",
      "known.missing.types.enabled" -> "true",
      "known.missing.types.list" -> optionalTypes.mkString(",")
    ),
    // Not the classpath that the application has in the end: that has the JAR that this is for.
    micronautAot := Def.uncached(
      generate(micronautAotRuntime, "aot", Def.task(Application.libraries(Runtime).value.map(_.data))).value
    ),
    // Not the mappings: the tests run against the application as it was compiled, in a JAR that sbt makes from them too.
    Compile / packageBin / packageConfiguration := Def.taskDyn {
      val plain = (Compile / packageBin / packageConfiguration).value
      if micronautAotEnabled.value then
        Def.task(optimized(plain, plain.jar, micronautAot.value, fileConverter.value))
      else Def.task(plain)
    }.value
  )

  /**
   * Settings for something that builds a native executable.
   *
   * @param builder its configuration
   * @param classpath what the executable runs with, which is more than the libraries if the build added something
   */
  def nativeSettings(
      builder: Configuration,
      classpath: Def.Initialize[Task[Seq[xsbti.HashedVirtualFileRef]]]
  ): Seq[Setting[?]] = Seq(
    builder / micronautAotNativeJar := Def.uncached(packageNative(s"aot-${builder.name}", nativeLibraries(classpath)).value)
  )

  private def packageNative(
      directoryName: String,
      dependencies: Def.Initialize[Task[Seq[xsbti.HashedVirtualFileRef]]]
  ): Def.Initialize[Task[xsbti.HashedVirtualFileRef]] = Def.task {
    val converter = fileConverter.value
    val generated = generate(Def.setting("native"), directoryName, dependencies).value
    val plain = Pkg.Configuration(
      (Compile / packageBin / mappings).value,
      (Compile / packageBin / artifactPath).value,
      (Compile / packageBin / packageOptions).value
    )
    val jar = target.value / "micronaut" / directoryName / converter.toPath(plain.jar).getFileName.toString
    Pkg(optimized(plain, converter.toVirtualFile(jar.toPath), generated, converter), converter, streams.value.log)
  }

  /** The classpath without what the build itself compiles. */
  private def nativeLibraries(
      classpath: Def.Initialize[Task[Seq[xsbti.HashedVirtualFileRef]]]
  ): Def.Initialize[Task[Seq[xsbti.HashedVirtualFileRef]]] = Def.task {
    val products = Application.productIds(Runtime).value
    classpath.value.filterNot(entry => products(entry.id)).distinctBy(_.id)
  }

  /**
   * Generates classes for a runtime.
   *
   * @param directoryName the name of the directory for them, which nothing else may use
   * @param dependencies what the application runs with, besides what the build compiles
   */
  private def generate(
      runtime: Def.Initialize[String],
      directoryName: String,
      dependencies: Def.Initialize[Task[Seq[xsbti.HashedVirtualFileRef]]]
  ): Def.Initialize[Task[File]] = Def.task {
    if !micronautAotEnabled.value then
      throw MessageOnlyException("Micronaut AOT is off. To use it, set micronautAotEnabled := true")
    val name = runtime.value
    val converter = fileConverter.value
    val classes = Application.classDirectories(Runtime).value
    val libraries = dependencies.value
    val optimizers = Application.managedJars(Optimizer).value
    val optimizer = Application.files(optimizers, converter)
    val directory = target.value / "micronaut" / directoryName
    val output = directory / "output"
    val configuration = directory / "aot.properties"
    val forRuntime = Map("graalvm.config.enabled" -> name.equalsIgnoreCase("native").toString)
    val settings = (forRuntime ++ micronautAotSettings.value).toSeq.sorted
    val program = JavaProgram(
      java = JavaProgram.executable(javaHome.value),
      options = Nil,
      classpath = optimizer,
      mainClass = MainClass,
      arguments = Seq(
        "--classpath",
        (optimizer ++ classes ++ libraries.map(converter.toPath(_).toFile)).mkString(pathSeparator),
        "--runtime",
        name.toUpperCase(Locale.ROOT),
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
    val inputs = (optimizers.map(_.data) ++ libraries).map(_.contentHashStr) ++ Application.contents(classes)(_ => true) ++
      program.arguments ++ settings.map(_ + "=" + _) ++ Application.environment
    Application.unlessUnchanged(directory / "generated", inputs, Some(output)) {
      streams.value.log.info(s"Optimising the application for the $name runtime ...")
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
   * The optimised JAR: the generated classes, and the application without the resources they replace.
   *
   * @param application the JAR without them
   * @param jar where to put the optimised one
   */
  private def optimized(
      application: Pkg.Configuration,
      jar: xsbti.VirtualFileRef,
      generated: File,
      converter: xsbti.FileConverter
  ): Pkg.Configuration =
    val services = generated.getParentFile.getParentFile / "services"
    def reference(file: File): xsbti.HashedVirtualFileRef = converter.toVirtualFile(file.toPath)
    val added = generated.allPaths.get().filter(_.isFile).map { file =>
      reference(file) -> IO.relativize(generated, file).get.replace('\\', '/')
    }
    val replaced =
      val list = generated.getParentFile / "logs" / "resource-filter.txt"
      if list.isFile then IO.readLines(list).map(_.replace('\\', '/')).toSet else Set.empty
    val kept = application.sources.filterNot((_, path) => replaced(path))
    // Both may name implementations of the same service.
    val (serviceFiles, others) = (added ++ kept).partition(_._2.startsWith(Services))
    val merged = serviceFiles.groupBy(_._2).toSeq.sortBy(_._1).map {
      case (path, Seq((file, _))) => file -> path
      case (path, files) =>
        val file = services / path
        IO.writeLines(file, files.flatMap((part, _) => IO.readLines(converter.toPath(part).toFile)).distinct)
        reference(file) -> path
    }
    Pkg.Configuration((merged ++ others.distinctBy(_._2)).sortBy(_._2), jar, application.options)
