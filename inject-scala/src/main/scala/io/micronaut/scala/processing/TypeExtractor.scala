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
import SymbolUtils.*

private[processing] object TypeExtractor:

  // A Scala by-name parameter `x: => T` carries an `ExprType`, and `widenDealias` reduces that to
  // `T`. The JVM signature of such a parameter is `scala.Function0[T]`, so reporting `T` would
  // describe an argument type the generated bean definition cannot bind against the bytecode.
  def byNameTypeData(tpe: Type)(using Context, AnnotationDefaults): Option[ScalaTypeData] =
    tpe match
      case exprType: ExprType =>
        Some(typeData(AppliedType(Symbols.requiredClassRef("scala.Function0"), List(exprType.resType))))
      case _ =>
        None

  def typeData(tpe: Type)(using Context, AnnotationDefaults, TypePosition): ScalaTypeData =
    typeData(tpe, Set.empty)

  def typeData(tpe: Type, visitedTypes: Set[String])(using Context, AnnotationDefaults, TypePosition): ScalaTypeData =
    typeData(tpe, visitedTypes, Map.empty, None, Nil)

  def typeData(tpt: tpd.Tree)(using Context, AnnotationDefaults, TypePosition): ScalaTypeData =
    typeData(tpt, Set.empty)

  def typeData(tpt: tpd.Tree, visitedTypes: Set[String])(using Context, AnnotationDefaults, TypePosition): ScalaTypeData =
    // The tree matters only for the annotations written on it -- `String @Nullable`, or on a
    // type argument inside it. A tree with none anywhere says exactly what its type says, and
    // the type form is the one the run caches; every `x: String` went through here and rebuilt
    // the hierarchy of String.
    if !containsAnnotatedType(tpt) then
      typeData(tpt.tpe, visitedTypes)
    else
      val (baseTree, treeAnnotations) = annotatedTree(tpt)
      typeData(baseTree.tpe, visitedTypes, Map.empty, Some(baseTree), treeAnnotations)

  def typeData(
      tpe: Type,
      visitedTypes: Set[String],
      visitedTypeParameters: Map[String, Int],
      typeTree: Option[tpd.Tree],
      extraAnnotations: List[Annotation]
  )(using Context, AnnotationDefaults, TypePosition): ScalaTypeData =
    // Cached per run for the plain form -- no type tree, no annotations from outside -- which
    // is the one every parameter, return type, parent and type argument goes through, and the
    // same `Type` object comes back for the same type because the compiler interns them. The
    // result depends on the position, since a value class unboxes at the top level and not
    // inside a type argument, so each position has its own map. A result is remembered unless
    // a recursion guard cut it short on a name that was already being modelled when this type
    // was reached: that form depends on where the walk started, and only the form a fresh
    // start produces is the type.
    summon[AnnotationDefaults].runCaches match
      case Some(run) if typeTree.isEmpty && extraAnnotations.isEmpty =>
        val table = if summon[TypePosition] == TypePosition.TopLevel then run.topLevelTypes else run.nestedTypes
        val cached = table.get(tpe)
        if cached != null then cached
        else
          val mark = run.cuts.length
          val computed = uncachedTypeData(tpe, visitedTypes, visitedTypeParameters, typeTree, extraAnnotations)
          val cutFromOutside = run.cuts.view.slice(mark, run.cuts.length)
            .exists(name => visitedTypes.contains(name) || visitedTypeParameters.contains(name))
          if !cutFromOutside then table.put(tpe, computed)
          computed
      case _ => uncachedTypeData(tpe, visitedTypes, visitedTypeParameters, typeTree, extraAnnotations)

  def uncachedTypeData(
      tpe: Type,
      visitedTypes: Set[String],
      visitedTypeParameters: Map[String, Int],
      typeTree: Option[tpd.Tree],
      extraAnnotations: List[Annotation]
  )(using Context, AnnotationDefaults, TypePosition): ScalaTypeData =
    val (annotatedWidened, typeAnnotations) = annotatedType(tpe.widenDealiasKeepAnnots)
    val (nullableWidened, explicitNullable) = explicitNullableType(annotatedWidened)
    val widened = if explicitNullable then nullableModelledType(nullableWidened) else jvmModelledType(nullableWidened)
    val allTypeAnnotations = extraAnnotations ++ typeAnnotations
    if widened.isInstanceOf[TypeBounds] then
      wildcardTypeData(widened.asInstanceOf[TypeBounds], allTypeAnnotations, explicitNullable, visitedTypeParameters)
    else
      val widenedSymbol = widened.typeSymbol
      if widenedSymbol != Symbols.NoSymbol && widenedSymbol.isTypeParam then
        typeParameterData(widenedSymbol, allTypeAnnotations, explicitNullable, visitedTypeParameters)
      else widened match
        case applied: AppliedType if typeName(applied.tycon) == "scala.Array" && applied.args.nonEmpty =>
          arrayTypeData(applied.args.head, typeTree.flatMap(appliedTypeArguments).flatMap(_.headOption),
            visitedTypes, visitedTypeParameters, allTypeAnnotations, explicitNullable)
        // The erasure of an array union or intersection -- `Array[String] & Serializable` -- is
        // the JVM's own array type rather than an application of `scala.Array`.
        case JavaArrayType(component) =>
          arrayTypeData(component, None, visitedTypes, visitedTypeParameters, allTypeAnnotations, explicitNullable)
        case applied: AppliedType =>
          val rawName = typeName(applied.tycon)
          val primitiveName = ScalaPrimitiveNames.get(rawName)
          val name = primitiveName.getOrElse(rawName)
          val symbol = applied.tycon.classSymbol
          val interfaceType = isInterfaceSymbol(symbol)
          val hierarchy = typeHierarchy(widened, symbol, name, primitiveName.isDefined, visitedTypes, visitedTypeParameters)
          ScalaTypeData(name, primitiveName.isDefined, 0, interfaceType, typeArguments(symbol, applied.args, visitedTypes, visitedTypeParameters, typeTree.flatMap(appliedTypeArguments).getOrElse(Nil)), hierarchy.superType, hierarchy.interfaces.asJava, typeAnnotationsFor(symbol, allTypeAnnotations, explicitNullable).asJava, allTypeAnnotations.nonEmpty || explicitNullable, symbol)
        case _ =>
          val rawName = typeName(widened)
          val primitiveName = ScalaPrimitiveNames.get(rawName)
          val name = primitiveName.getOrElse(rawName)
          val symbol = widened.classSymbol
          val interfaceType = isInterfaceSymbol(symbol)
          val hierarchy = typeHierarchy(widened, symbol, name, primitiveName.isDefined, visitedTypes, visitedTypeParameters)
          ScalaTypeData(name, primitiveName.isDefined, 0, interfaceType, java.util.Map.of(), hierarchy.superType, hierarchy.interfaces.asJava, typeAnnotationsFor(symbol, allTypeAnnotations, explicitNullable).asJava, allTypeAnnotations.nonEmpty || explicitNullable, symbol)

  /**
   * An array, from its component. An array component is a nested position: `Array[UserId]`
   * really is `UserId[]`.
   *
   * What is written on the array itself stays on it: `Array[String] | Null` and
   * `Array[String] @Nullable` are nullable arrays. The component's model was returned with one
   * more dimension and nothing else, so both lost their nullability, and a method returning one
   * did not report `@Nullable`. The component is built with the visited type parameters carried
   * in, as everywhere else a type is reached from inside another.
   */
  def arrayTypeData(
      component: Type,
      componentTree: Option[tpd.Tree],
      visitedTypes: Set[String],
      visitedTypeParameters: Map[String, Int],
      typeAnnotations: List[Annotation],
      explicitNullable: Boolean
  )(using Context, AnnotationDefaults): ScalaTypeData =
    given TypePosition = TypePosition.Nested
    val componentType = componentTree match
      case Some(tree) if containsAnnotatedType(tree) =>
        val (baseTree, treeAnnotations) = annotatedTree(tree)
        typeData(baseTree.tpe, visitedTypes, visitedTypeParameters, Some(baseTree), treeAnnotations)
      case Some(tree) => typeData(tree.tpe, visitedTypes, visitedTypeParameters, None, Nil)
      case None => typeData(component, visitedTypes, visitedTypeParameters, None, Nil)
    // An array of Unit is an array of BoxedUnit in the class file (TypeErasure.eraseArray erases
    // the element as a value, not as a result type), never the `void[]` the JVM has no class for.
    // An `Array[Long | Null]` is an `Object[]`, and no `Long[]` is made for it to be given as one,
    // while an `Array[Unit | Null]` is a `BoxedUnit[]` too.
    val compiledElement =
      if componentType.primitive() && componentType.arrayDimensions == 0 && componentType.name() == "void" then
        Some(Symbols.defn.BoxedUnitClass.typeRef)
      else if isNullableValue(component) then
        TypeErasure.erasure(Symbols.defn.ArrayOf(component)) match
          case JavaArrayType(erased) => Some(erased)
          case _ => None
      else None
    val elementType = compiledElement match
      case Some(compiled) =>
        // Boxed, but still the element that was written: `Array[Unit @Tag]` keeps its `@Tag`.
        val boxed = typeData(compiled, visitedTypes, visitedTypeParameters, None, Nil)
        ScalaTypeData(
          boxed.name(),
          boxed.primitive(),
          boxed.arrayDimensions(),
          boxed.interfaceType(),
          boxed.typeArguments(),
          boxed.superType(),
          boxed.interfaces(),
          componentType.annotations(),
          componentType.annotatedTypeUse(),
          boxed.nativeType(),
          boxed.genericPlaceholder(),
          boxed.variableName(),
          boxed.bounds(),
          boxed.wildcard(),
          boxed.upperBounds(),
          boxed.lowerBounds()
        )
      case None => componentType
    val array = elementType.withArrayDimensions(elementType.arrayDimensions + 1)
    if typeAnnotations.isEmpty && !explicitNullable then
      array
    else
      val written = typeAnnotationsFor(Symbols.NoSymbol, typeAnnotations, explicitNullable)
      val writtenNames = written.map(_.name()).toSet
      ScalaTypeData(
        array.name(),
        array.primitive(),
        array.arrayDimensions(),
        array.interfaceType(),
        array.typeArguments(),
        array.superType(),
        array.interfaces(),
        (written ++ array.annotations().asScala.filterNot(annotation => writtenNames.contains(annotation.name()))).asJava,
        true,
        array.nativeType(),
        array.genericPlaceholder(),
        array.variableName(),
        array.bounds(),
        array.wildcard(),
        array.upperBounds(),
        array.lowerBounds()
      )

  /**
   * What a type compiles to, when that is not the type it is modelled as.
   *
   * An `Array[E]` may hold primitives when nothing bounds `E` to a reference type, and no array
   * type of the JVM covers both `Object[]` and `long[]`, so Scala compiles it to `Object`. A
   * `Long | Null` is modelled as the `java.lang.Long` it holds, and is an `Object` too. A method
   * generated to implement or to call another one has to be declared with that: with another
   * type it is another method. Java compiles its own `E[]` to an `Object[]`.
   *
   * @param declaration The member declaring the type
   * @param tpe The type of a field, a parameter or a result
   * @param modelled The type as it is written
   * @return The compiled type, if it differs
   */
  def compiledType(declaration: Symbol, tpe: Type, modelled: ScalaTypeData)(using Context, AnnotationDefaults): Option[ScalaTypeData] =
    if hasFlag(declaration, Flags.JavaDefined) || modelled.arrayDimensions() == 0 && !isNullableValue(tpe) then None
    else
      Some(typeData(TypeErasure.erasure(tpe)))
        .filter(compiled => compiled.arrayDimensions() != modelled.arrayDimensions() || compiled.name() != modelled.name())

  /**
   * Whether a type is a value or `null`, such as `Long | Null`. An opaque type is the type it
   * is an alias of, and a value class is not unboxed where it may be `null`.
   */
  private def isNullableValue(tpe: Type)(using Context): Boolean =
    annotatedType(tpe.widenDealiasKeepAnnots)._1 match
      case orType: OrType =>
        val (present, absent) = flattenOrTypes(orType).partition(part => !isNullType(part))
        absent.nonEmpty && present.size == 1 && {
          nullableModelledType(present.head.widenDealias).classSymbol match
            case symbol: Symbols.ClassSymbol =>
              isDerivedValueClass(symbol) || Symbols.defn.ScalaBoxedClasses().contains(symbol) && !present.head.derivesFrom(symbol)
            case _ => false
        }
      case _ => false

  /**
   * The type an `A | Null` holds when it is not `null`: a `java.lang.Long` for a `Long`, since
   * `null` is no `long`, and a value class itself rather than what it wraps.
   */
  private def nullableModelledType(present: Type)(using Context): Type =
    val modelled = jvmModelledType(present)(using summon[Context], TypePosition.Nested).widenDealias
    if modelled.typeSymbol.isPrimitiveValueClass then Symbols.defn.boxedType(modelled) else modelled

  def containsAnnotatedType(tree: tpd.Tree)(using Context): Boolean =
    tree match
      case _: tpd.Annotated => true
      case _ =>
        val accumulator = new tpd.TreeAccumulator[Boolean]:
          def apply(found: Boolean, subtree: tpd.Tree)(using Context): Boolean =
            found || subtree.isInstanceOf[tpd.Annotated] || foldOver(false, subtree)
        accumulator.foldOver(false, tree)

  def annotatedTree(tpt: tpd.Tree)(using Context): (tpd.Tree, List[Annotation]) =
    val typeAnnotations = ListBuffer.empty[Annotation]
    var current = tpt
    var continue = true
    while continue do
      current match
        case annotated: tpd.Annotated =>
          typeAnnotations += Annotation(annotated.annot)
          current = annotated.arg
        case _ =>
          continue = false
    // Peeling runs outermost-first, and the outermost annotation is the last one written:
    // `String @Size(min = 1) @Size(max = 5)` parses as `(String @Size(min = 1)) @Size(max = 5)`.
    // Without the reverse the repeats reach the metadata backwards, and so does the
    // `@Repeatable` container built from them.
    (current, typeAnnotations.toList.reverse)

  def appliedTypeArguments(tpt: tpd.Tree): Option[List[tpd.Tree]] =
    tpt match
      case applied: tpd.AppliedTypeTree =>
        Some(applied.args)
      case _ =>
        None

  def annotatedType(tpe: Type): (Type, List[Annotation]) =
    val typeAnnotations = ListBuffer.empty[Annotation]
    var current = tpe
    var continue = true
    while continue do
      current match
        case annotated: AnnotatedType =>
          typeAnnotations += annotated.annot
          current = annotated.parent
        case _ =>
          continue = false
    // See `annotatedTree`: the peel runs outermost-first, which is last-written-first.
    (current, typeAnnotations.toList.reverse)

  /**
   * The type the JVM signature actually names, for the Scala types whose own name is not a JVM
   * type at all.
   *
   * A union other than `A | Null`, an intersection, and `Any`/`Matchable`/`AnyVal` in ordinary
   * position each compile to something else. Checked against `javap`: `String | Int` becomes
   * `java.lang.Object`, `String | CharSequence` becomes `java.lang.CharSequence`,
   * `Alpha & Beta` becomes `Alpha`, and `Any` becomes `java.lang.Object`. Reporting the source
   * type put names into the model that no bytecode carries: `scala.Matchable` for a union,
   * `scala.Any` for `Any` -- neither of which is a loadable class -- and for an intersection
   * the string `"probe.Alpha & probe.Beta"`, which is not a class name at all. The same
   * erasure applies in type-argument position (`List[String | Int]` has the signature
   * `List<java.lang.Object>`), so this is safe to apply wherever a type is modelled.
   *
   * Deliberately not applied to value classes. A value class erases to its underlying type in
   * ordinary position but stays boxed as a type argument -- `List[UserId]` really does have the
   * signature `List<UserId>` -- so the answer depends on where the type appears, which this
   * cannot see. Substituting the erasure there was tried and reverted: it broke `@Adapter`,
   * which failed with an AbstractMethodError at context startup.
   */
  def jvmModelledType(tpe: Type)(using Context, TypePosition): Type =
    tpe match
      // A wildcard is `TypeBounds`, and an unbounded one is `Nothing .. Any`. Its `typeSymbol`
      // is the upper bound's, so without this a `List[?]` would be rewritten to `Object` and
      // stop being modelled as a wildcard at all.
      case _: TypeBounds => tpe
      case _: OrType | _: AndType => TypeErasure.erasure(tpe)
      // An opaque type is its alias in every signature it appears in: `opaque type Id = String`
      // compiles `def f(id: Id)` to `f(java.lang.String)`. Outside its scope the compiler sees
      // only the opaque type's bounds, and the class of an unbounded one is `Any`, so the model
      // reported `scala.Any` -- not a class at all.
      case proxy: TypeProxy if proxy.typeSymbol.isOpaqueAlias && !(proxy.translucentSuperType.widenDealias eq tpe) =>
        jvmModelledType(proxy.translucentSuperType.widenDealias)
      case _ =>
        val symbol = tpe.typeSymbol
        if symbol == Symbols.defn.AnyClass
          || symbol == Symbols.defn.MatchableClass
          || symbol == Symbols.defn.AnyValClass then
          Symbols.defn.ObjectType
        else
          unboxedValueClass(tpe, symbol).getOrElse(tpe)

  /**
   * The underlying type of a derived value class, when the JVM unboxes it here.
   *
   * `class UserId(val value: String) extends AnyVal` is not a type any signature carries at
   * the top level: `def ret(): UserId` compiles to `java.lang.String ret()`, and
   * `class Holder(val id: UserId)` to a field of type `java.lang.String`. Reporting `UserId`
   * described a constructor argument and a return type the generated bean definition cannot
   * bind against the bytecode. A value class over a primitive unboxes to that primitive --
   * `class Wrapped(val n: Int)` compiles to `int` -- and the primitive mapping applied to the
   * result handles that.
   *
   * Nested positions are left alone, because the JVM leaves them boxed there.
   */
  def unboxedValueClass(tpe: Type, symbol: Symbol)(using Context, TypePosition): Option[Type] =
    if summon[TypePosition] != TypePosition.TopLevel then
      None
    else
      symbol match
        case classSymbol: Symbols.ClassSymbol if isDerivedValueClass(classSymbol) =>
          Some(ValueClasses.underlyingOfValueClass(classSymbol))
        case _ =>
          None

  def explicitNullableType(tpe: Type)(using Context): (Type, Boolean) =
    tpe match
      case orType: OrType =>
        val parts = flattenOrTypes(orType)
        val nonNull = parts.filterNot(isNullType)
        val hasNull = nonNull.size < parts.size
        if !hasNull || nonNull.isEmpty then
          (tpe, false)
        else
          (nonNull.reduceLeft((left, right) => OrType(left, right, soft = false)), true)
      case _ =>
        (tpe, false)

  private def flattenOrTypes(tpe: Type)(using Context): List[Type] =
    tpe match
      case orType: OrType => flattenOrTypes(orType.tp1) ++ flattenOrTypes(orType.tp2)
      case other => List(other)

  def isNullType(tpe: Type)(using Context): Boolean =
    typeName(tpe.widenDealias) == "scala.Null"

  def typeUseNullabilityAnnotations(typeData: ScalaTypeData): List[ScalaAnnotationData] =
    if typeData.annotatedTypeUse() then
      typeData.annotations().asScala.toList.filter(annotation => NullabilityAnnotationNames.contains(annotation.name()))
    else
      Nil

  /**
   * The annotations of a type as written, or -- outside a nested position, if there are none --
   * the ones its own symbol declares.
   *
   * The symbol's annotations are what carries a supertype's stereotypes down to a subclass, and
   * what lets a type variable report the annotations of its bound. At a type argument they are
   * wrong: `List[Foo]` says nothing about Foo beyond naming it, and merging Foo's own
   * annotations in made the argument report whatever Foo happens to be annotated with --
   * `@Introspected`, `@Singleton`, a validation annotation -- as though it had been written at
   * the use. Java builds a type argument from the type mirror and reports only what was written
   * there, and an annotation that acts by its presence alone acts on the difference.
   *
   * An annotated use has what was written alone in any position: its element adds the
   * annotations of the class, and an annotation of the use removed from it must not take one of
   * the class with it. A type variable has no such element, and keeps what it declares.
   */
  def typeAnnotationsFor(
      symbol: Symbol,
      typeAnnotations: List[Annotation],
      explicitNullable: Boolean
  )(using Context, AnnotationDefaults, TypePosition): List[ScalaAnnotationData] =
    val nullable = if explicitNullable then List(NullableAnnotationData) else Nil
    // which no element of a class would add
    val typeParameter = symbol != Symbols.NoSymbol && symbol.isTypeParam
    val declared =
      if summon[TypePosition] == TypePosition.TopLevel && (typeParameter || typeAnnotations.isEmpty && !explicitNullable) then
        annotations(symbol)
      else Nil
    nullable ++ typeAnnotations.map(annotationData(_, Set.empty)) ++ declared

  /**
   * The supertypes of a type.
   *
   * The visited-type-parameter counts have to be carried into the parents. Reading them with
   * the two-argument `typeData` reset the counts, and a self-referential bound reaches its own
   * type parameter through a parent: `class SelfRef[T <: Ordered[T]]` walks into
   * `Ordered[T]`'s parent `Comparable[T]`, which mentions `T` again with the counts cleared.
   * The depth guard in `typeParameterData` then never tripped and the compiler died with a
   * StackOverflowError on a completely ordinary Scala declaration.
   */
  def typeHierarchy(tpe: Type, symbol: Symbol, name: String, primitive: Boolean, visitedTypes: Set[String], visitedTypeParameters: Map[String, Int])(using Context, AnnotationDefaults): TypeHierarchy =
    if primitive || symbol == Symbols.NoSymbol || visitedTypes.contains(name) then
      if visitedTypes.contains(name) then summon[AnnotationDefaults].runCaches.foreach(_.cuts += name)
      TypeHierarchy(null, Nil)
    else
      val nextVisited = visitedTypes + name
      parentTypes(symbol, tpe.parents, typeData(_, nextVisited, visitedTypeParameters, None, Nil))

  /**
   * The superclass and the interfaces among the parents of a class. A Java class has its
   * superclass first, so what follows is an interface, even one missing from the classpath of
   * which nothing else says so.
   *
   * @param symbol The class
   * @param parents Its parents
   * @param model Models one of them
   * @return The superclass, unless it is `Object`, and the interfaces
   */
  def parentTypes(symbol: Symbol, parents: List[Type], model: Type => ScalaTypeData)(using Context): TypeHierarchy =
    val java = hasFlag(symbol, Flags.JavaDefined)
    val (interfaces, classes) = parents.zipWithIndex
      .filterNot((parent, _) => typeName(parent) == classOf[Object].getName)
      .map((parent, index) => (model(parent), java && index > 0))
      // `Any` and `AnyVal` are modelled as `Object`, and a walk that found it here would not end
      .filterNot((parent, _) => parent.name() == classOf[Object].getName)
      .partition((parent, implemented) => implemented || parent.interfaceType())
    TypeHierarchy(classes.headOption.map(_._1).orNull, interfaces.map(_._1.asInterface()))

  def typeArguments(symbol: Symbol, arguments: List[Type], visitedTypes: Set[String], visitedTypeParameters: Map[String, Int], argumentTrees: List[tpd.Tree] = Nil)(using Context, AnnotationDefaults): java.util.Map[String, ScalaTypeData] =
    // A type argument is a nested position: `List[UserId]` really is `List<UserId>`.
    given TypePosition = TypePosition.Nested
    if symbol == Symbols.NoSymbol || arguments.isEmpty then
      java.util.Map.of()
    else
      val converted = LinkedHashMap[String, ScalaTypeData]()
      symbol.typeParams.zip(arguments).zipWithIndex.foreach { case ((parameter, argument), index) =>
        val argumentData = argumentTrees.lift(index) match
          case Some(argumentTree) =>
            val (baseTree, treeAnnotations) = annotatedTree(argumentTree)
            typeData(baseTree.tpe, visitedTypes, visitedTypeParameters, Some(baseTree), treeAnnotations)
          case None => typeData(argument, visitedTypes, visitedTypeParameters, None, Nil)
        converted.put(parameter.name.toString, boxPrimitiveTypeArgument(resolveUnboundedWildcard(argumentData, parameter, visitedTypeParameters)))
      }
      converted

  /**
   * An unbounded wildcard written for a bounded parameter -- `Bounded[?]` for
   * `trait Bounded[T <: Number]` -- stands for the parameter's bound: its type is `Number`.
   * Its own bounds stay what was written, `Object` above and nothing below, which is what the
   * Java, Kotlin and Groovy models answer for `Bounded<?>` and `Bounded<*>`; reporting the
   * parameter's bounds as the wildcard's made the same declaration read as `? <: Number`.
   *
   * The bound can have the same wildcard again: `B <: Builder[T, ?]` in `Builder[T, B]`. The
   * visited-type-parameter counts are carried in and this parameter is counted, so that it ends
   * at the depth where a recursive type parameter does, with the wildcard as it was written.
   */
  def resolveUnboundedWildcard(argumentData: ScalaTypeData, parameter: Symbol, visitedTypeParameters: Map[String, Int])(using Context, AnnotationDefaults): ScalaTypeData =
    if !isObjectWildcard(argumentData) then
      argumentData
    else
      val parameterBounds = guardedTypeParameterBounds(parameter, visitedTypeParameters)
      if isObjectOnlyBound(parameterBounds) then
        argumentData
      else
        val primaryBound = parameterBounds.head
        ScalaTypeData(
          primaryBound.name(),
          primaryBound.primitive(),
          primaryBound.arrayDimensions(),
          primaryBound.interfaceType(),
          primaryBound.typeArguments(),
          primaryBound.superType(),
          primaryBound.interfaces(),
          argumentData.annotations(),
          argumentData.annotatedTypeUse(),
          argumentData.nativeType(),
          false,
          null,
          Nil.asJava,
          true,
          argumentData.upperBounds(),
          argumentData.lowerBounds()
        )

  def isObjectWildcard(typeData: ScalaTypeData): Boolean =
    typeData.wildcard() &&
      typeData.lowerBounds().isEmpty &&
      typeData.upperBounds().size() == 1 &&
      typeData.upperBounds().get(0).name() == classOf[Object].getName

  def isObjectOnlyBound(bounds: List[ScalaTypeData]): Boolean =
    bounds.size == 1 && bounds.head.name() == classOf[Object].getName

  /**
   * A primitive type as a type argument, which compiles to its wrapper. The native type stays the
   * one written, so that a `Repo[Long]` is still told from a `Repo[java.lang.Long]`: an inherited
   * method taking a `Long` implements a method of the first and not of the second.
   */
  def boxPrimitiveTypeArgument(typeData: ScalaTypeData)(using Context): ScalaTypeData =
    val boxedName = BoxedPrimitiveNames.get(typeData.name())
    if typeData.primitive() && typeData.arrayDimensions() == 0 && boxedName.isDefined then
      ScalaTypeData(
        boxedName.get,
        primitive = false,
        arrayDimensions = 0,
        interfaceType = false,
        java.util.Map.of(),
        null,
        Nil.asJava,
        typeData.annotations(),
        typeData.annotatedTypeUse(),
        typeData.nativeType()
      )
    else
      typeData

  def typeParameters(symbol: Symbol)(using Context, AnnotationDefaults): List[ScalaTypeData] =
    symbol.typeParams.map(typeParameterData(_, Nil, explicitNullable = false, Map.empty))

  def typeParameters(method: tpd.DefDef)(using Context, AnnotationDefaults): List[ScalaTypeData] =
    method.leadingTypeParams.map(typeParameter => typeParameterData(typeParameter.symbol, Nil, explicitNullable = false, Map.empty))

  def typeParameterData(
      symbol: Symbol,
      typeAnnotations: List[Annotation],
      explicitNullable: Boolean,
      visitedTypeParameters: Map[String, Int]
  )(using Context, AnnotationDefaults): ScalaTypeData =
    val bounds = guardedTypeParameterBounds(symbol, visitedTypeParameters)
    val primaryBound = bounds.head
    ScalaTypeData(
      primaryBound.name(),
      primitive = false,
      arrayDimensions = 0,
      primaryBound.interfaceType(),
      primaryBound.typeArguments(),
      primaryBound.superType(),
      primaryBound.interfaces(),
      typeAnnotationsFor(symbol, typeAnnotations, explicitNullable).asJava,
      typeAnnotations.nonEmpty || explicitNullable,
      symbol,
      genericPlaceholder = true,
      symbol.name.toString,
      bounds.asJava
    )

  /** The bounds of a type parameter, or `Object` once it was reached twice on the way here. */
  def guardedTypeParameterBounds(symbol: Symbol, visitedTypeParameters: Map[String, Int])(using Context, AnnotationDefaults): List[ScalaTypeData] =
    val symbolId = typeParameterId(symbol)
    val visitedCount = visitedTypeParameters.getOrElse(symbolId, 0)
    if visitedCount >= 2 then
      summon[AnnotationDefaults].runCaches.foreach(_.cuts += symbolId)
      List(objectTypeData)
    else
      typeParameterBounds(symbol, visitedTypeParameters.updated(symbolId, visitedCount + 1))

  def typeParameterId(symbol: Symbol)(using Context): String =
    val owner = symbol.owner
    val ownerName =
      if owner == Symbols.NoSymbol then ""
      else if owner.isClass then className(owner)
      else owner.showFullName
    s"$ownerName#${symbol.name}"

  def typeParameterBounds(symbol: Symbol, visitedTypeParameters: Map[String, Int])(using Context, AnnotationDefaults): List[ScalaTypeData] =
    symbol.info match
      case bounds: TypeBounds =>
        upperBounds(bounds, visitedTypeParameters)
      case _ =>
        List(objectTypeData)

  /**
   * A wildcard's bounds.
   *
   * The visited-type-parameter counts have to be carried in. A recursive bound reached
   * through a wildcard -- `class Sorted[T <: Ordered[T]]`, or
   * `T <: Comparable[? >: T]` -- comes back to the same type parameter through here, and
   * resetting the counts to empty meant the depth guard in `typeParameterData` never
   * tripped: modelling such a class overflowed the stack and took the compiler down with it.
   */
  def wildcardTypeData(
      bounds: TypeBounds,
      typeAnnotations: List[Annotation],
      explicitNullable: Boolean,
      visitedTypeParameters: Map[String, Int]
  )(using Context, AnnotationDefaults): ScalaTypeData =
    val upper = upperBounds(bounds, visitedTypeParameters)
    val lower = lowerBounds(bounds, visitedTypeParameters)
    val primaryBound = upper.head
    // The wildcard stands for its primary bound, arguments included: `? <: Comparable[String]`
    // is written as an argument of `Comparable` with `String` as its own argument, as the
    // Java, Kotlin and Groovy models write it. Leaving them out erased the bound to a raw
    // `Comparable` in the generated metadata.
    ScalaTypeData(
      primaryBound.name(),
      primitive = false,
      arrayDimensions = 0,
      primaryBound.interfaceType(),
      primaryBound.typeArguments(),
      primaryBound.superType(),
      primaryBound.interfaces(),
      typeAnnotationsFor(Symbols.NoSymbol, typeAnnotations, explicitNullable).asJava,
      typeAnnotations.nonEmpty || explicitNullable,
      bounds,
      genericPlaceholder = false,
      null,
      Nil.asJava,
      wildcard = true,
      upper.asJava,
      lower.asJava
    )

  def upperBounds(bounds: TypeBounds, visitedTypeParameters: Map[String, Int])(using Context, AnnotationDefaults): List[ScalaTypeData] =
    val upperBound = bounds.hi.widenDealias
    val upperBoundTypes = erasedBoundFirst(upperBound, upperBoundTypesFor(bounds.hi))
    if upperBoundTypes.isEmpty then
      List(objectTypeData)
    else
      upperBoundTypes.map(typeData(_, Set.empty, visitedTypeParameters, None, Nil))

  /**
   * The conjuncts of an upper bound with the one the parameter erases to first, since the first
   * bound is the one a placeholder is named and annotated after.
   *
   * Java's syntax makes the class bound come first, and javac erases to the first bound. Scala
   * writes an intersection in any order and erases it to its class: `T <: Marker & Plain` is a
   * `Plain` on the JVM. Taking the first conjunct as written reported the parameter as a
   * `Marker`, with `Marker`'s annotations rather than `Plain`'s, and a definition written from
   * that model named a method descriptor the class does not have.
   */
  def erasedBoundFirst(upperBound: Type, conjuncts: List[Type])(using Context): List[Type] =
    if conjuncts.sizeIs < 2 then conjuncts
    else
      val erased = TypeErasure.erasure(upperBound).classSymbol
      conjuncts.indexWhere(_.classSymbol == erased) match
        case index if index > 0 => conjuncts(index) :: conjuncts.patch(index, Nil, 1)
        case _ => conjuncts

  /**
   * The bounds of an upper bound, one per conjunct: `T <: Number & Comparable[T]` is bounded by
   * `Number` and by `Comparable[T]`, as `<T extends Number & Comparable<T>>` is in the Java
   * model. The first is the primary bound, the one the parameter erases to. Keeping only that
   * one, as this once did, lost every other bound of the parameter.
   */
  def upperBoundTypesFor(tpe: Type)(using Context): List[Type] =
    intersectionTypes(tpe)

  def intersectionTypes(tpe: Type)(using Context): List[Type] =
    tpe.widenDealias match
      case andType: AndType =>
        intersectionTypes(andType.tp1) ++ intersectionTypes(andType.tp2)
      // Only `Any` itself is no bound. Asking for the *class* of the bound erased a bound that
      // is another type parameter -- `S <: E`, with `E` unbounded -- to its class `Any`, and
      // `S` was recorded as bounded by `Object`, with no way back to `E` once `E` was bound:
      // `save[S <: E]` inherited through `Repo[String]` still returned `Object`.
      case widened =>
        // With the annotations written on it, which `widenDealias` drops.
        tpe.widenDealiasKeepAnnots match
          case plain if plain eq widened => if widened.typeSymbol == Symbols.defn.AnyClass then Nil else List(widened)
          case annotated => List(annotated)

  def lowerBounds(bounds: TypeBounds, visitedTypeParameters: Map[String, Int])(using Context, AnnotationDefaults): List[ScalaTypeData] =
    val lowerBound = bounds.lo.widenDealias
    if typeName(lowerBound) == "scala.Nothing" then
      Nil
    else
      List(typeData(lowerBound, Set.empty, visitedTypeParameters, None, Nil))

  def objectTypeData(using Context): ScalaTypeData =
    ScalaTypeData(
      classOf[Object].getName,
      primitive = false,
      arrayDimensions = 0,
      interfaceType = false,
      java.util.Map.of(),
      null,
      Nil.asJava,
      Nil.asJava,
      annotatedTypeUse = false,
      classSymbolForName(classOf[Object].getName),
      genericPlaceholder = false,
      null,
      Nil.asJava
    )

