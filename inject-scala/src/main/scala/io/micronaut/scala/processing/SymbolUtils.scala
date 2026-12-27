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
import dotty.tools.dotc.ast.tpd
import dotty.tools.dotc.core.Annotations
import dotty.tools.dotc.core.Annotations.Annotation
import dotty.tools.dotc.core.Constants
import dotty.tools.dotc.core.Contexts.Context
import dotty.tools.dotc.core.Flags
import dotty.tools.dotc.core.NameKinds
import dotty.tools.dotc.core.NameOps.*
import dotty.tools.dotc.core.Names
import dotty.tools.dotc.core.Comments
import dotty.tools.dotc.core.Symbols
import dotty.tools.dotc.core.Symbols.ClassSymbol
import dotty.tools.dotc.core.Symbols.Symbol
import dotty.tools.dotc.core.Types.AnnotatedType
import dotty.tools.dotc.core.TypeErasure
import dotty.tools.dotc.transform.ValueClasses
import dotty.tools.dotc.core.Types.AndType
import dotty.tools.dotc.core.Types.AppliedType
import dotty.tools.dotc.core.Types.ConstantType
import dotty.tools.dotc.core.Types.ExprType
import dotty.tools.dotc.core.Types.JavaArrayType
import dotty.tools.dotc.core.Types.MethodType
import dotty.tools.dotc.core.Types.NoType
import dotty.tools.dotc.core.Types.OrType
import dotty.tools.dotc.core.Types.Type
import dotty.tools.dotc.core.Types.TypeBounds
import dotty.tools.dotc.core.Types.TypeProxy
import dotty.tools.dotc.core.Types.TypeRef
import dotty.tools.dotc.plugins.PluginPhase
import dotty.tools.dotc.plugins.StandardPlugin
import dotty.tools.dotc.report
import dotty.tools.dotc.transform.Pickler
import dotty.tools.dotc.transform.PostTyper
import dotty.tools.dotc.util.NoSourcePosition
import dotty.tools.dotc.util.Property
import dotty.tools.dotc.util.SourcePosition
import dotty.tools.dotc.util.Spans.Span
import dotty.tools.dotc.util.SrcPos
import io.micronaut.inject.ast.ElementModifier
import io.micronaut.inject.processing.ProcessingException
import io.micronaut.scala.processing.visitor.ScalaAnnotationData
import io.micronaut.scala.processing.visitor.ScalaAnnotationMemberData
import io.micronaut.scala.processing.visitor.ScalaAnnotationTypeData
import io.micronaut.scala.processing.visitor.ClassFileParameterAnnotations
import io.micronaut.scala.processing.visitor.ScalaClassValueData
import io.micronaut.scala.processing.visitor.ScalaClassData
import io.micronaut.scala.processing.visitor.ScalaFieldData
import io.micronaut.scala.processing.visitor.ScalaMethodData
import io.micronaut.scala.processing.visitor.ScalaParameterData
import io.micronaut.scala.processing.visitor.ScalaModuleInstance
import io.micronaut.scala.processing.visitor.ScalaProcessingEngine
import io.micronaut.scala.processing.visitor.ScalaPropertyData
import io.micronaut.scala.processing.visitor.ScalaTypeData

import dotty.tools.io.JarArchive

import java.io.File
import java.net.URL
import java.net.URLClassLoader
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.Locale
import java.util.IdentityHashMap as JIdentityHashMap
import java.util.Map as JMap
import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*


import AnnotationExtractor.*
import ExtractionContext.{*, given}

private[processing] object SymbolUtils:

  /**
   * The symbol behind whatever an element reports as its native type, which is a tree for some
   * kinds of declaration and the symbol itself for others.
   */
  def symbolOf(nativeType: Object)(using Context): Option[Symbol] =
    nativeType match
      case symbol: Symbol => Some(symbol)
      case tree: tpd.Tree @unchecked => Some(tree.symbol)
      case _ => None

  /**
   * An `object` with a static instance: one at the top level or nested in another `object`. An
   * `object` nested in a class is a member of each instance of that class, with no static
   * `MODULE$` to produce it from, so it cannot be a bean at all.
   */
  def isStaticObject(symbol: Symbol)(using Context): Boolean =
    hasFlag(symbol, Flags.ModuleClass) && symbol.isStatic

  /**
   * An annotated `object` that is not static is reported and left out: modelling it as a
   * factory of `MODULE$` like a static one generated a bean that failed when the context first
   * created it, because the class has no such field.
   */
  def isUnusableObject(symbol: Symbol)(using Context, AnnotationDefaults): Boolean =
    if hasFlag(symbol, Flags.ModuleClass) && !isStaticObject(symbol) && annotations(symbol).nonEmpty then
      report.warning(
        s"micronaut-scala ignores the annotations of object ${symbol.name.stripModuleClassSuffix}: an object " +
          "nested in a class has no static instance, so Micronaut cannot use it. Declare it at the top " +
          "level or inside another object.",
        symbol.srcPos
      )
      true
    else false

  /**
   * The classes declared inside a class. A Java class's static nested classes live on its
   * module class, and each of them has a module class of its own for *its* statics; those are
   * the compiler's device, not types the class file declares, and are left out.
   *
   * A static Scala `object` that is not modelled -- one without annotations, as most are; see
   * [[resolveClasspathClass]] -- stands for the classes declared in it, recursively. javac
   * reaches `Outer.Group.Inner` through the class `Outer.Group$`, which has no element here,
   * and a walk over nested types stopped at it. Only an object no class stands for, though: one
   * with a companion class is reached through that class, whose own members its classes are
   * (see `statics` below), and flattening it as well listed `Outer.Group.Inner` as a member of
   * `Outer`. An object nested in a class is left as it is: its classes belong to each instance,
   * and the model of the same class from source does not list them either.
   */
  def nestedClassNames(symbol: ClassSymbol, java: Boolean)(using Context, AnnotationDefaults): List[String] =
    def declaredClasses(owner: Symbol): List[Symbol] =
      owner.info.decls.toList.filter { member =>
        member.isClass && !hasFlag(member, Flags.Synthetic) && !(java && hasFlag(member, Flags.ModuleClass))
      }
    def throughObjects(member: Symbol): List[Symbol] =
      if !java && isStaticObject(member) && annotations(member).isEmpty && !member.linkedClass.exists then
        declaredClasses(member).flatMap(throughObjects)
      else List(member)
    // The classes of a static companion `object` too: their class files name the companion
    // class as their outer class, so javac lists `Outer.Inner` among the members of `Outer`.
    val statics =
      if symbol.companionModule == Symbols.NoSymbol then Nil
      else if java || isStaticObject(symbol.companionModule.moduleClass) then
        declaredClasses(symbol.companionModule.moduleClass)
      else Nil
    (declaredClasses(symbol) ++ statics).flatMap(throughObjects).map(className).distinct

  /**
   * The direct subtypes of a sealed class, in the order they are declared. The compiler records an
   * `object` by its value, and what cannot be named -- an enum constant, an anonymous class -- by
   * a value or by the sealed class itself; only the first of these has a class to report.
   */
  def permittedClasses(symbol: Symbol)(using Context): List[Symbol] =
    if !hasFlag(symbol, Flags.Sealed) then Nil
    else
      symbol.children
        .map(child => if child.isTerm && hasFlag(child, Flags.Module) then child.moduleClass else child)
        .filter(child => child.isClass && child != symbol)
        .distinct

  /**
   * A method or constructor read from its symbol, for a class the compiler read from the
   * classpath. The tree form reads the same things from the definition; a classpath class has
   * no definition to read, and everything needed is on the symbol.
   */
  def overriddenDeclarations(symbol: Symbol)(using Context): List[Symbol] =
    if symbol == Symbols.NoSymbol || !symbol.isTerm || symbol.isConstructor || hasFlag(symbol, Flags.Private) then
      Nil
    else
      symbol.allOverriddenSymbols
        .filter(overridden => overridden != Symbols.NoSymbol && overridden.isTerm)
        .toList

  /**
   * A Java declaration's annotations as its class file has them, for the parameters dotty does
   * not read; see [[ClassFileParameterAnnotations]].
   */
  /**
   * The binary name of the class a nested class is declared in, or `null` at the top level.
   * The compiler keeps a Java class's static members -- its static nested classes among them --
   * on the companion module class; the enclosing class the language knows is the class itself.
   */
  def enclosingClassName(symbol: Symbol)(using Context): String | Null =
    val owner = symbol.owner
    if owner == Symbols.NoSymbol || !owner.isClass || hasFlag(owner, Flags.PackageClass) then null
    else if hasFlag(owner, Flags.JavaDefined) && hasFlag(owner, Flags.ModuleClass) && owner.linkedClass != Symbols.NoSymbol then
      className(owner.linkedClass)
    else className(owner)

  /**
   * Whether a class is a user-declared value class, mirroring dotty's own
   * `SymUtils.isDerivedValueClass`. `scala.Int` and friends also derive from `AnyVal`, and
   * `AnyVal` itself is a value class, so neither can be treated as one to unbox.
   */
  def isDerivedValueClass(symbol: Symbols.ClassSymbol)(using Context): Boolean =
    val denotation = symbol.denot
    !denotation.isRefinementClass
      && denotation.isValueClass
      && (denotation.initial.symbol ne Symbols.defn.AnyValClass)
      && !denotation.isPrimitiveValueClass

  def typeName(tpe: Type)(using Context): String =
    val symbol = tpe.classSymbol
    if symbol != Symbols.NoSymbol then
      className(symbol)
    else
      tpe.show

  def className(symbol: Symbol)(using Context): String =
    // Called more than anything else here, and the compiler assembles the binary name anew each
    // time. Cached where a run's caches are in scope; the few callers without them pay the price.
    caches match
      case Some(run) =>
        val cached = run.classNames.get(symbol)
        if cached != null then cached
        else
          val computed = uncachedClassName(symbol)
          run.classNames.put(symbol, computed)
          computed
      case None => uncachedClassName(symbol)

  def uncachedClassName(symbol: Symbol)(using Context): String =
    if hasFlag(symbol, Flags.JavaDefined) &&
        symbol.owner != Symbols.NoSymbol &&
        symbol.owner.isClass &&
        !hasFlag(symbol.owner, Flags.PackageClass)
    then
      // The static members of a Java class belong to a module class of the compiler's own, which
      // has no class file: `Outer.Middle.Inner` is `Outer$Middle$Inner`, not `Outer$Middle$$Inner`.
      val name = if hasFlag(symbol, Flags.ModuleClass) then symbol.name.stripModuleClassSuffix else symbol.name
      s"${className(symbol.owner)}$$$name"
    else
      val binaryName = symbol.denot.binaryClassName
      if binaryName == null || binaryName.isBlank then
        symbol.showFullName
      else
        binaryName

  def companionClassName(symbol: Symbol)(using Context): Option[String] =
    if hasFlag(symbol, Flags.ModuleClass) then
      val name = className(symbol)
      if name.endsWith("$") then Some(name.stripSuffix("$")) else None
    else
      None

  def isEnumConstant(symbol: Symbol)(using Context): Boolean =
    symbol != Symbols.NoSymbol &&
      (hasAllFlags(symbol, Flags.EnumValue) ||
        (symbol.isTerm && hasAllFlags(symbol, Flags.JavaDefined | Flags.Enum)) ||
        hasAllFlags(symbol, Flags.EnumCase))

  def modifiers(symbol: Symbol)(using Context): Set[ElementModifier] =
    val modifiers = LinkedHashSet[ElementModifier]()
    // dotty leaves `Flags.Private` unset for a qualified `private[pkg]`, which is already
    // the right answer: it compiles to a public member.
    if hasFlag(symbol, Flags.Private) then modifiers.add(ElementModifier.PRIVATE)
    // Scala's `protected` means subclass-only, which the JVM cannot express -- JVM
    // `protected` also grants package access -- so scalac emits both `protected` and
    // `protected[pkg]` members as *public* and enforces the restriction at compile time.
    // Reporting them as protected made Micronaut refuse to inject or introspect members it
    // could legally call. A Java-defined member really is JVM-protected.
    if hasFlag(symbol, Flags.Protected) && hasFlag(symbol, Flags.JavaDefined) then modifiers.add(ElementModifier.PROTECTED)
    // A trait is abstract as a Java interface is, which javac reports as `abstract` too. The
    // compiler marks it `Trait` without `Abstract`, so a trait reported none.
    if hasFlag(symbol, Flags.Deferred) || hasFlag(symbol, Flags.Abstract) || (symbol.isClass && hasFlag(symbol, Flags.Trait)) then
      modifiers.add(ElementModifier.ABSTRACT)
    // An `object` compiles to a final class, which the compiler does not flag as one.
    if hasFlag(symbol, Flags.Final) || (hasFlag(symbol, Flags.ModuleClass) && !hasFlag(symbol, Flags.JavaDefined)) then
      modifiers.add(ElementModifier.FINAL)
    if symbol.isClass && hasFlag(symbol, Flags.Sealed) then modifiers.add(ElementModifier.SEALED)
    if hasFlag(symbol, Flags.JavaStatic) || isStaticNestedClass(symbol) then modifiers.add(ElementModifier.STATIC)
    // The compiler keeps a Java member's `transient`, `volatile` and `native` as annotations
    // of its own; Scala spells the same three the same way.
    if symbol.hasAnnotation(Symbols.defn.TransientAnnot) then modifiers.add(ElementModifier.TRANSIENT)
    if symbol.hasAnnotation(Symbols.defn.VolatileAnnot) then modifiers.add(ElementModifier.VOLATILE)
    if symbol.hasAnnotation(Symbols.defn.NativeAnnot) then modifiers.add(ElementModifier.NATIVE)
    // A Java member that is neither public nor private is package-private, which the compiler
    // records as a private-within of its package; Micronaut reads package-private as none of
    // the three, and generates reflective access for one it cannot call from another package.
    // Reporting it public made the generated code call it directly. A Scala `private[pkg]`
    // compiles to a public member and stays one.
    val packagePrivate = hasFlag(symbol, Flags.JavaDefined) && symbol.privateWithin != Symbols.NoSymbol
    if !modifiers.contains(ElementModifier.PRIVATE) && !modifiers.contains(ElementModifier.PROTECTED) && !packagePrivate then
      modifiers.add(ElementModifier.PUBLIC)
    modifiers.asScala.toSet

  /**
   * Whether a Scala class compiles to a static nested class: one declared in an `object`, whose
   * instances need no enclosing instance, as `static` means in Java. Every `object` was reported
   * static for being one, which said of a top-level `object` what javac says of no top-level
   * class, and of an `object` nested in a class -- an inner class reached through an instance of
   * its outer one, with no static `MODULE$` -- the opposite of what it is.
   */
  def isStaticNestedClass(symbol: Symbol)(using Context): Boolean =
    symbol.isClass
      && !hasFlag(symbol, Flags.JavaDefined)
      && symbol.owner.isClass
      && !hasFlag(symbol.owner, Flags.PackageClass)
      && symbol.isStatic

  /**
   * Whether a class is an enumeration: a Java enum, or a Scala `enum` whose cases are all
   * singletons -- the only kind whose companion the compiler gives `values` and `valueOf`.
   *
   * The `Enum` flag alone says much less. The compiler puts it on every class an `enum`
   * declares, so a parameterised case, `case Add(a: Int, b: Int)` -- a case class, flagged
   * `Case | Enum` -- was modelled as an enum with a static `valueOf(String)` it does not have,
   * and so was the parent of an ADT-style `enum` whose class cases rule that method out.
   */
  def isEnumType(symbol: Symbol)(using Context): Boolean =
    symbol != Symbols.NoSymbol
      && symbol.isClass
      && hasFlag(symbol, Flags.Enum)
      && !hasFlag(symbol, Flags.Case)
      && (hasFlag(symbol, Flags.JavaDefined) || hasEnumValueOf(symbol))

  def hasEnumValueOf(symbol: Symbol)(using Context): Boolean =
    val companion = symbol.companionModule
    companion != Symbols.NoSymbol
      && companion.moduleClass.info.decls.lookupAll(Names.termName("valueOf")).exists { member =>
        // The one `DesugarEnums.enumScaffolding` generates, which is synthetic. An enum with a
        // class case has none, and may define a `valueOf(String)` of its own -- a parser
        // returning `Option[Op]` -- which says nothing about whether it is an enumeration.
        hasFlag(member, Flags.Synthetic) && (member.paramSymss.flatten.filter(_.isTerm) match
          case parameter :: Nil => parameter.info.widenDealias.typeSymbol == Symbols.defn.StringClass
          case _ => false)
      }

  def isAnnotationSymbol(symbol: Symbol)(using Context): Boolean =
    symbol != Symbols.NoSymbol &&
      (symbol.denot.isAnnotation || hasFlag(symbol, Flags.JavaAnnotation))

  def isInterfaceSymbol(symbol: Symbol)(using Context): Boolean =
    symbol != Symbols.NoSymbol &&
      (hasFlag(symbol, Flags.Trait) || hasAllFlags(symbol, Flags.JavaInterface))

  /**
   * The class symbol for a binary name.
   *
   * A nested class is looked up as a member of its enclosing class first. The compiler also
   * enters a Java class file named `Map$Entry` as a top-level class of that name when it lists
   * the package, and that symbol knows nothing of `Map`: an element built from it reported no
   * enclosing type and a canonical name with the dollar still in it. A top-level module class,
   * `Outer$`, is looked up as written; a nested one, `Outer$Group$`, as a member like any other.
   */
  def classSymbolForName(name: String)(using Context): Symbol =
    caches match
      case Some(run) =>
        val cached = run.classSymbols.get(name)
        if cached != null then cached
        else
          val resolved = resolveClassSymbolForName(name)
          run.classSymbols.put(name, resolved)
          resolved
      case None => resolveClassSymbolForName(name)

  private def resolveClassSymbolForName(name: String)(using Context): Symbol =
    // A `$` can also be part of a name: `Box$$Item` is the class `$Item` of `Box`, whose class
    // `Item` would be `Box$Item`. So each split is tried, the last one first, until one gives
    // the class that has the name.
    val stem = name.stripSuffix("$")
    val candidates = LazyList.iterate(stem.lastIndexOf('$'))(split => stem.lastIndexOf('$', split - 1))
      .takeWhile(_ > 0)
      .map(split => nestedClass(name.substring(0, split), name.substring(split + 1)))
      .filter(isUsableClass)
    val nested = candidates.find(className(_) == name).orElse(candidates.headOption).getOrElse(Symbols.NoSymbol)
    if isUsableClass(nested) then nested
    else
      val exact = Symbols.getClassIfDefined(name)
      if isUsableClass(exact) then exact else Symbols.NoSymbol

  /**
   * A member class of its owner, whatever kind of owner: `Outer$Inner` is found in `Outer`,
   * `Outer$Companion$Deep` in the module class `Outer$Companion$` found in `Outer`. A static
   * path lookup reaches only static members, and for an inner class of a class it produced a
   * symbol with no type at all.
   *
   * An `object` with no companion class is no class of that name, only its module class:
   * `Outer$Group$Inner` for `object Outer { object Group { class Inner } }` is found in
   * `Outer$Group$`, itself found in `Outer$`.
   */
  private def nestedClass(ownerName: String, member: String)(using Context): Symbol =
    if member.isEmpty then Symbols.NoSymbol
    else
      List(ownerName, ownerName + "$").iterator
        .map(classSymbolForName)
        .filter(isUsableClass)
        .map(memberClass(_, member))
        .find(isUsableClass)
        .getOrElse(Symbols.NoSymbol)

  def isUsableClass(symbol: Symbol)(using Context): Boolean =
    symbol != Symbols.NoSymbol && symbol.isClass && symbol.info.exists

  /** The class named `member` declared in `owner`, on the class itself or on its module class. */
  def memberClass(owner: Symbol, member: String)(using Context): Symbol =
    val typeName =
      if member.endsWith("$") then Names.typeName(member.stripSuffix("$")).moduleClassName
      else Names.typeName(member)
    val own = owner.info.decls.lookup(typeName)
    if isUsableClass(own) then own
    else if owner.companionModule != Symbols.NoSymbol then
      val fromModule = owner.companionModule.moduleClass.info.decls.lookup(typeName)
      if isUsableClass(fromModule) then fromModule else Symbols.NoSymbol
    else Symbols.NoSymbol

  def skipClass(symbol: Symbol)(using Context, AnnotationDefaults): Boolean =
    symbol == Symbols.NoSymbol ||
      hasFlag(symbol, Flags.PackageClass) ||
      hasFlag(symbol, Flags.Synthetic) ||
      hasFlag(symbol, Flags.Artifact) ||
      // `object` is the idiomatic Scala singleton, so a module class carrying annotations
      // is processed. An unannotated one -- the ordinary companion of a class -- is still
      // skipped, since it declares no beans and processing it would generate nothing.
      (hasFlag(symbol, Flags.ModuleClass) && annotations(symbol).isEmpty)

  /**
   * Whether a member has no bytecode: an `erased` one, or an `inline` one dotty does not retain.
   * An inline member that overrides or implements one that is not inline is retained for
   * runtime dispatch -- dotty's `isRetainedInline` -- so it is a method like any other, and a
   * bean definition can call it. Skipping every inline member dropped its `@Executable`.
   */
  def omittedFromBytecode(symbol: Symbol)(using Context): Boolean =
    hasFlag(symbol, Flags.Erased) || (hasFlag(symbol, Flags.Inline) && !symbol.denot.isRetainedInline)

  def skipMethod(symbol: Symbol)(using Context): Boolean =
    symbol == Symbols.NoSymbol ||
      symbol.denot.isConstructor ||
      omittedFromBytecode(symbol) ||
      (!hasFlag(symbol, Flags.Exported) && hasFlag(symbol, Flags.Synthetic | Flags.Artifact | Flags.Accessor))

  def skipAccessorCandidate(symbol: Symbol)(using Context): Boolean =
    symbol == Symbols.NoSymbol ||
      symbol.denot.isConstructor ||
      omittedFromBytecode(symbol) ||
      (!hasFlag(symbol, Flags.Exported) && hasFlag(symbol, Flags.Synthetic | Flags.Artifact))

  /**
   * Whether a `val`-shaped declaration has no field of its own. A nested `object` is a module
   * val in the tree and a class of its own in the class file; an abstract `val` is an abstract
   * accessor and nothing else; a `lazy val` is stored in a field the compiler names for
   * itself, `name$lzy1`, behind the accessor that initialises it; and an `inline` or `erased`
   * member is omitted from bytecode altogether.
   */
  def skipField(symbol: Symbol)(using Context, AnnotationDefaults): Boolean =
    symbol == Symbols.NoSymbol ||
      hasFlag(symbol, Flags.Module) ||
      hasFlag(symbol, Flags.Deferred) ||
      hasFlag(symbol, Flags.Lazy) ||
      hasFlag(symbol, Flags.Erased | Flags.Inline) ||
      ((hasFlag(symbol, Flags.Synthetic) || hasFlag(symbol, Flags.Artifact)) && annotations(symbol).isEmpty)

  def hasFlag(symbol: Symbol, flag: Flags.FlagSet)(using Context): Boolean =
    symbol != Symbols.NoSymbol && symbol.denot.isOneOf(flag)

  // Several `Flags.FlagSet` constants are conjunctions rather than unions:
  // `JavaInterface = JavaDefined | NoInits | Trait`, `JavaEnumValue = JavaDefined | EnumValue`,
  // `EnumValue = Enum | StableRealizable` and `EnumCase = Case | Enum`. `isOneOf` tests for a
  // non-empty intersection, so testing those with `hasFlag` matches far too much: every
  // `JavaDefined` symbol would satisfy `JavaInterface`, and every stable val would satisfy
  // `EnumValue`. Conjunction sets must go through `isAllOf`, as dotty itself does.
  def hasAllFlags(symbol: Symbol, flags: Flags.FlagSet)(using Context): Boolean =
    symbol != Symbols.NoSymbol && symbol.denot.isAllOf(flags)
