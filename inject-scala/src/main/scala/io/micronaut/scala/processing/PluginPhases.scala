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

import dotty.tools.dotc.CompilationUnit
import dotty.tools.dotc.core.Contexts.Context
import dotty.tools.dotc.core.Symbols.Symbol
import dotty.tools.dotc.plugins.PluginPhase
import dotty.tools.dotc.report
import dotty.tools.dotc.transform.Pickler
import dotty.tools.dotc.transform.PostTyper
import dotty.tools.dotc.util.NoSourcePosition
import dotty.tools.dotc.util.SrcPos
import dotty.tools.io.JarArchive
import io.micronaut.inject.processing.ProcessingException
import io.micronaut.scala.processing.visitor.ScalaClassData
import io.micronaut.scala.processing.visitor.ScalaPackageData
import io.micronaut.scala.processing.visitor.ScalaProcessingEngine
import io.micronaut.scala.processing.visitor.ScalaUnchangedClasses

import java.io.File
import java.util.IdentityHashMap as JIdentityHashMap
import java.util.LinkedHashMap
import java.util.Map as JMap
import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters.*

final class MicronautScalaCompilerPluginImpl:

  def init(options: List[String]): List[PluginPhase] =
    val state = ProcessingState(parseOptions(options))
    List(TypeVisitorPhase(state), BeanDefinitionPhase(state))

  private def parseOptions(options: List[String]): JMap[String, String] =
    val parsed = LinkedHashMap[String, String]()
    options.foreach { option =>
      val separator = option.indexOf('=')
      if separator > -1 then
        parsed.put(option.substring(0, separator), option.substring(separator + 1))
      else
        parsed.put(option, "true")
    }
    parsed

private final class ProcessingState(options: JMap[String, String]):

  private var engine: ScalaProcessingEngine | Null = null
  /**
   * The model caches; see [[ScalaModelExtractor.ExtractionCaches]]. One instance for the life
   * of the plugin, cleared at each run: the engine captures a context carrying it, and a run
   * must not leave that context pointing at another run's symbols.
   */
  private val caches = ScalaModelExtractor.ExtractionCaches()

  /**
   * The run-level context processing uses: the one the phase's `runOn` is given, not the
   * context of whichever compilation unit happened to be extracted first. That one carries the
   * first unit as its source, and the reporter keys its duplicate suppression by the
   * context's source rather than the diagnostic's, so an error at the same offset of a second
   * file was dropped as a repeat of the first file's.
   */
  private var runContext: Context | Null = null

  /**
   * Starts a run: forgets what an earlier run modelled, since symbols and types do not survive
   * a run, and everything that run's processing held.
   *
   * dotty builds the plugin's phases afresh for every `Run`, so in practice this state is new
   * each time; resetting here keeps it correct should a state ever be reused.
   */
  def startRun()(using ctx: Context): Unit =
    caches.clear()
    finishRun()
    engine = null
    outputReported = false
    outputUsable = true
    runContext = ctx

  /** Releases what the run's processing holds open; see `ScalaProcessingEngine.close`. */
  def finishRun(): Unit =
    val current = engine
    if current != null then
      current.close()

  /**
   * The given context with this plugin's caches attached, for extraction and for the visitors.
   * With `-Ydebug` the compiler throws an error of its own when it comes across a missing class,
   * so that is off here; see [[MissingClassReporter]].
   */
  def cachingContext(using ctx: Context): Context =
    if ctx.property(ScalaModelExtractor.ExtractionCachesKey).isDefined then ctx
    else
      ctx.fresh
        .setProperty(ScalaModelExtractor.ExtractionCachesKey, caches)
        .setReporter(MissingClassReporter(ctx.reporter))
        .setSetting(ctx.settings.Ydebug, false)
  private var outputReported = false
  private var outputUsable = true

  // Every entry point that would build the engine asks first: building it creates the output
  // directory, so asking only once the visitors were about to run -- after the first unit's
  // classes had already been added -- created a directory from a path that is not one.
  def addClasses(classes: List[ScalaClassData])(using ctx: Context): Unit =
    if !usableOutput then
      return
    try
      engineInstance.addClasses(classes.asJava)
    catch
      case exception: ProcessingException =>
        reportProcessingException(exception)

  def addPackages(packages: List[ScalaPackageData])(using ctx: Context): Unit =
    if packages.nonEmpty && usableOutput then
      try
        engineInstance.addPackages(packages.asJava)
      catch
        case exception: ProcessingException =>
          reportProcessingException(exception)

  def addDocumentation(comments: JMap[Object, String])(using ctx: Context): Unit =
    if !comments.isEmpty && usableOutput then
      try
        engineInstance.addDocumentation(comments)
      catch
        case exception: ProcessingException =>
          reportProcessingException(exception)

  def processTypeVisitors()(using ctx: Context): Unit =
    if !usableOutput then
      return
    try
      engineInstance.processTypeVisitors()
    catch
      case exception: ProcessingException =>
        reportProcessingException(exception)

  /**
   * Whether the compiler's output can be written to at all, reported once.
   *
   * `-d` may name a jar, which scalac supports and this plugin does not: generated classes
   * go through `java.io.File`, not the compiler's `AbstractFile`. Without this the plugin
   * ran anyway and died inside the writer with
   * `ClassGenerationException: Unable to generate Bean entry at path: META-INF/micronaut/...`,
   * a crash report rather than a diagnostic. Reporting is not enough on its own -- the engine
   * is constructed lazily inside the generating phase, by which point the phase's own
   * runnability has already been decided -- so processing is skipped outright.
   */
  private def usableOutput(using ctx: Context): Boolean =
    if outputReported then
      outputUsable
    else
      outputReported = true
      val value = ctx.settings.outputDir.valueIn(ctx.settingsState)
      // Detected by type, not by path or `isDirectory`, because neither says what it looks
      // like it says: for `-d out.jar` the setting is a `JarArchive` whose `path` is "/" and
      // whose `isDirectory` is true. The plugin was therefore not writing "into a directory
      // beside the jar" as this was first described -- it was writing to the filesystem root.
      //
      // An output with no file behind it -- the `VirtualDirectory` the REPL, worksheets and other
      // embedded drivers compile to -- is not one either. Its `path` is only its name, so the
      // generated classes went to a directory of that name under the working directory, which
      // nothing loads, and the compilation reported success without a single bean.
      val problem =
        if value.isInstanceOf[JarArchive] then
          Some("micronaut-scala cannot write to an archive output. Compile to a directory with -d and package it afterwards.")
        else if value.file == null then
          Some(
            s"micronaut-scala cannot write to an in-memory output ('${value.path}'): generated classes are " +
              "written as files. Compile to a directory with -d."
          )
        else None
      outputUsable = problem.isEmpty
      problem.foreach(message => report.error(message))
      outputUsable

  def processBeanDefinitions()(using ctx: Context): Unit =
    if usableOutput then
      try
        engineInstance.processBeanDefinitions()
        registerOutputs()
      catch
        case exception: ProcessingException =>
          reportProcessingException(exception)
      finally
        finishRun()

  /**
   * Tells the incremental compiler which source each generated file belongs to, as the compiler
   * does for the classes it writes, so that Zinc deletes the file when the source is deleted or
   * compiled again. Without it a deleted bean was still a bean after an incremental build.
   *
   * They are registered as local classes, which are products of a source and nothing more. A
   * non-local class would also have to be a class of the API which Zinc extracts from the source.
   *
   * A class is only registered if everything it was generated for is known and in one source of
   * this run. An aggregating visitor can generate one class for several sources, a registry for
   * example. Zinc would delete it with one of them, and nothing would write it again for the others.
   */
  private def registerOutputs()(using ctx: Context): Unit =
    val callback = ctx.incCallback
    val run = ctx.run
    if callback != null && run != null then
      val sources = run.units.map(_.source).toSet
      engineInstance.generatedClasses().asScala.foreach { generated =>
        generated.origins.asScala.map(sourcePosition(_).sourcePos.source).distinct.toList match
          case List(source) if sources.contains(source) =>
            generated.files.asScala.foreach(callback.generatedLocalClass(source, _))
          case _ =>
      }

  private def engineInstance(using unitContext: Context): ScalaProcessingEngine =
    var current = engine
    if current == null then
      val run = runContext
      given ctx: Context = if run == null then unitContext else run
      current = ScalaProcessingEngine(
        outputDirectory,
        classpath.asJava,
        options,
        name => ScalaModelExtractor.resolveAnnotationType(name)(using cachingContext),
        name => ScalaModelExtractor.resolveClasspathClass(name)(using cachingContext),
        (name, bytes) => ScalaModelExtractor.resolvePackageFromClassFile(name, bytes)(using cachingContext),
        (message, element) => reportAt(sourcePosition(element))(report.inform(message, _)),
        (message, element) => reportAt(sourcePosition(element))(report.warning(message, _)),
        (message, element) => reportAt(sourcePosition(element))(report.error(message, _))
      )
      current.setOverrideResolver(OverrideResolver(() => cachingContext))
      // Only an incremental build says what is left in the output directory is still current
      if ctx.incCallback != null then
        val compiled = CompiledClasses(outputDirectory.toPath)
        current.setUnchangedClasses(new ScalaUnchangedClasses:
          def names(): java.util.Collection[String] = compiled.names(using cachingContext).asJava

          def packageObject(name: String): ScalaPackageData | Null =
            compiled.packageObject(name)(using cachingContext)
              .map(ScalaModelExtractor.packageObjectData(name, _)(using cachingContext)).orNull

          def documentation(nativeType: Object): String | Null =
            nativeType match
              case symbol: Symbol => compiled.documentation(symbol)(using cachingContext).orNull
              case ClassExtractor.ModuleFactory(module) => compiled.documentation(module)(using cachingContext).orNull
              case _ => null

          def constantValue(nativeType: Object, typeValue: Object | Null): Object | Null =
            nativeType match
              case symbol: Symbol => compiled.literal(symbol, typeValue)(using cachingContext)
              case _ => typeValue

          def isInvalidated(failure: Throwable): Boolean = CompiledClasses.isInvalidated(failure)
        )
      engine = current
    current

  /**
   * Reports through a context whose source is the diagnostic's own file. The reporter hides a
   * diagnostic at a position it has already reported, and looks the position up under the
   * context's source, so reporting every file's diagnostics through one context made two
   * files' errors at the same offset look like one repeated error.
   */
  private def reportAt(position: SrcPos)(issue: SrcPos => Context ?=> Unit)(using ctx: Context): Unit =
    val source = position.sourcePos.source
    if source.exists then issue(position)(using ctx.withSource(source))
    else issue(position)

  /** The directory generated classes are written to; see `usableOutput`. */
  private def outputDirectory(using ctx: Context): File =
    val value = ctx.settings.outputDir.valueIn(ctx.settingsState)
    val output = File(value.path)
    if !output.isDirectory && !output.mkdirs() && !output.isDirectory then
      report.error(s"micronaut-scala could not create the output directory '${output.getPath}'")
    output

  private def classpath(using ctx: Context): List[File] =
    val value = ctx.settings.classpath.valueIn(ctx.settingsState)
    value.split(File.pathSeparator).toList.filter(_.nonEmpty).map(File(_))

  private def reportProcessingException(exception: ProcessingException)(using Context): Unit =
    val message = exception.getMessage
    val position = sourcePosition(exception.getOriginatingElement)
    val text = if message != null && !message.isBlank then message else processingExceptionMessage(exception)
    reportAt(position)(report.error(text, _))

  // Every extracted record keeps the dotty tree or symbol it came from as its native
  // type, and both `Positioned` and `Symbol` are already `SrcPos`. Without this the
  // whole diagnostic channel is just strings, so `report.error` falls back to
  // `NoSourcePosition` and every Micronaut error -- `@Inject` on a final field, an
  // invalid `@ConfigurationProperties`, any visitor `fail(...)` -- is printed with no
  // file, line or caret.
  private def sourcePosition(nativeType: Object | Null): SrcPos =
    nativeType match
      case position: SrcPos => position
      case _ => NoSourcePosition

  private def processingExceptionMessage(exception: ProcessingException): String =
    val element = exception.getElement
    val elementDescription = if element == null then "" else s" [${element.getName}]"
    s"Error processing Scala element$elementDescription: ${exceptionMessage(exception)}"

  /**
   * The first non-blank message in a cause chain.
   *
   * The chain is followed with a set of the exceptions already seen. Comparing only
   * against the head caught a two-element cycle and nothing deeper: a chain of
   * `a -> b -> c -> b` never returns to `a`, so the walk ran forever and hung the
   * compiler on a diagnostic.
   */
  private def exceptionMessage(exception: Throwable): String =
    val visited = java.util.IdentityHashMap[Throwable, java.lang.Boolean]()
    var current: Throwable | Null = exception
    var fallback: Throwable = exception
    var searching = true
    while searching do
      val candidate = current
      if candidate == null || visited.put(candidate, java.lang.Boolean.TRUE) != null then
        searching = false
      else
        fallback = candidate
        val message = candidate.getMessage
        if message != null && !message.isBlank then
          return message
        current = candidate.getCause
    val stackTrace = fallback.getStackTrace
    if stackTrace.isEmpty then fallback.getClass.getName
    else s"${fallback.getClass.getName} at ${stackTrace(0)}"

private object TypeVisitorPhase:
  val PhaseName = "micronaut-scala-type-visitors"

private final class TypeVisitorPhase(state: ProcessingState) extends PluginPhase:

  override val phaseName: String = TypeVisitorPhase.PhaseName
  override val runsAfter: Set[String] = Set(PostTyper.name)
  override val runsBefore: Set[String] = Set(BeanDefinitionPhase.PhaseName)

  // Collected across every unit before any is extracted, so a class can see the defaults
  // of an annotation declared in a different file of the same compilation.
  private var annotationDefaults: Map[String, Map[String, Object]] = Map.empty

  override def run(using Context): Unit =
    val caching = state.cachingContext
    val classes = ScalaModelExtractor.collect(summon[Context].compilationUnit, annotationDefaults)(using caching)
    val packages = ScalaModelExtractor.collectPackages(summon[Context].compilationUnit, annotationDefaults)(using caching)
    state.addClasses(classes)
    state.addPackages(packages)
    state.addDocumentation(ScalaModelExtractor.documentation(classes, packages))

  // `Phase.runOn` invokes `run` only for units that pass `ctx.run.enterUnit(unit)`, and a
  // unit that suspends on a macro is dropped from the list entirely, so counting `run`
  // calls against `ctx.run.units.size` is not a reliable "seen them all" signal. `runOn`
  // itself is called exactly once per phase per run, after every unit, which is the point
  // the visitor pass actually wants.
  override def runOn(units: List[CompilationUnit])(using Context): List[CompilationUnit] =
    annotationDefaults = ScalaModelExtractor.annotationDefaults(units)
    state.startRun()
    val processed = super.runOn(units)
    state.processTypeVisitors()(using state.cachingContext)
    // With errors reported, dotty runs no later phase (`Phase.isRunnable`), so the bean
    // definition phase that would otherwise release the run's resources never comes.
    if summon[Context].reporter.hasErrors then
      state.finishRun()
    processed

private object BeanDefinitionPhase:
  val PhaseName = "micronaut-scala-bean-definitions"

private final class BeanDefinitionPhase(state: ProcessingState) extends PluginPhase:

  override val phaseName: String = BeanDefinitionPhase.PhaseName
  override val runsAfter: Set[String] = Set(TypeVisitorPhase.PhaseName)
  override val runsBefore: Set[String] = Set(Pickler.name)

  // Generation is a whole-compilation step, not a per-unit one.
  override def run(using Context): Unit = ()

  override def runOn(units: List[CompilationUnit])(using Context): List[CompilationUnit] =
    val processed = super.runOn(units)
    state.processBeanDefinitions()
    processed

