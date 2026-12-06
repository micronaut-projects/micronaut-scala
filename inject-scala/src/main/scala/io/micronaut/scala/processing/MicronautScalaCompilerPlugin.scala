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
package io.micronaut.scala.processing

import dotty.tools.dotc.plugins.PluginPhase
import dotty.tools.dotc.plugins.StandardPlugin
import dotty.tools.io.JarArchive

import java.io.File
import java.net.URL
import java.net.URLClassLoader

/**
 * Scala 3 compiler plugin that adapts typed Scala symbols to Micronaut's Element API.
 */
final class MicronautScalaCompilerPlugin extends StandardPlugin:

  override val name: String = "micronaut-scala"
  override val description: String = "Generates Micronaut metadata for Scala 3 sources"
  /**
   * Documents the options the plugin accepts, so `-P:micronaut-scala:help` prints
   * something. Options are passed straight through to `VisitorContext.getOptions()`,
   * where Micronaut itself and any user `TypeElementVisitor` read them, so the set is
   * open by design and cannot be validated against a fixed list -- the same contract as
   * javac's `-A` options.
   */
  override val optionsHelp: Option[String] = Some(
    s"""  -P:$name:<key>=<value>   Sets a Micronaut processing option. An option given with
                                    no `=` is set to "true". Options are passed to
                                    VisitorContext.getOptions(), which Micronaut and any
                                    TypeElementVisitor on the compilation classpath may read,
                                    so the set is open and unrecognised keys are accepted.
       Well-known keys:
         micronaut.processing.incremental=true|false
         micronaut.processing.group=<maven group of the module being compiled>
         micronaut.processing.module=<name of the module being compiled>
         micronaut.processing.project.dir=<project directory>
         micronaut.processing.annotations=<comma-separated package prefixes>
         micronaut.processing.use.context.classloader=true|false"""
  )

  /**
   * The adapter, loaded once for this plugin instance. dotty keeps one plugin instance per
   * `ContextBase` and calls `init` again for every `Run` of it (`Plugins.addPluginPhases`, from
   * `Run.compileUnits`) -- a compilation whose macros suspend units runs twice, and an IDE or
   * REPL driver runs once per edit. Loading the adapter inside `init` built a new class loader,
   * and a fresh copy of every Micronaut class in it, per run, none of them ever released.
   */
  private lazy val delegate: AnyRef = MicronautScalaCompilerPlugin.delegate(getClass)

  override def init(options: List[String]): List[PluginPhase] =
    // The adapter is loaded in an isolated class loader so it can use Micronaut's
    // annotation-processing APIs without leaking compiler-plugin implementation
    // classes into the compiler's parent class loader.
    val initMethod = delegate.getClass.getMethod("init", classOf[List[?]])
    initMethod.invoke(delegate, options).asInstanceOf[List[PluginPhase]]

private object MicronautScalaCompilerPlugin:

  private val DelegateClassName = "io.micronaut.scala.processing.MicronautScalaCompilerPluginImpl"

  def delegate(pluginClass: Class[?]): AnyRef =
    val codeSource = pluginClass.getProtectionDomain.getCodeSource
    val urls = if codeSource == null then Array.empty[URL] else Array(codeSource.getLocation)
    val classLoader = MicronautScalaPluginClassLoader(urls, pluginClass.getClassLoader)
    Class.forName(DelegateClassName, true, classLoader).getDeclaredConstructor().newInstance()

private final class MicronautScalaPluginClassLoader(urls: Array[URL], parent: ClassLoader)
    extends URLClassLoader(urls, parent):

  private val platformClassLoader = ClassLoader.getPlatformClassLoader
  private val parentLoadsJavaCompiler = canLoadFromParent("javax.lang.model.element.Modifier")

  override protected def loadClass(name: String, resolve: Boolean): Class[?] =
    getClassLoadingLock(name).synchronized {
      var loaded = findLoadedClass(name)
      if loaded == null then
        loaded = loadUncachedClass(name)
      if resolve then
        resolveClass(loaded)
      loaded
    }

  private def loadUncachedClass(name: String): Class[?] =
    if name.startsWith("javax.lang.model.") then
      platformClassLoader.loadClass(name)
    else if isParentFirst(name) then
      loadFromParent(name)
    else
      try
        findClass(name)
      catch
        case _: ClassNotFoundException => loadFromParent(name)

  private def loadFromParent(name: String): Class[?] =
    try
      getParent.loadClass(name)
    catch
      case parentFailure: ClassNotFoundException =>
        try
          platformClassLoader.loadClass(name)
        catch
          case _: ClassNotFoundException =>
            try
              findClass(name)
            catch
              case _: ClassNotFoundException => throw parentFailure

  private def isParentFirst(name: String): Boolean =
    name.startsWith("scala.") ||
      name.startsWith("dotty.") ||
      name.startsWith("java.") ||
      name.startsWith("jdk.") ||
      name.startsWith("io.micronaut.core.") ||
      (parentLoadsJavaCompiler && isParentMicronautApi(name)) ||
      name == "io.micronaut.scala.processing.MicronautScalaCompilerPlugin" ||
      name == "io.micronaut.scala.processing.MicronautScalaCompilerPlugin$"

  private def isParentMicronautApi(name: String): Boolean =
    name.startsWith("io.micronaut.aop.") ||
      name.startsWith("io.micronaut.context.") ||
      name.startsWith("io.micronaut.expressions.context.") ||
      name.startsWith("io.micronaut.inject.annotation.") ||
      name.startsWith("io.micronaut.inject.ast.") ||
      name.startsWith("io.micronaut.inject.processing.") ||
      name.startsWith("io.micronaut.inject.visitor.") ||
      name.startsWith("io.micronaut.inject.writer.") ||
      name.startsWith("io.micronaut.sourcegen.")

  private def canLoadFromParent(name: String): Boolean =
    try
      getParent.loadClass(name)
      true
    catch
      case _: ClassNotFoundException =>
        false
      case _: LinkageError =>
        false

