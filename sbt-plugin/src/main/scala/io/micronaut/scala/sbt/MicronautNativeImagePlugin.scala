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
import org.graalvm.reachability.DirectoryConfiguration
import org.graalvm.reachability.internal.FileSystemRepository
import sbt.*
import sbt.Keys.*
import sbt.internal.util.MessageOnlyException
import sbtnativeimage.NativeImagePlugin
import sbtnativeimage.NativeImagePlugin.autoImport.*
import sjsonnew.BasicJsonProtocol.*
import sjsonnew.support.scalajson.unsafe.{CompactPrinter, Converter}

import java.nio.file.Files
import java.util.regex.Pattern
import scala.jdk.CollectionConverters.*

/**
 * Settings for the native executable of a Micronaut application, for a build that enables `NativeImagePlugin` of
 * sbt-native-image.
 */
object MicronautNativeImagePlugin extends AutoPlugin:

  override def requires: Plugins = MicronautPlugin && NativeImagePlugin

  override def trigger: PluginTrigger = allRequirements

  override def projectConfigurations: Seq[Configuration] = Seq(NativeImageSupport.Metadata)

  override def projectSettings: Seq[Setting[?]] =
    val classpath = Def.task((Runtime / fullClasspath).value.map(_.data))
    onRuntimeClasspath ++ NativeImageSupport.settings ++ Aot.nativeSettings(NativeImage, classpath) ++ Seq(
      NativeImage / fullClasspath := Def.uncached {
        val copies = target.value / "micronaut" / "native-image-classpath"
        withoutLinks(runtimeClasspath.value, copies, fileConverter.value)
      },
      nativeImageOptions ++= micronautNativeImageOptions.value,
      nativeImageOptions := Def.uncached {
        val metadata = NativeImageSupport.micronautLibraryMetadata.value
        val directories = NativeImageSupport.directories(metadata) :+ NativeImageSupport.resources(NativeImage).value
        nativeImageOptions.value ++ NativeImageSupport.metadataOptions(metadata, directories.map(_.toString))
      },
      nativeImage := Def.uncached(nativeImage.dependsOn(ConfigurationValidation.automatic(Compile)).value)
    )

  private def runtimeClasspath: Def.Initialize[Task[Classpath]] = Def.taskDyn {
    if micronautAotEnabled.value then NativeImageSupport.optimized(NativeImage, Runtime / fullClasspath)
    else Def.task((Runtime / fullClasspath).value)
  }

  /**
   * The same classpath without symbolic links. `native-image` reads both a link and what it leads to, so the executable
   * would have every resource twice, and Micronaut does not start with two copies of its configuration. On Linux, sbt
   * makes the JAR of a project a link to its cache, where the file has another name.
   *
   * @param directory where to put a JAR that needs its name back: `native-image` only reads what ends in `.jar`, and the
   *   options for the metadata of a library look for its name
   */
  private def withoutLinks(classpath: Classpath, directory: File, converter: xsbti.FileConverter): Classpath =
    IO.delete(directory)
    classpath.zipWithIndex.map { (entry, index) =>
      val path = converter.toPath(entry.data)
      val real = if Files.exists(path) then path.toRealPath() else path
      if real == path then entry
      else if Files.isDirectory(real) || real.getFileName == path.getFileName then entry.map(_ => converter.toVirtualFile(real))
      else
        val parent = directory / index.toString
        IO.createDirectory(parent)
        val copy = parent.toPath.toRealPath().resolve(path.getFileName)
        IO.copyFile(real.toFile, copy.toFile)
        entry.map(_ => converter.toVirtualFile(copy))
    }

  /**
   * The tasks of sbt-native-image use the compile classpath, which has neither the logging library nor the runtime
   * support for Scala. Its settings are applied again here with another classpath in its place.
   */
  private def onRuntimeClasspath: Seq[Setting[?]] =
    val tasks = Set(nativeImage, nativeImageRunAgent).map(_.key.label)
    val classpath: Def.MapScoped = [A] =>
      (key: Def.ScopedKey[A]) =>
        if key.key.label == fullClasspath.key.label && key.scope.config == Select(ConfigKey(Compile.name)) then
          Def.ScopedKey(key.scope.rescope(NativeImage), key.key)
        else key
    NativeImagePlugin.projectSettings.collect {
      case setting if tasks(setting.key.key.label) => setting.mapReferenced(classpath)
    }

/**
 * What `native-image` has to know about a Micronaut application, whichever way it is started.
 */
private[sbt] object NativeImageSupport:

  /** Holds the repository of metadata that GraalVM's own build plugins use. */
  val Metadata: Configuration = config("micronautReachabilityMetadata").hide

  /** The metadata of the libraries on the runtime classpath. */
  val micronautLibraryMetadata: TaskKey[Seq[DirectoryConfiguration]] =
    taskKey[Seq[DirectoryConfiguration]]("The metadata that native-image needs for the libraries of the application.")

  private val Repository = "org.graalvm.buildtools" % "graalvm-reachability-metadata" % Versions.reachabilityMetadata

  def settings: Seq[Setting[?]] = Seq(
    libraryDependencies += Repository.artifacts(Artifact(Repository.name, "zip", "zip", "repository")).intransitive() %
      Metadata,
    // Netty uses shared arenas on the versions of Java that have them.
    micronautNativeImageOptions := Seq("--no-fallback", "-H:+SharedArenaSupport"),
    // A task of its own, because two builders that run at the same time would both unpack the repository.
    micronautLibraryMetadata := Def.uncached(metadata.value)
  )

  private def metadata: Def.Initialize[Task[Seq[DirectoryConfiguration]]] = Def.task {
    val report = update.value
    val archive = report
      .configuration(ConfigRef(Metadata.name))
      .toSeq
      .flatMap(_.modules)
      .flatMap(_.artifacts)
      .collectFirst { case (artifact, file) if artifact.extension == "zip" => file }
      .getOrElse(throw MessageOnlyException("The reachability metadata was not resolved"))
    val repository = target.value / "micronaut" / "reachability-metadata"
    val stamp = target.value / "micronaut" / "reachability-metadata.version"
    Application.unlessUnchanged(stamp, Seq(archive.toString), Some(repository)) {
      IO.delete(repository)
      IO.unzip(archive, repository)
    }
    val libraries = Application.modules(report, Runtime).map(m => s"${m.organization}:${m.name}:${m.revision}")
    FileSystemRepository(repository.toPath)
      .findConfigurationsFor { query =>
        query.useLatestConfigWhenVersionIsUntested()
        query.forArtifacts(libraries*)
      }
      .asScala
      .toSeq
      .sortBy(_.getDirectory)
  }

  /** The directories that have the metadata. Some libraries have none there, so that only what they bring is left out. */
  def directories(metadata: Seq[DirectoryConfiguration]): Seq[File] =
    metadata.map(_.getDirectory.toFile).filter(_.isDirectory)

  // Those that GraalVM's own build plugins leave out.
  private val NotResources = Seq(
    "META-INF/services/.*",
    "META-INF/native-image/.*",
    "META-INF/maven/.*",
    "META-INF/MANIFEST[.]MF",
    "META-INF/LICENSE.*",
    "META-INF/NOTICE.*",
    "META-INF/.*[.](md|adoc)",
    "META-INF/INDEX[.]LIST",
    "(.*/)?package[.]html"
  ).map(_.r)

  /**
   * A runtime classpath with the JAR that Micronaut AOT optimises for an executable, in the place of what this project
   * has on it. All else stays, because the build may have added to the classpath. This also makes the JAR that is
   * replaced, and optimises it for the JVM. That takes a moment, and sbt has no classpath without it.
   *
   * @param builder the configuration that builds the executable
   */
  def optimized(
      builder: Configuration,
      classpath: Def.Initialize[Task[Classpath]]
  ): Def.Initialize[Task[Classpath]] = Def.task {
    val own = ((Runtime / exportedProductsVersioned).value ++ (Compile / exportedProductsVersioned).value).map(_.data.id).toSet
    val (before, after) = classpath.value.span(entry => !own(entry.data.id))
    (before :+ Attributed.blank((builder / Aot.micronautAotNativeJar).value)) ++ after.filterNot(entry => own(entry.data.id))
  }

  private def projectProducts(builder: Configuration): Def.Initialize[Task[Classpath]] = Def.taskDyn {
    if micronautAotEnabled.value then optimized(builder, Runtime / internalDependencyClasspath)
    else Def.task(((Runtime / exportedProducts).value ++ (Runtime / internalDependencyClasspath).value).distinct)
  }

  /**
   * A directory with metadata for the resources of the application, such as its configuration and that of the logging
   * library. An executable has no resources that nothing names.
   *
   * @param builder the configuration that builds the executable
   */
  def resources(builder: Configuration): Def.Initialize[Task[File]] = Def.task {
    val names = Application
      .resources(projectProducts(builder).value, fileConverter.value)
      .filterNot(name => NotResources.exists(_.matches(name)))
    val directory = target.value / "micronaut" / s"${builder.name}-resources"
    val includes = names.map(name => Map("pattern" -> Pattern.quote(name)))
    val metadata = Converter.toJsonUnsafe(Map("resources" -> Map("includes" -> includes)))
    IO.write(directory / "resource-config.json", CompactPrinter(metadata))
    directory
  }

  /**
   * The options with which `native-image` uses metadata.
   *
   * @param metadata the metadata of the libraries
   * @param directories where `native-image` finds it
   */
  def metadataOptions(metadata: Seq[DirectoryConfiguration], directories: Seq[String]): Seq[String] =
    // The repository replaces what these libraries say about themselves. Netty, for one, initialises everything at build
    // time, and with it the logging library.
    val overridden = metadata.filter(_.isOverride).flatMap { library =>
      Seq(
        "--exclude-config",
        s"(^|.*[^a-zA-Z0-9-])${Pattern.quote(library.getArtifactId)}-[0-9][^/\\\\]*[.]jar",
        "^/META-INF/native-image/.*"
      )
    }
    overridden ++ (if directories.isEmpty then Nil else Seq(s"-H:ConfigurationFileDirectories=${directories.mkString(",")}"))
