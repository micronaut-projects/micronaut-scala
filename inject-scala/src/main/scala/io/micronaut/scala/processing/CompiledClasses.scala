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

import dotty.tools.dotc.core.Contexts.Context
import dotty.tools.dotc.report
import dotty.tools.dotc.core.Denotations.StaleSymbol
import dotty.tools.dotc.core.{Flags, MissingType}
import dotty.tools.dotc.core.Symbols.Symbol
import dotty.tools.dotc.core.tasty.{CommentUnpickler, DottyUnpickler, TastyUnpickler}
import dotty.tools.tasty.TastyBuffer.Addr
import io.micronaut.scala.processing.SymbolUtils.{className, classSymbolForName, hasFlag, isUsableClass}

import java.io.File
import java.nio.file.{Files, Path}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/**
 * The Scala classes an earlier compilation left in the output directory. An incremental build
 * deletes those of the sources it compiles again, or which are gone, before it runs the compiler,
 * so what is there is the rest of the module.
 *
 * @param output The class output directory
 */
private[processing] final class CompiledClasses(output: Path):

  private var classNames: List[String] | Null = null
  private val comments = mutable.HashMap.empty[String, Option[CommentUnpickler]]
  private val literals = mutable.HashMap.empty[String, Option[TastyLiterals]]

  /** The names of the classes, nested ones included, in the order of those of their files. */
  def names(using Context): List[String] =
    var found = classNames
    if found == null then
      found = readNames
      classNames = found
    found

  private def readNames(using Context): List[String] =
    topLevelNames.flatMap { name =>
      reading(name) {
        List(name, name + "$").map(classSymbolForName)
          .filter(symbol => isUsableClass(symbol) && !hasFlag(symbol, Flags.JavaDefined))
          .flatMap(withNestedClasses)
          .map(className)
      }
    }.distinct

  /** The object of a package, unless it has none or that is compiled now. */
  def packageObject(packageName: String)(using Context): Option[Symbol] =
    val name = if packageName.isEmpty then "package" else packageName + ".package"
    if !Files.exists(classFile(name)) then None
    else
      reading(name) {
        List(classSymbolForName(name + "$")).filter(symbol => isUsableClass(symbol) && symbol.denot.isPackageObject)
      }.headOption

  /**
   * The documentation comment of a declaration of one of the classes. The compiler does not read
   * the comments of a class file unless a setting says so before the first class is read. It
   * does keep where in the file it read a declaration, by which the file has the comments.
   */
  def documentation(symbol: Symbol)(using Context): Option[String] =
    if !symbol.exists || !symbol.coord.isIndex || hasFlag(symbol, Flags.Synthetic) then None
    else
      val name = fileName(symbol)
      // That of an object can be with the value or the class it consists of
      val declarations = if hasFlag(symbol, Flags.ModuleClass) then List(symbol, symbol.sourceModule) else List(symbol)
      for
        unpickler <- comments.getOrElseUpdate(name, readComments(name))
        comment <- declarations.filter(_.coord.isIndex)
          .flatMap(declaration => unpickler.commentAt(Addr(declaration.coord.toIndex))).headOption
      yield comment.raw

  /**
   * The literal a field is initialized with, as the tree of a field that is compiled now has it, or
   * the given value if the field is not of one of the classes.
   */
  def literal(field: Symbol, otherwise: Object | Null)(using Context): Object | Null =
    if !field.exists || !field.coord.isIndex || field.isClass || hasFlag(field, Flags.JavaDefined) then otherwise
    else
      val name = fileName(field)
      literals.getOrElseUpdate(name, tasty(name).map(TastyLiterals(_))) match
        case Some(file) => if hasFlag(field, Flags.Mutable) then null else file.at(Addr(field.coord.toIndex)).orNull
        case None => otherwise

  /** Reads a class, or fails the compilation: without it the visitors would write what is incomplete. */
  private def reading[A](name: String)(read: => List[A])(using Context): List[A] =
    try read
    catch
      case NonFatal(failure) =>
        if !CompiledClasses.isInvalidated(failure) then
          report.error(s"Error reading [$name], which is not compiled again: $failure")
        Nil

  private def fileName(symbol: Symbol)(using Context): String = className(symbol.topLevelClass).stripSuffix("$")

  private def classFile(name: String): Path = output.resolve(name.replace('.', File.separatorChar) + ".class")

  private def topLevelNames: List[String] =
    if !Files.isDirectory(output) then Nil
    else
      val files = Files.walk(output)
      try
        files.iterator.asScala
          .filter(_.getFileName.toString.endsWith(CompiledClasses.TastySuffix))
          .map(file => output.relativize(file).toString.stripSuffix(CompiledClasses.TastySuffix))
          // The build tool may leave the file of a class it deleted. The other files are of the
          // definitions outside of a class, which are no classes
          .filter(name => Files.exists(output.resolve(name + ".class")) && !name.endsWith("$package"))
          .map(_.replace(File.separatorChar, '.'))
          .toList
          .sorted
      finally files.close()

  private def withNestedClasses(symbol: Symbol)(using Context): List[Symbol] =
    symbol :: symbol.info.decls.toList
      .filter(member => member.isClass && !hasFlag(member, Flags.Synthetic))
      .flatMap(withNestedClasses)

  private def readComments(name: String): Option[CommentUnpickler] =
    tasty(name).flatMap(TastyUnpickler(_).unpickle(DottyUnpickler.CommentsSectionUnpickler()))

  private def tasty(name: String): Option[Array[Byte]] =
    val file = output.resolve(name.replace('.', File.separatorChar) + CompiledClasses.TastySuffix)
    Option.when(Files.isRegularFile(file))(Files.readAllBytes(file))

private[processing] object CompiledClasses:
  private val TastySuffix = ".tasty"

  /**
   * Whether a class cannot be read because of what a source compiled now no longer has. Its own
   * source is compiled again next, and the visitors see it with that.
   */
  def isInvalidated(failure: Throwable): Boolean =
    failure match
      case _: MissingType | _: StaleSymbol => true
      case _ => false
