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
import dotty.tools.dotc.core.Symbols.Symbol
import dotty.tools.dotc.core.Types.Type
import dotty.tools.dotc.util.Property
import io.micronaut.scala.processing.visitor.ClassFileParameterAnnotations
import io.micronaut.scala.processing.visitor.ScalaAnnotationData
import io.micronaut.scala.processing.visitor.ScalaAnnotationMemberData
import io.micronaut.scala.processing.visitor.ScalaAnnotationTypeData
import io.micronaut.scala.processing.visitor.ScalaTypeData

import java.util.LinkedHashMap
import java.util.Map as JMap

/**
 * Where a type is being modelled, which decides whether a derived value class is unboxed.
 *
 * A value class is unboxed exactly at the top level of a signature -- a field, a parameter, a
 * return type -- and stays boxed everywhere it is nested inside another type. Checked with
 * `javap` on dotty 3.10.0 output for `class UserId(val value: String) extends AnyVal`:
 * `def ret(): UserId` compiles to `java.lang.String ret()`, while `def list():
 * java.util.List[UserId]` compiles to `java.util.List<probe3.UserId> list()` and
 * `def arr(): Array[UserId]` to `probe3.UserId[] arr()`.
 *
 * Nesting propagates, so this is a contextual value: once inside a type argument or an array
 * component everything below it is nested too.
 */
private[processing] enum TypePosition:
  case TopLevel, Nested


private[processing] object ExtractionContext:

  /** Types are modelled at the top level of a signature unless a caller says otherwise. */
  given TypePosition = TypePosition.TopLevel


  val CreatorAnnotationName = "io.micronaut.core.annotation.Creator"

  /** Synthetic marker carrying a Scala default-argument accessor across classloaders. */
  val DefaultAccessorAnnotationName = "io.micronaut.scala.ScalaDefaultValue"
  val SpecializedAnnotationName = "scala.specialized"

  val ScalaPrimitiveNames = Map(
    "scala.Boolean" -> "boolean",
    "scala.Byte" -> "byte",
    "scala.Char" -> "char",
    "scala.Double" -> "double",
    "scala.Float" -> "float",
    "scala.Int" -> "int",
    "scala.Long" -> "long",
    "scala.Short" -> "short",
    "scala.Unit" -> "void"
  )

  val ScalaClassLiteralAliases = Map(
    "Boolean" -> "boolean",
    "Byte" -> "byte",
    "Char" -> "char",
    "Double" -> "double",
    "Float" -> "float",
    "Int" -> "int",
    "Long" -> "long",
    "Short" -> "short",
    "String" -> classOf[String].getName,
    "Unit" -> "void"
  )

  val BoxedPrimitiveNames = Map(
    "boolean" -> classOf[java.lang.Boolean].getName,
    "byte" -> classOf[java.lang.Byte].getName,
    "char" -> classOf[java.lang.Character].getName,
    "double" -> classOf[java.lang.Double].getName,
    "float" -> classOf[java.lang.Float].getName,
    "int" -> classOf[java.lang.Integer].getName,
    "long" -> classOf[java.lang.Long].getName,
    "short" -> classOf[java.lang.Short].getName,
    "void" -> classOf[java.lang.Void].getName
  )

  val BoxedUnitName = "scala.runtime.BoxedUnit"
  val VoidTypeData = ScalaTypeData("void", primitive = true, arrayDimensions = 0, interfaceType = false, java.util.Map.of())

  case class AnnotationMemberType(
      name: String,
      array: Boolean,
      classType: Boolean,
      enumType: Boolean,
      annotationType: Boolean
  )

  /**
   * What one compilation run has already modelled, so that it is modelled once.
   *
   * Everything here is keyed by a compiler object -- a symbol or a type -- whose identity is
   * stable for the run and meaningless after it, which is why a set of caches lives for one
   * run and is dropped with it. Without them the model was rebuilt at every use: the type of
   * `String` with its whole supertype chain for every parameter declared as one, the type of
   * `@Singleton` with its members and meta-annotations for every class carrying it, and the
   * binary name of a symbol -- a string the compiler assembles on each request -- more often
   * than anything else. Together those were most of the plugin's compile time.
   */
  final class ExtractionCaches:
    val classNames = java.util.IdentityHashMap[Symbol, String]()
    val annotationTypes = java.util.IdentityHashMap[Symbol, ScalaAnnotationTypeData | Null]()
    val topLevelTypes = java.util.IdentityHashMap[Type, ScalaTypeData]()
    val nestedTypes = java.util.IdentityHashMap[Type, ScalaTypeData]()
    val classFiles = java.util.IdentityHashMap[Symbol, Option[ClassFileParameterAnnotations]]()
    val staticMethods = java.util.IdentityHashMap[Symbol, Set[String]]()
    val classFileDefaults = java.util.IdentityHashMap[Symbol, Map[String, Object]]()
    val classSymbols = java.util.HashMap[String, Symbol]()
    val symbolAnnotations = java.util.IdentityHashMap[Symbol, List[ScalaAnnotationData]]()
    val annotationMemberData = java.util.IdentityHashMap[Symbol, LinkedHashMap[String, ScalaAnnotationMemberData]]()
    /**
     * The names a recursion guard has cut short, in order. A guard fires when a type's
     * hierarchy reaches a name already being modelled. If that name was introduced *inside*
     * the type being cached -- `String` reaching `Comparable[String]` -- the cut happens the
     * same way from a fresh start and the result is the type. If it came from outside --
     * `Comparable[String]` reached while `String` itself was already on the stack -- the
     * result is the shortened form and must not be remembered as the type.
     */
    val cuts: scala.collection.mutable.ArrayBuffer[String] = scala.collection.mutable.ArrayBuffer()
    /**
     * The annotation defaults harvested from this run's trees, for the lookups the engine makes
     * by name outside any unit's extraction: an annotation a visitor adds, or one a classpath
     * class carries. Those were modelled with no defaults at all, so a source annotation that
     * reached the model only that way -- `@MyAnn` added by a visitor, with `MyAnn` declared in
     * the compilation -- reported none of its declared defaults.
     */
    var harvestedDefaults: Map[String, Map[String, Object]] = Map.empty

    def clear(): Unit =
      harvestedDefaults = Map.empty
      classNames.clear()
      annotationTypes.clear()
      topLevelTypes.clear()
      nestedTypes.clear()
      classFiles.clear()
      staticMethods.clear()
      classFileDefaults.clear()
      classSymbols.clear()
      symbolAnnotations.clear()
      annotationMemberData.clear()
      cuts.clear()

  /**
   * Where a run's caches travel: as a property of the compiler context the extraction runs
   * under. The harvest of annotation defaults runs under a context without it, so nothing
   * modelled before the defaults were known is remembered.
   */
  val ExtractionCachesKey: Property.Key[ExtractionCaches] = Property.Key()

  def caches(using Context): Option[ExtractionCaches] = summon[Context].property(ExtractionCachesKey)

  def harvestedDefaults(using Context): Map[String, Map[String, Object]] =
    caches.map(_.harvestedDefaults).getOrElse(Map.empty)

  /**
   * The context of one extraction: the annotation defaults harvested from this compilation's
   * trees, and the run's caches, looked up once here rather than from the compiler context at
   * every type -- a property lookup walks a list, and this is the hottest path there is.
   */
  case class AnnotationDefaults(
      values: Map[String, Map[String, Object]],
      runCaches: Option[ExtractionCaches],
      // Whether an annotation value the model cannot hold is dropped without an error. Set while
      // modelling a declaration for the sake of another one -- the members an override
      // inherits from -- since the declaration's own modelling, if it is compiled here at all,
      // is where such a value is reported, and a classpath declaration has no source to report
      // it against.
      lenient: Boolean = false,
      // The annotation types being modelled around this point, by name. A class literal or a
      // nested annotation among an annotation type's own meta-annotations can name that type --
      // Core declares `@Indexed(Endpoint.class) @interface Endpoint` -- and must not model it again.
      enclosingAnnotationTypes: Set[String] = Set.empty
  )

  object AnnotationDefaults:
    def apply(values: Map[String, Map[String, Object]])(using Context): AnnotationDefaults =
      AnnotationDefaults(values, caches)

  case class TypeHierarchy(superType: ScalaTypeData | Null, interfaces: List[ScalaTypeData])

  val PositionalAnnotationMemberPrefix = "$micronaut$pos$"
  val NullableAnnotationName = "io.micronaut.core.annotation.Nullable"
  val NullabilityAnnotationNames = Set(
    NullableAnnotationName,
    "jakarta.annotation.Nullable",
    "javax.annotation.Nullable",
    "org.jspecify.annotations.Nullable",
    "io.micronaut.core.annotation.NonNull",
    "jakarta.annotation.Nonnull",
    "javax.annotation.Nonnull",
    "org.jspecify.annotations.NonNull"
  )
  val NullableAnnotationData = ScalaAnnotationData(NullableAnnotationName, JMap.of[CharSequence, Object]())

  /** Tells the `Unit` of a `Future[Unit]` from a `java.lang.Void`, as which it is reported. */
  val UnitAnnotationData = ScalaAnnotationData("io.micronaut.scala.annotation.ScalaUnit", JMap.of[CharSequence, Object]())

  val InternalAnnotationPrefix = "scala.annotation.internal."

  val FactoryAnnotationName = "io.micronaut.context.annotation.Factory"
  val BeanAnnotationName = "io.micronaut.context.annotation.Bean"
  val ModuleInstanceFieldName = "MODULE$"
  val ExecutableAnnotationName = "io.micronaut.context.annotation.Executable"

  val RequiresAnnotationName = "io.micronaut.context.annotation.Requires"
  val RequirementsAnnotationName = "io.micronaut.context.annotation.Requirements"

  /**
   * Runs `body` with annotation defaults that drop a value the model cannot hold rather than
   * report it; see `overriddenDeclarations`.
   *
   * A helper rather than a local `given AnnotationDefaults = summon[AnnotationDefaults].copy(...)`:
   * Scala 3.3 resolves the `summon` in such a given to the given itself, and the LTS plugin
   * overflowed the stack on the first override it modelled. Later compilers skip the given being
   * defined, which is why only the LTS variant failed.
   */
  def leniently[T](body: AnnotationDefaults ?=> T)(using defaults: AnnotationDefaults): T =
    body(using defaults.copy(lenient = true))

  /**
   * The declarations a member overrides, wherever they are declared.
   *
   * These were once restricted to declarations in the same source file as the override, which
   * was how a `@throws[Exception]` on an overridden library method -- an annotation whose
   * argument no annotation value can hold -- stopped failing the compilation. `@throws` is no
   * longer read as an annotation at all (see `annotations`), and a value the model cannot hold
   * is dropped rather than reported while an override's inheritance is being modelled. The
   * restriction remained, and it removed exactly the shape Scala code is organised in: a trait
   * in one file and its implementation in another, or a trait in a library. `@Executable` on
   * `trait Api` reached no `class Impl extends Api` compiled from another file, and neither did a
   * parameter's `@Named`.
   */
  val ConstructorDefaultGetterPrefix = "$lessinit$greater$default$"

  /** A reference to an annotation constructor's default-argument getter. */
  final case class DefaultGetterReference(index: Int)
