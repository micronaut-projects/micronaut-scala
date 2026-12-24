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
import JavaClassFileBridge.*
import SymbolUtils.*
import TypeExtractor.*

private[processing] object MemberExtractor:

  def methodData(
      symbol: Symbol,
      constructor: Boolean,
      owner: Symbol,
      classFile: ClassFileAnnotations = ClassFileAnnotations.None,
      overridden: Boolean = true
  )(using Context, AnnotationDefaults): ScalaMethodData =
    val returnType =
      if constructor then
        ScalaTypeData(className(owner), primitive = false, arrayDimensions = 0, interfaceType = false, java.util.Map.of())
      else
        methodReturnType(symbol.name.toString, symbol.info.finalResultType)
    val declared = annotations(symbol) ++ typeUseNullabilityAnnotations(returnType)
    val methodAnnotations = declared ++ newAnnotations(declared, classFile.returnType)
    val parameters = symbol.paramSymss.flatten
      .filter(parameter => parameter.isTerm && !hasFlag(parameter, Flags.Erased))
      .map(parameter => if overridden then parameterData(parameter) else overriddenParameterData(parameter))
      .zipAll(classFile.parameters, null, Nil)
      .collect { case (parameter, fromClassFile) if parameter != null => withAnnotations(parameter, fromClassFile) }
      .zipAll(classFile.parameterNames, null, null)
      .collect { case (parameter, name) if parameter != null => if name == null then parameter else withName(parameter, name) }
    val compiledReturnType = if constructor then None else compiledType(symbol, symbol.info.finalResultType, returnType)
    ScalaMethodData(
      if constructor then "<init>" else methodName(symbol.name),
      compiledReturnType.getOrElse(returnType),
      parameters.asJava,
      (if constructor then Nil else methodTypeParameters(symbol)).asJava,
      thrownTypes(symbol).asJava,
      methodAnnotations.asJava,
      modifiers(symbol).asJava,
      constructor,
      symbol,
      (if constructor || !overridden then Nil else overriddenMethods(symbol)).asJava,
      compiledReturnType.map(_ => returnType).orNull
    )

  /**
   * The type parameters a method declares. `Symbol.typeParams` answers for a class, not for a
   * method; a method's are the type symbols in its own parameter lists.
   */
  def methodTypeParameters(symbol: Symbol)(using Context, AnnotationDefaults): List[ScalaTypeData] =
    symbol.paramSymss.flatten.filter(_.isType).map(typeParameterData(_, Nil, explicitNullable = false, Map.empty))

  /** A field read from its symbol; see [[methodData(Symbol, Boolean, Symbol)]]. */
  def fieldData(symbol: Symbol, fromClassFile: List[ScalaAnnotationData] = Nil)(using Context, AnnotationDefaults): ScalaFieldData =
    val fieldType = typeData(symbol.info)
    val declared = annotations(symbol) ++ typeUseNullabilityAnnotations(fieldType)
    val fieldAnnotations = declared ++ newAnnotations(declared, fromClassFile)
    // A Scala `val` is a private field behind a public accessor, whatever it was declared as; a
    // Java field is the member itself, and its modifiers are what the class file says.
    val fieldModifiers = if hasFlag(symbol, Flags.JavaDefined) then modifiers(symbol) else backingFieldModifiers(symbol)
    val compiled = compiledType(symbol, symbol.info, fieldType)
    ScalaFieldData(
      symbol.name.toString,
      compiled.getOrElse(fieldType),
      fieldAnnotations.asJava,
      fieldModifiers.asJava,
      isEnumConstant(symbol),
      // A `final val` keeps its literal as a constant type, which is all a class file keeps of
      // a constant expression either.
      if hasFlag(symbol, Flags.Mutable) then null else constantValue(symbol.info),
      symbol,
      compiled.map(_ => fieldType).orNull
    )

  /**
   * The annotations written on each primary-constructor parameter, by parameter name.
   *
   * A Scala class parameter is one declaration that becomes a private field, a pair of
   * accessors and a property, and an annotation written on it stays on the parameter: Scala
   * applies an annotation where it is written unless the annotation opts into
   * `scala.annotation.meta` targets. Java has the same shape in a record and resolves it in the
   * compiler, propagating a record component's annotations to the field and the accessor, so
   * `@Id` on a record component is already on the property by the time a visitor looks.
   *
   * Without the same step the annotation is reachable only from the constructor parameter,
   * which is not where anything looks: `@Id` on a `@MappedEntity` case class was invisible and
   * Micronaut Data rejected the entity for having no identity.
   *
   * @param constructor The primary constructor
   * @return The annotations of each parameter that has any
   */
  def constructorParameterAnnotations(
      constructor: tpd.DefDef
  )(using Context, AnnotationDefaults): Map[String, List[ScalaAnnotationData]] =
    constructorParameterAnnotations(constructorParameters(constructor))

  def constructorParameterAnnotations(
      parameters: List[ConstructorParameter]
  )(using Context, AnnotationDefaults): Map[String, List[ScalaAnnotationData]] =
    parameters
      .map(parameter => parameter.symbol.name.toString -> annotations(parameter.symbol))
      .filter(_._2.nonEmpty)
      .toMap

  /**
   * Carries a class parameter's annotations onto the accessor it generates.
   *
   * The accessor is where they have to land rather than only on the property: annotation
   * metadata is cached against the native symbol an element was built from, and a property
   * backed by an accessor shares that symbol with the accessor, so whichever is built first
   * decides what both report.
   *
   * @param method The extracted method
   * @param parameterAnnotations The annotations of each constructor parameter
   * @return The method, carrying the annotations of the parameter it accesses
   */
  def withParameterAnnotations(
      method: ScalaMethodData,
      parameterAnnotations: Map[String, List[ScalaAnnotationData]]
  ): ScalaMethodData =
    if parameterAnnotations.isEmpty || method.parameters().size() > 0 then
      method
    else
      parameterAnnotations.get(method.name()) match
        case None => method
        case Some(fromParameter) =>
          val added = newAnnotations(method.annotations().asScala.toList, fromParameter)
          if added.isEmpty then
            method
          else
            ScalaMethodData(
              method.name(),
              method.returnType(),
              method.parameters(),
              method.typeParameters(),
              method.thrownTypes(),
              (method.annotations().asScala.toList ++ added).asJava,
              method.modifiers(),
              method.constructor(),
              method.nativeType(),
              method.overriddenMethods(),
              method.genericReturnType()
            )

  /**
   * Carries a class parameter's annotations onto the property it declares, for a property that
   * has no accessor to carry them instead.
   *
   * @param properties The properties collected for the class
   * @param parameterAnnotations The annotations of each constructor parameter
   * @return The properties, each carrying the annotations of the parameter of the same name
   */
  def withPropertyAnnotations(
      properties: List[ScalaPropertyData],
      parameterAnnotations: Map[String, List[ScalaAnnotationData]]
  ): List[ScalaPropertyData] =
    if parameterAnnotations.isEmpty then
      properties
    else
      properties.map { property =>
        parameterAnnotations.get(property.name()) match
          case None => property
          case Some(fromParameter) =>
            val added = newAnnotations(property.annotations().asScala.toList, fromParameter)
            if added.isEmpty then
              property
            else
              ScalaPropertyData(
                property.name(),
                property.`type`(),
                property.readMethod(),
                property.writeMethod(),
                property.field(),
                (property.annotations().asScala.toList ++ added).asJava,
                property.modifiers(),
                property.nativeType()
              )
      }

  /** The annotations of `candidates` that `existing` does not already declare. */
  def newAnnotations(
      existing: List[ScalaAnnotationData],
      candidates: List[ScalaAnnotationData]
  ): List[ScalaAnnotationData] =
    val declared = existing.map(_.name()).toSet
    candidates.filterNot(annotation => declared.contains(annotation.name()))

  /**
   * A primary-constructor parameter, from whichever form of the class is at hand.
   *
   * @param symbol The parameter symbol
   * @param tpe The declared type
   * @param nativeType The object an element built from this parameter is keyed on: the tree for
   *     a source class, the symbol for a classpath one. The property keeps this declaration
   *     identity, but owns separate annotation metadata built from its merged annotations.
   */
  final case class ConstructorParameter(symbol: Symbol, tpe: Type, nativeType: Object)

  def constructorParameters(constructor: tpd.DefDef)(using Context): List[ConstructorParameter] =
    constructor.termParamss.flatten
      .filterNot(param => hasFlag(param.symbol, Flags.Erased))
      .map(param => ConstructorParameter(param.symbol, param.tpt.tpe, param))

  def constructorParameters(constructor: Symbol)(using Context): List[ConstructorParameter] =
    if constructor == Symbols.NoSymbol then Nil
    else
      constructor.paramSymss.flatten
        .filter(param => param.isTerm && !hasFlag(param, Flags.Erased))
        .map(param => ConstructorParameter(param, param.info, param))

  /**
   * The properties of the primary constructor's parameters. A property has the type model of its
   * field, the member which visitors are given, so that the two are recognised as one type; see
   * `ScalaVisitorContext.declaredType`.
   */
  def constructorProperties(
      parameters: List[ConstructorParameter],
      methods: LinkedHashMap[String, ScalaMethodData],
      fields: List[ScalaFieldData]
  )(using Context, AnnotationDefaults): List[ScalaPropertyData] =
    parameters
      .filter { param =>
        val propertyName = param.symbol.name.toString
        val readMethod = methods.get(propertyName)
        val field = fields.find(_.name == propertyName).orNull
        val propertyAccessor = hasFlag(param.symbol, Flags.ParamAccessor) ||
          hasFlag(param.symbol, Flags.CaseAccessor)
        propertyAccessor &&
          ((readMethod != null && !readMethod.modifiers().contains(ElementModifier.PRIVATE)) ||
            (field != null && !field.modifiers().contains(ElementModifier.PRIVATE)))
      }
      .map { param =>
        val propertyName = param.symbol.name.toString
        val readMethod = methods.get(propertyName)
        val writeMethod = methods.get(propertyName + "_=")
        val field = fields.find(_.name == propertyName).orNull
        ScalaPropertyData(
          propertyName,
          if field != null then field.resolvedType() else if readMethod != null then readMethod.resolvedReturnType() else typeData(param.tpe),
          readMethod,
          writeMethod,
          field,
          annotations(param.symbol).asJava,
          modifiers(param.symbol).asJava,
          param.nativeType
        )
      }

  def bodyProperties(
      declarations: List[Symbol],
      methods: LinkedHashMap[String, ScalaMethodData],
      fields: List[ScalaFieldData],
      knownProperties: Set[String]
  )(using Context): List[ScalaPropertyData] =
    val fieldsByName = fields.map(field => field.name -> field).toMap
    val added = LinkedHashSet[String]()
    knownProperties.foreach(added.add)
    val properties = ListBuffer.empty[ScalaPropertyData]
    declarations.foreach { declaration =>
      val propertyName = declaration.name.toString
      if isPropertyDeclaration(declaration, propertyName) && !added.contains(propertyName) then
        val readMethod = methods.get(propertyName)
        val writeMethod = methods.get(propertyName + "_=")
        if readMethod != null && !readMethod.modifiers().contains(ElementModifier.PRIVATE) then
          val field = fieldsByName.getOrElse(propertyName, null)
          properties += ScalaPropertyData(
            propertyName,
            if field == null then readMethod.resolvedReturnType() else field.resolvedType(),
            readMethod,
            writeMethod,
            field,
            propertyAnnotations(readMethod, field),
            propertyModifiers(readMethod, writeMethod, field),
            declaration
          )
          added.add(propertyName)
      }
    properties ++= accessorPairProperties(methods, added)
    properties.toList

  /**
   * Properties written as a pair of methods rather than as a `val` or `var`.
   *
   * `def size: Int` with `def size_=(v: Int): Unit` is how Scala spells a property whose
   * storage is not a field -- computed, delegated, or backed by something the class does not
   * own. Only field-backed members were assembled, so both halves were visible as ordinary
   * methods and `@Introspected` exposed no property at all, while the equivalent `var` did.
   *
   * The pair is required. A lone `def size` stays a method: without a prefix to strip there is
   * nothing to tell an accessor from any other no-argument method, and treating every one of
   * them as a property would make a property out of `toString`. `@AccessorsStyle` remains the
   * way to declare that prefix-free reads are accessors. A setter whose parameter type does not
   * match the getter's return type is not a pair either -- it is an unrelated method that
   * happens to be named for one.
   */
  def accessorPairProperties(
      methods: LinkedHashMap[String, ScalaMethodData],
      added: LinkedHashSet[String]
  ): List[ScalaPropertyData] =
    val properties = ListBuffer.empty[ScalaPropertyData]
    methods.asScala.foreach { (name, readMethod) =>
      if !name.endsWith("_=") && !added.contains(name)
        && !readMethod.modifiers().contains(ElementModifier.PRIVATE) then
        val writeMethod = methods.get(name + "_=")
        if writeMethod != null
          && !writeMethod.modifiers().contains(ElementModifier.PRIVATE)
          && writeMethod.parameters().size == 1
          && sameType(writeMethod.parameters().get(0).resolvedType(), readMethod.resolvedReturnType()) then
          properties += ScalaPropertyData(
            name,
            readMethod.resolvedReturnType(),
            readMethod,
            writeMethod,
            null,
            propertyAnnotations(readMethod, null),
            propertyModifiers(readMethod, writeMethod, null),
            readMethod.nativeType()
          )
          added.add(name)
    }
    properties.toList

  /**
   * Whether two modelled types are the same type: the same class, the same array dimensions and
   * the same type arguments. Comparing the name alone paired `def xs: Array[Int]` with
   * `def xs_=(v: Int)`, whose types share the component name `int` and nothing else.
   */
  def sameType(left: ScalaTypeData, right: ScalaTypeData): Boolean =
    left.name() == right.name()
      // `A` and `B` both erase to their bound, and are still two types.
      && left.genericPlaceholder() == right.genericPlaceholder()
      && java.util.Objects.equals(left.variableName(), right.variableName())
      && left.arrayDimensions() == right.arrayDimensions()
      && left.typeArguments().keySet() == right.typeArguments().keySet()
      && left.typeArguments().asScala.forall { (key, argument) => sameType(argument, right.typeArguments().get(key)) }

  def isPropertyDeclaration(symbol: Symbol, name: String)(using Context): Boolean =
    name.nonEmpty &&
      !name.contains("$") &&
      !name.endsWith("_=") &&
      !name.startsWith("<") &&
      symbol.isTerm &&
      !symbol.denot.isConstructor &&
      !hasFlag(symbol, Flags.Method) &&
      !hasFlag(symbol, Flags.Module) &&
      !hasFlag(symbol, Flags.Artifact) &&
      !hasFlag(symbol, Flags.Erased | Flags.Inline)

  def isPropertySetterDeclaration(symbol: Symbol, name: String)(using Context): Boolean =
    name.endsWith("_=") &&
      symbol.isTerm &&
      hasFlag(symbol, Flags.Accessor)

  // Scala lets an annotation be targeted at the getter or the backing field
  // independently -- `@(Inject @getter) @(Named @field)("x") val foo` puts one on each --
  // so this is a union, not an either/or. Taking only the getter's annotations whenever it
  // had any silently discarded every field-targeted annotation on such a property.
  def propertyAnnotations(readMethod: ScalaMethodData, field: ScalaFieldData | Null): java.util.List[ScalaAnnotationData] =
    val readAnnotations = if readMethod == null then Nil else readMethod.annotations().asScala.toList
    val fieldAnnotations = if field == null then Nil else field.annotations().asScala.toList
    val readNames = readAnnotations.map(_.name()).toSet
    // The getter wins a name clash: it is the member Micronaut reads the property through.
    (readAnnotations ++ fieldAnnotations.filterNot(annotation => readNames.contains(annotation.name()))).asJava

  def propertyModifiers(
      readMethod: ScalaMethodData,
      writeMethod: ScalaMethodData | Null,
      field: ScalaFieldData | Null
  ): java.util.Set[ElementModifier] =
    if readMethod != null then
      readMethod.modifiers()
    else if writeMethod != null then
      writeMethod.modifiers()
    else if field != null then
      field.modifiers()
    else
      java.util.Set.of(ElementModifier.PUBLIC)

  def methodData(method: tpd.DefDef, constructor: Boolean, owner: Symbol)(using Context, AnnotationDefaults): ScalaMethodData =
    val returnType =
      if constructor then
        ScalaTypeData(className(owner), primitive = false, arrayDimensions = 0, interfaceType = false, java.util.Map.of())
      else
        methodReturnType(method.name.toString, method.tpt)
    val methodAnnotations = annotations(method.symbol) ++ typeUseNullabilityAnnotations(returnType)
    val compiledReturnType = if constructor then None else compiledType(method.symbol, method.tpt.tpe, returnType)
    ScalaMethodData(
      if constructor then "<init>" else methodName(method.name),
      compiledReturnType.getOrElse(returnType),
      method.termParamss.flatten.filterNot(param => hasFlag(param.symbol, Flags.Erased)).map(parameterData).asJava,
      (if constructor then Nil else typeParameters(method)).asJava,
      thrownTypes(method.symbol).asJava,
      methodAnnotations.asJava,
      modifiers(method.symbol).asJava,
      constructor,
      method,
      (if constructor then Nil else overriddenMethods(method.symbol)).asJava,
      compiledReturnType.map(_ => returnType).orNull
    )

  /**
   * The declarations a method overrides, least specific first.
   *
   * An annotation on an overridden declaration belongs to the override too -- core's Java module
   * puts the overridden methods in the annotation hierarchy ahead of the method itself, so they
   * arrive as inherited rather than declared. Nothing here did, and the hierarchy for a method
   * was the method alone. A concrete trait method hid it, because the trait's own method is
   * inherited whole and carries its annotations with it; an *abstract* trait method has nothing
   * to inherit, so `@Executable` on one reached no implementation and the method was simply
   * absent from the definition.
   *
   * The overridden data is built without its own overridden list: the walk is already transitive
   * through `allOverriddenSymbols`, and recursing would rebuild the same declarations once per
   * level.
   */
  def overriddenMethods(symbol: Symbol)(using Context, AnnotationDefaults): List[ScalaMethodData] =
    if symbol == Symbols.NoSymbol || !symbol.isTerm || symbol.isConstructor || hasFlag(symbol, Flags.Private) then
      Nil
    else
      leniently {
        overriddenDeclarations(symbol)
          .map(overridden => methodData(
            overridden,
            constructor = false,
            owner = overridden.owner,
            classFile = overriddenClassFileAnnotations(overridden),
            overridden = false
          ))
          .reverse
      }

  def methodName(name: Names.Name): String =
    name.mangledString

  def methodReturnType(name: String, tpe: Type)(using Context, AnnotationDefaults): ScalaTypeData =
    if name.endsWith("_=") then
      VoidTypeData
    else
      typeData(tpe)

  def methodReturnType(name: String, tpt: tpd.Tree)(using Context, AnnotationDefaults): ScalaTypeData =
    if name.endsWith("_=") then
      VoidTypeData
    else
      typeData(tpt)

  /**
   * The exceptions a method declares, from its `@throws` annotations.
   *
   * The compiler spells the annotation three ways -- `@throws[E]`, the older
   * `@throws(classOf[E])`, and the form it builds itself for a Java method's `throws` clause,
   * whose one argument is a type reference rather than a value. Its own extractor knows all
   * three; reading the arguments as annotation values did not, and a Java classpath method
   * with a `throws` clause failed the whole class with "Unsupported Scala annotation value".
   */
  def thrownTypes(symbol: Symbol)(using Context, AnnotationDefaults): List[ScalaTypeData] =
    if symbol == Symbols.NoSymbol then
      Nil
    else
      declaredAnnotations(symbol)
        .filter(isThrowsAnnotation)
        .flatMap {
          case Annotations.ThrownException(thrown) => Some(typeData(thrown))
          case annotation => annotation.arguments.flatMap(thrownType).headOption
        }

  def isThrowsAnnotation(annotation: Annotation)(using Context): Boolean =
    annotation.symbol == Symbols.defn.ThrowsAnnot

  def thrownType(tree: tpd.Tree)(using Context, AnnotationDefaults): Option[ScalaTypeData] =
    thrownTypeArgument(tree).orElse(annotationClassValueTypeData(tree))

  def thrownTypeArgument(tree: tpd.Tree)(using Context, AnnotationDefaults): Option[ScalaTypeData] =
    tree match
      case typeApply: tpd.TypeApply if typeApply.args.nonEmpty =>
        Some(typeData(typeApply.args.head.tpe))
      case typed: tpd.Typed =>
        thrownTypeArgument(typed.expr)
      case apply: tpd.Apply =>
        thrownTypeArgument(apply.fun)
          .orElse(apply.args.iterator.map(thrownTypeArgument).collectFirst { case Some(thrownType) => thrownType })
      case _ =>
        None

  def classValueTypeData(name: String)(using Context): ScalaTypeData =
    val symbol = classSymbolForName(name)
    ScalaTypeData(
      name,
      primitive = false,
      arrayDimensions = 0,
      interfaceType = isInterfaceSymbol(symbol),
      java.util.Map.of(),
      null,
      Nil.asJava,
      Nil.asJava,
      annotatedTypeUse = false,
      symbol
    )

  def annotationClassValueTypeData(tree: tpd.Tree)(using Context, AnnotationDefaults): Option[ScalaTypeData] =
    annotationValue(tree) match
      case classValue: ScalaClassValueData =>
        Some(classValueTypeData(classValue.name()))
      case value: String if value.nonEmpty =>
        Some(classValueTypeData(value))
      case _ =>
        None

  // A Scala `val`/`var` is a private backing field plus accessors, whatever the
  // declaration's own visibility says, so the emitted field is always private. This lives
  // here rather than in `ScalaFieldElement` because it is a fact about how the compiler
  // emits *these* declarations, not about fields in general -- a synthetic field the
  // extractor builds itself keeps the modifiers it was given.
  //
  // A `val`'s field is final as well -- `val name: String` compiles to `private final String
  // name` -- and only a `var`'s is not.
  def backingFieldModifiers(symbol: Symbol)(using Context): Set[ElementModifier] =
    val fieldModifiers = modifiers(symbol) - ElementModifier.PUBLIC - ElementModifier.PROTECTED + ElementModifier.PRIVATE
    if hasFlag(symbol, Flags.Mutable) then fieldModifiers else fieldModifiers + ElementModifier.FINAL

  def fieldData(field: tpd.ValDef)(using Context, AnnotationDefaults): ScalaFieldData =
    val fieldType = typeData(field.tpt)
    val fieldAnnotations = annotations(field.symbol) ++ typeUseNullabilityAnnotations(fieldType)
    val compiled = compiledType(field.symbol, field.tpt.tpe, fieldType)
    ScalaFieldData(
      field.name.toString,
      compiled.getOrElse(fieldType),
      fieldAnnotations.asJava,
      backingFieldModifiers(field.symbol).asJava,
      isEnumConstant(field.symbol),
      fieldConstantValue(field),
      field,
      compiled.map(_ => fieldType).orNull
    )

  def enumConstantFieldData(symbol: Symbol, owner: Symbol)(using Context, AnnotationDefaults): ScalaFieldData =
    ScalaFieldData(
      symbol.name.toString,
      ScalaTypeData(className(owner), primitive = false, arrayDimensions = 0, interfaceType = false, java.util.Map.of()),
      annotations(symbol).asJava,
      java.util.Set.of(ElementModifier.PUBLIC, ElementModifier.STATIC, ElementModifier.FINAL),
      true,
      null,
      symbol
    )

  /**
   * The companion object's `@Creator` methods, as static methods of the class itself.
   *
   * Scala's idiomatic factory is a method on the companion object, and the backend emits a
   * *static forwarder* for it on the companion class: `object Widget { def of(n: String) }`
   * really does produce `public static Widget of(String)` on `Widget`. That forwarder is
   * generated after these phases, so it is not visible here, but it is what a generated call
   * binds against -- `MethodGenUtils` emits `beanType.invokeStatic(...)`, which is exactly the
   * forwarder. Without this the method is invisible and core falls back to the primary
   * constructor, silently ignoring the annotation.
   *
   * The conditions mirror dotty's own `BCodeSkelBuilder`/`BCodeHelpers.addForwarders`, because
   * predicting a forwarder that is not emitted would generate a call to a method that does not
   * exist -- a linkage error, which is worse than the fallback. A forwarder is emitted only
   * when the companion object is static (top level, or nested in another object -- not inside
   * a class), the member is a public, concrete, non-constructor method that is not inherited
   * from `Object` and carries no expanded (private-mangled) name, no term member of the class
   * shares its name, and the class was compiled without `-Xno-forwarders` -- which, for a class
   * from the classpath, its class file answers; see [[hasStaticForwarder]].
   */
  def companionStaticCreators(symbol: Symbol)(using Context, AnnotationDefaults): List[ScalaMethodData] =
    val companion = symbol.companionModule
    if hasFlag(symbol, Flags.ModuleClass)
      || companion == Symbols.NoSymbol
      || !companion.is(Flags.Module)
      || !companion.isStatic then
      Nil
    else
      // Selected by the annotation's symbol alone: decoding a candidate's annotations before its
      // name is checked against the class's members would fail the compilation on an unrelated
      // annotation of a method that cannot be forwarded.
      val candidateCreators = companion.moduleClass.info.decls.toList.filter { member =>
        member.is(Flags.Method) && forwardableCreator(member)
      }
      if candidateCreators.isEmpty then
        Nil
      else
        val conflicting = symbol.info.allMembers.collect {
          case member if member.name.isTermName => member.name.toString
        }.toSet
        candidateCreators
          .filter(member => !conflicting.contains(member.name.toString))
          .filter(member => hasStaticForwarder(symbol, methodName(member.name)))
          // Modelled like any other method read from its symbol: every parameter list, the type
          // parameters, and each parameter's own annotations and default. The reduced form this
          // once went through read only the first parameter list of a `MethodType`, so a creator
          // with a type parameter -- a `PolyType` -- had no parameters at all and was not taken as
          // the creator, and every parameter lost its annotations, `@Named` among them.
          .map(member => methodData(member, constructor = false, owner = member.owner))
          .map(data => staticMethodData(data, conflicting))

  /**
   * Whether a companion member is a `@Creator` the backend could emit a forwarder for, judged
   * without decoding any annotation: the name of the annotation's class is enough, and is what
   * the modelled annotation would be named.
   */
  private def forwardableCreator(member: Symbol)(using Context): Boolean =
    !member.isType
      && !member.is(Flags.Deferred)
      && (member.owner ne Symbols.defn.ObjectClass)
      && !member.denot.isConstructor
      && !member.name.is(NameKinds.ExpandedName)
      && member.accessBoundary(Symbols.defn.RootClass) == Symbols.defn.RootClass
      && modelledAnnotations(member).exists(annotation => className(annotation.symbol) == CreatorAnnotationName)

  /**
   * A companion method as the static forwarder the backend emits for it on the class.
   *
   * Its defaults are forwarded too: a default getter is an ordinary public method of the
   * companion, `of$default$1()`, and gets a static forwarder by the same rules as `of` itself.
   * Reported as an instance accessor -- what it is on the companion -- it was a call core
   * cannot make, since a static creator has no receiver, and the default was never applied.
   */
  def staticMethodData(data: ScalaMethodData, conflicting: Set[String]): ScalaMethodData =
    val parameters = data.parameters().asScala.toList.map { parameter =>
      val accessor = parameter.defaultAccessor()
      if accessor == null || parameter.defaultAccessorStatic() || conflicting.contains(accessor) then parameter
      else
        ScalaParameterData(
          parameter.name(),
          parameter.`type`(),
          parameter.annotations().asScala.toList.map { annotation =>
            if annotation.name() == DefaultAccessorAnnotationName then defaultAccessorAnnotation(accessor, static = true)
            else annotation
          }.asJava,
          accessor,
          true,
          parameter.nativeType(),
          parameter.overriddenParameters(),
          parameter.genericType()
        )
    }
    ScalaMethodData(
      data.name(),
      data.returnType(),
      parameters.asJava,
      data.typeParameters(),
      data.thrownTypes(),
      data.annotations(),
      (data.modifiers().asScala.toSet + ElementModifier.STATIC).asJava,
      data.constructor(),
      data.nativeType(),
      Nil.asJava,
      data.genericReturnType()
    )

  def enumValueOfMethodData(symbol: Symbol)(using Context): ScalaMethodData =
    val enumType = ScalaTypeData(className(symbol), primitive = false, arrayDimensions = 0, interfaceType = false, java.util.Map.of())
    val stringType = ScalaTypeData(classOf[String].getName, primitive = false, arrayDimensions = 0, interfaceType = false, java.util.Map.of())
    ScalaMethodData(
      "valueOf",
      enumType,
      List(ScalaParameterData("name", stringType, Nil.asJava, new Object())).asJava,
      Nil.asJava,
      Nil.asJava,
      Nil.asJava,
      java.util.Set.of(ElementModifier.PUBLIC, ElementModifier.STATIC),
      constructor = false,
      new Object()
    )

  def fieldConstantValue(field: tpd.ValDef)(using Context): Object | Null =
    if hasFlag(field.symbol, Flags.Mutable) then null else constantValue(field.rhs)

  /**
   * A parameter with the name its class file gives it, which the compiler may not have read;
   * see `ClassFileParameterAnnotations.MethodAnnotations.parameterNames`.
   */
  def withName(parameter: ScalaParameterData, name: String): ScalaParameterData =
    if parameter.name() == name then parameter
    else ScalaParameterData(
      name,
      parameter.`type`(),
      parameter.annotations(),
      parameter.defaultAccessor(),
      parameter.defaultAccessorStatic(),
      parameter.nativeType(),
      parameter.overriddenParameters(),
      parameter.genericType()
    )

  def withAnnotations(parameter: ScalaParameterData, added: List[ScalaAnnotationData]): ScalaParameterData =
    val fresh = newAnnotations(parameter.annotations().asScala.toList, added)
    if fresh.isEmpty then parameter
    else ScalaParameterData(
      parameter.name(),
      parameter.`type`(),
      (parameter.annotations().asScala.toList ++ fresh).asJava,
      parameter.defaultAccessor(),
      parameter.defaultAccessorStatic(),
      parameter.nativeType(),
      parameter.overriddenParameters(),
      parameter.genericType()
    )

  def constantValue(tree: tpd.Tree): Object | Null =
    tree match
      case literal: tpd.Literal => constantValue(literal.const)
      case _ => null

  /**
   * A `final val`'s literal, read from its type. A constant type is all a class file keeps of
   * a constant expression, and it is the same literal the source tree holds.
   */
  def constantValue(tpe: Type)(using Context): Object | Null =
    tpe.dealias match
      case constantType: ConstantType => constantValue(constantType.value)
      case _ => null

  def constantValue(constant: Constants.Constant): Object | Null =
    constant.value match
      case value: String => value
      case value: java.lang.Boolean => value
      case value: java.lang.Byte => value
      case value: java.lang.Short => value
      case value: java.lang.Integer => value
      case value: java.lang.Long => value
      case value: java.lang.Float => value
      case value: java.lang.Double => value
      case value: java.lang.Character => value
      case _ => null

  def enumConstantSymbols(symbol: Symbol)(using Context): List[Symbol] =
    val symbols = if isEnumType(symbol) then
      val companion = symbol.companionModule
      if companion == Symbols.NoSymbol then symbol.info.decls.toList else companion.info.decls.toList
    else
      symbol.info.decls.toList
    symbols.filter(isEnumConstantField)

  def isEnumConstantField(symbol: Symbol)(using Context): Boolean =
    isEnumConstant(symbol) &&
      symbol.isTerm &&
      !symbol.denot.isConstructor &&
      !symbol.name.toString.startsWith("<") &&
      !hasFlag(symbol, Flags.Method)

  def parameterData(parameter: tpd.ValDef)(using Context, AnnotationDefaults): ScalaParameterData =
    val parameterType = byNameTypeData(parameter.tpt.tpe).getOrElse(typeData(parameter.tpt))
    parameterData(parameter.symbol, parameterType, parameter)

  /**
   * A parameter read from its symbol alone, for a method the compiler read from the classpath.
   *
   * Everything the tree form reads is on the symbol as well -- the type, the annotations, the
   * `HasDefault` flag -- with one difference: a source parameter's type tree may carry type-use
   * annotations, and the symbol's type does not. A classpath type has no trees, so there is
   * nothing to read there in any model.
   */
  def parameterData(symbol: Symbol)(using Context, AnnotationDefaults): ScalaParameterData =
    val parameterType = byNameTypeData(symbol.info)
      .orElse(javaVarargsTypeData(symbol))
      .getOrElse(typeData(symbol.info))
    parameterData(symbol, parameterType, symbol)

  // A Java varargs parameter is typed `T*` by the compiler and compiled as `T[]`; the array is
  // what a generated call binds against.
  def parameterData(
      symbol: Symbol,
      parameterType: ScalaTypeData,
      nativeType: Object
  )(using Context, AnnotationDefaults): ScalaParameterData =
    val parameterAnnotations = annotations(symbol) ++ typeUseNullabilityAnnotations(parameterType)
    val accessor = defaultAccessor(symbol)
    // Carried as annotation metadata as well as on the record. Core hands the parameter to a
    // `ParameterDefaultValueProvider` loaded by *Core's* classloader, which in a test harness
    // is not the plugin's isolated one, so an `instanceof` check against this plugin's own
    // element type is false even though the class names match. Metadata is data rather than a
    // type, so it crosses that boundary.
    val defaultAnnotations = accessor.map { case (name, isStatic) => defaultAccessorAnnotation(name, isStatic) }
    val compiled = compiledType(symbol.owner, symbol.info, parameterType)
    ScalaParameterData(
      symbol.name.toString,
      compiled.getOrElse(parameterType),
      (parameterAnnotations ++ defaultAnnotations).asJava,
      accessor.map(_._1).orNull,
      accessor.exists(_._2),
      nativeType,
      overriddenParameters(symbol).asJava,
      compiled.map(_ => parameterType).orNull
    )

  /**
   * The same-index parameters of the declarations this parameter's method overrides.
   *
   * Core takes the parameter at each index from every overridden method
   * (`JavaAnnotationMetadataBuilder`, the `VariableElement` branch), so an `@Inherited`
   * annotation written once on a trait member's parameter applies to every implementation --
   * which is what `InheritedNullableAnnotationSpec` asserts of a `@Nullable(inherited = true)`
   * header parameter.
   *
   * Attached here, where a parameter is first built from its tree, rather than alongside the
   * method's overridden list: annotation metadata is cached under the native symbol, so whichever
   * instance is built first decides what every later one reports, and attaching it on the method
   * paths left the cached instance without it.
   */
  def overriddenParameters(parameterSymbol: Symbol)(using Context, AnnotationDefaults): List[ScalaParameterData] =
    val owner = parameterSymbol.owner
    if owner == Symbols.NoSymbol || !owner.isTerm || owner.isConstructor || hasFlag(owner, Flags.Private) then
      Nil
    else
      val declared = owner.paramSymss.flatten.filter(_.isTerm)
      val index = declared.indexWhere(_ == parameterSymbol)
      if index < 0 then
        Nil
      else
        // Every overridden declaration, wherever it is declared; see `overriddenDeclarations`.
        leniently {
          overriddenDeclarations(owner)
            .flatMap { overridden =>
              val overriddenParams = overridden.paramSymss.flatten.filter(_.isTerm)
              if overriddenParams.size > index then
                val fromClassFile = overriddenClassFileAnnotations(overridden).parameters.lift(index).getOrElse(Nil)
                Some(withAnnotations(overriddenParameterData(overriddenParams(index)), fromClassFile))
              else None
            }
            .reverse
        }

  /**
   * An overridden parameter, without the parameters it in turn overrides: `allOverriddenSymbols`
   * is already transitive, and recursing would rebuild the same declarations once per level.
   */
  def overriddenParameterData(parameterSymbol: Symbol)(using Context, AnnotationDefaults): ScalaParameterData =
    val parameterType = byNameTypeData(parameterSymbol.info)
      .orElse(javaVarargsTypeData(parameterSymbol))
      .getOrElse(typeData(parameterSymbol.info))
    val compiled = compiledType(parameterSymbol.owner, parameterSymbol.info, parameterType)
    ScalaParameterData(
      parameterSymbol.name.toString,
      compiled.getOrElse(parameterType),
      (annotations(parameterSymbol) ++ typeUseNullabilityAnnotations(parameterType)).asJava,
      null,
      false,
      parameterSymbol,
      Nil.asJava,
      compiled.map(_ => parameterType).orNull
    )

  /**
   * The generated accessor that supplies a parameter's default value, if a caller can reach it.
   *
   * Scala compiles a default argument to a zero-argument accessor rather than to anything in
   * the method signature: `def repeat(word: String, count: Int = 3)` emits
   * `repeat$default$2()` as an instance method, and a constructor default emits
   * `$lessinit$greater$default$<n>()`. Core's `ParameterDefaultValueProvider` is built for
   * exactly this -- an expression the *caller* evaluates -- so the model only has to say
   * which accessor to call and whether it is static.
   *
   * The constructor accessor is static on the class only through the companion's static
   * forwarder, which the backend emits only for a *static* companion. For a class nested
   * inside another class the accessor is an instance method on the inner companion and is
   * not reachable from a call site, so no default is reported and the parameter stays
   * required -- which is the current behaviour, and better than emitting a call to a method
   * that does not exist or silently injecting a type default. `-Xno-forwarders` suppresses the
   * forwarder for every class, and with it every constructor default.
   *
   * Only a parameter with no parameters before its own list has a zero-argument accessor. The
   * accessor for a later list takes every list before it, so that the default can refer to them --
   * `class Pair(a: String)(b: String = a)` emits `$lessinit$greater$default$2(String)` -- and
   * the caller-side call, which passes nothing, failed with a NoSuchMethodError.
   */
  def defaultAccessor(symbol: Symbol)(using Context): Option[(String, Boolean)] =
    if !hasFlag(symbol, Flags.HasDefault) then
      None
    else
      val owner = symbol.owner
      val clauses = owner.info.paramNamess
      val index = clauses.flatten.indexWhere(_ == symbol.name) + 1
      val clause = clauses.indexWhere(_.contains(symbol.name))
      val precedingParameters = clauses.take(clause).map(_.size).sum
      if index <= 0 || precedingParameters > 0 then
        None
      else if owner.denot.isConstructor then
        val cls = owner.owner
        val accessor = s"$$lessinit$$greater$$default$$$index"
        Option.when(cls.isStatic && hasStaticForwarder(cls, accessor))((accessor, true))
      else
        Some((s"${methodName(owner.name)}$$default$$$index", false))

  def defaultAccessorAnnotation(accessor: String, static: Boolean): ScalaAnnotationData =
    ScalaAnnotationData(
      DefaultAccessorAnnotationName,
      java.util.Map.of[CharSequence, Object]("accessor", accessor, "static", java.lang.Boolean.valueOf(static)),
      null
    )

