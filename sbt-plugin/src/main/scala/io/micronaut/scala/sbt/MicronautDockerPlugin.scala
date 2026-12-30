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

import com.typesafe.sbt.packager.Keys.{
  daemonUser,
  daemonUserUid,
  defaultLinuxInstallLocation,
  executableScriptName,
  scriptClasspathOrdering
}
import com.typesafe.sbt.packager.docker.DockerPlugin
import com.typesafe.sbt.packager.docker.DockerPlugin.autoImport.*
import com.typesafe.sbt.packager.graalvmnativeimage.GraalVMNativeImagePlugin
import com.typesafe.sbt.packager.graalvmnativeimage.GraalVMNativeImagePlugin.autoImport.*
import com.typesafe.sbt.packager.universal.UniversalPlugin.autoImport.containerBuildImage
import io.micronaut.scala.sbt.MicronautPlugin.autoImport.*
import sbt.*
import sbt.Keys.*

/**
 * Settings for the image of a Micronaut application, for a build that enables `JavaAppPackaging` or `DockerPlugin` of
 * sbt-native-packager.
 */
object MicronautDockerPlugin extends AutoPlugin:

  override def requires: Plugins = MicronautPlugin && DockerPlugin

  override def trigger: PluginTrigger = allRequirements

  override def projectSettings: Seq[Setting[?]] = Seq(
    dockerBaseImage := "eclipse-temurin:25-jre",
    dockerExposedPorts := Seq(8080)
  )

/**
 * Builds the native executable of a Micronaut application in a container, for a build that enables
 * `GraalVMNativeImagePlugin` of sbt-native-packager. This gives a Linux executable on every system.
 */
object MicronautContainerNativeImagePlugin extends AutoPlugin:

  override def requires: Plugins = MicronautDockerPlugin && GraalVMNativeImagePlugin

  override def trigger: PluginTrigger = allRequirements

  override def projectConfigurations: Seq[Configuration] = Seq(NativeImageSupport.Metadata)

  override def projectSettings: Seq[Setting[?]] = NativeImageSupport.settings ++ aotSettings ++ Seq(
    micronautDockerNative := false,
    // sbt-native-packager builds an image with a tool that GraalVM no longer has.
    GraalVMNativeImage / containerBuildImage := Some("ghcr.io/graalvm/native-image-community:25"),
    graalVMNativeImageOptions ++= micronautNativeImageOptions.value :+ s"@$MetadataOptions",
    GraalVMNativeImage / scriptClasspathOrdering := Def.uncached(nativeClasspath.value),
    GraalVMNativeImage / packageBin := Def.uncached {
      (GraalVMNativeImage / packageBin).dependsOn(ConfigurationValidation.automatic(Compile), writeMetadataOptions).value
    }
  ) ++ nativeDockerImage

  private def aotSettings: Seq[Setting[?]] =
    Aot.nativeSettings(GraalVMNativeImage, Def.task(scriptClasspathOrdering.value.map(_._1)))

  /** The classpath that the build gives the application in every package, with the JAR that is optimised for executables. */
  private def nativeClasspath: Def.Initialize[Task[Seq[(xsbti.HashedVirtualFileRef, String)]]] = Def.taskDyn {
    val classpath = scriptClasspathOrdering.value
    if micronautAotEnabled.value then
      Def.task {
        val packaged = (Compile / packageBin).value
        val optimized = (GraalVMNativeImage / Aot.micronautAotNativeJar).value
        classpath.map((jar, name) => (if jar.id == packaged.id then optimized else jar) -> name)
      }
    else Def.task(classpath)
  }

  // What depends on the metadata goes into a file, because the options of sbt-native-packager are a setting.
  private val MetadataOptions = "micronaut-metadata.args"

  /**
   * Writes the options and the metadata to the directory that `native-image` runs in, which is the one directory that is
   * the same in the container.
   */
  private def writeMetadataOptions: Def.Initialize[Task[Unit]] = Def.task {
    val directory = (GraalVMNativeImage / target).value
    val metadata = NativeImageSupport.micronautLibraryMetadata.value
    IO.delete(directory / "micronaut-metadata")
    val directories = NativeImageSupport.directories(metadata) :+ NativeImageSupport.resources(GraalVMNativeImage).value
    val copies = directories.zipWithIndex.map { (original, index) =>
      val copy = s"micronaut-metadata/$index"
      IO.copyDirectory(original, directory / copy)
      copy
    }
    val options = NativeImageSupport.metadataOptions(metadata, copies)
    IO.writeLines(directory / MetadataOptions, options.map(JavaProgram.quoted))
  }

  private def nativeDockerImage: Seq[Setting[?]] =
    val executable = Def.setting(s"${(Docker / defaultLinuxInstallLocation).value}/bin/${executableScriptName.value}")
    Seq(
      dockerBaseImage := {
        if micronautDockerNative.value then "cgr.dev/chainguard/wolfi-base:latest" else dockerBaseImage.value
      },
      // The unprivileged user that the image already has. The packager cannot create one there, and its script needs tools
      // that small images lack.
      Docker / daemonUser := (if micronautDockerNative.value then "65532" else (Docker / daemonUser).value),
      Docker / daemonUserUid := (if micronautDockerNative.value then None else (Docker / daemonUserUid).value),
      dockerEntrypoint := (if micronautDockerNative.value then Seq(executable.value) else dockerEntrypoint.value),
      // Only builds the executable if it is asked for.
      Docker / mappings := Def.taskIf {
        if micronautDockerNative.value then Seq((GraalVMNativeImage / packageBin).value -> executable.value)
        else (Docker / mappings).value
      }.value
    )
