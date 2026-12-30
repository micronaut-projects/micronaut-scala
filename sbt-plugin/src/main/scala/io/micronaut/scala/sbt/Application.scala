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

import java.util.zip.ZipFile
import scala.jdk.CollectionConverters.*
import scala.util.Using

/**
 * The classes, sources and libraries of the application, which may span several projects of the build.
 */
private[sbt] object Application:

  def managedJars(c: Configuration): Def.Initialize[Task[Classpath]] =
    Def.task(Classpaths.managedJars(c, classpathTypes.value, update.value, fileConverter.value))

  /**
   * The directories of compiled classes and resources on a classpath, those of this project first. sbt's own classpaths
   * have the JAR of each project instead, which a tool that reports a source file cannot trace back, and which
   * development mode cannot reload.
   */
  def classDirectories(c: Configuration): Def.Initialize[Task[Seq[File]]] = Def.taskDyn {
    val own = (c / products).value
    val data = settingsData.value
    val others = projects(c).value.flatMap(scope => (scope / products).get(data))
    Def.value(others.join.map(classes => (own ++ classes.flatten).distinct))
  }

  def sourceDirectories(c: Configuration): Def.Initialize[Task[Seq[File]]] = directories(c, unmanagedSourceDirectories)

  def resourceDirectories(c: Configuration): Def.Initialize[Task[Seq[File]]] = directories(c, unmanagedResourceDirectories)

  private def directories(c: Configuration, key: SettingKey[Seq[File]]): Def.Initialize[Task[Seq[File]]] = Def.task {
    val data = settingsData.value
    existing(projects(c).value.flatMap(scope => (scope / key).get(data)).flatten)
  }

  /** The names of what the application has besides classes, in the given project products. */
  def resources(products: Classpath, converter: xsbti.FileConverter): Seq[String] =
    files(products, converter).flatMap(entries).filterNot(name => Compiled.exists(name.endsWith)).distinct.sorted

  private val Compiled = Seq(".class", ".tasty")

  private def entries(classes: File): Seq[String] =
    if classes.isDirectory then
      classes.allPaths.get().filter(_.isFile).map(file => IO.relativize(classes, file).get.replace('\\', '/'))
    else Using.resource(ZipFile(classes))(_.entries.asScala.filterNot(_.isDirectory).map(_.getName).toList)

  /** What a classpath consists of besides libraries: this project and those it depends on, each in a configuration. */
  private def projects(c: Configuration): Def.Initialize[Task[Seq[Scope]]] = Def.task {
    Classpaths
      .interSort(thisProjectRef.value, c, settingsData.value, buildDependencies.value)
      .map((project, configuration) => Scope(Select(project), Select(ConfigKey(configuration)), Zero, Zero))
  }

  /** Identifies what the projects themselves have on a classpath, whether it is a JAR or their directories. */
  def productIds(c: Configuration): Def.Initialize[Task[Set[String]]] = Def.taskDyn {
    val data = settingsData.value
    val scopes = projects(c).value
    val jars = scopes.flatMap(scope => (scope.rescope(packageBin.key) / artifactPath).get(data)).map(_.id)
    val products = scopes.flatMap(scope => (scope / exportedProductsVersioned).get(data))
    Def.value(products.join.map(entries => (jars ++ entries.flatten.map(_.data.id)).toSet))
  }

  private def existing(directories: Seq[File]): Seq[File] = directories.filter(_.isDirectory).distinct.sorted

  /** The libraries of a classpath, without what the build itself compiles. */
  def libraries(c: Configuration): Def.Initialize[Task[Classpath]] =
    Def.task(((c / unmanagedClasspath).value ++ managedJars(c).value).distinct)

  def files(classpath: Classpath, converter: xsbti.FileConverter): Seq[File] =
    classpath.map(entry => converter.toPath(entry.data).toFile)

  /** The group and artifact names of what a configuration resolves to. */
  def modules(report: UpdateReport, c: Configuration): Seq[ModuleID] =
    report.configuration(ConfigRef(c.name)).toSeq.flatMap(_.modules).filterNot(_.evicted).map(_.module)

  /** The JAR of a module. */
  def jar(report: UpdateReport, c: Configuration, group: String, name: String): Option[File] =
    report
      .configuration(ConfigRef(c.name))
      .toSeq
      .flatMap(_.modules)
      .find(module => !module.evicted && module.module.organization == group && module.module.name == name)
      .flatMap(_.artifacts.collectFirst { case (artifact, file) if artifact.extension == "jar" => file })

  /** Identifies the contents of the files that directories hold. */
  def contents(directories: Seq[File])(includesExtension: String => Boolean): Seq[String] =
    for
      directory <- directories
      file <- directory.allPaths.get().filter(file => file.isFile && includesExtension(file.ext)).sorted
    yield s"${IO.relativize(directory, file).getOrElse(file)}=${Hash.toHex(Hash(file))}"

  /** The variables that programs started by the build inherit. */
  def environment: Seq[String] = sys.env.toSeq.sorted.map(_ + "=" + _)

  /**
   * Runs an action unless it succeeded before with the same inputs, and what it made is still there. sbt's own cache does
   * not fit an action that writes a report or a directory: it only restores the result of the task.
   *
   * @param stamp the file that remembers the inputs and the outputs
   * @param output the directory that the action fills, if a later task needs it
   */
  def unlessUnchanged(stamp: File, inputs: Seq[String], output: Option[File] = None)(action: => Unit): Unit =
    // Names and sizes are enough to notice that files are missing.
    def made = output.toSeq.flatMap { directory =>
      directory.allPaths.get().filter(_.isFile).map(file => s"${IO.relativize(directory, file).get}=${file.length}").sorted
    }
    def fingerprint = Seq(inputs, made).map(lines => Hash.toHex(Hash(lines.mkString("\n")))).mkString("\n")
    if !stamp.isFile || IO.read(stamp) != fingerprint then
      IO.delete(stamp)
      action
      IO.write(stamp, fingerprint)
