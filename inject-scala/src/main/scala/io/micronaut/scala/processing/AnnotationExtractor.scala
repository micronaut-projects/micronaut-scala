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


import ExtractionContext.{*, given}
import JavaClassFileBridge.*
import MemberExtractor.*
import SymbolUtils.*
import TypeExtractor.*

private[processing] object AnnotationExtractor:

  /**
   * Annotation member defaults declared anywhere in this compilation.
   *
   * Harvesting them from a single unit made an annotation's defaults depend on which file
   * it was declared in: `@MyAnn` used in one file picked up no defaults at all when
   * `MyAnn` was declared in another, even though both were being compiled together.
   */
  def annotationDefaults(units: List[CompilationUnit])(using Context): Map[String, Map[String, Object]] =
    units.foldLeft(Map.empty[String, Map[String, Object]]) { (collected, unit) =>
      collected ++ annotationDefaultValues(unit.tpdTree)
    }

  def annotationDefaultValues(tree: tpd.Tree)(using Context): Map[String, Map[String, Object]] =
    given AnnotationDefaults = AnnotationDefaults(Map.empty)
    val parameterNames = scala.collection.mutable.LinkedHashMap[String, List[String]]()
    val defaultValues = scala.collection.mutable.LinkedHashMap[String, scala.collection.mutable.LinkedHashMap[String, Object]]()
    collectAnnotationParameterNames(tree, parameterNames)
    if parameterNames.isEmpty then
      Map.empty
    else
      collectAnnotationDefaultValues(tree, parameterNames.toMap, defaultValues)
      defaultValues.view.mapValues(_.toMap).toMap

  def collectAnnotationParameterNames(
      tree: tpd.Tree,
      parameterNames: scala.collection.mutable.LinkedHashMap[String, List[String]]
  )(using Context): Unit =
    tree match
      case packageDef: tpd.PackageDef =>
        packageDef.stats.foreach(collectAnnotationParameterNames(_, parameterNames))
      case typeDef: tpd.TypeDef if typeDef.isClassDef =>
        typeDef.rhs match
          case template: tpd.Template =>
            val symbol = typeDef.symbol
            if isAnnotationSymbol(symbol) then
              parameterNames.put(className(symbol), template.constr.termParamss.flatten.map(_.name.toString))
            template.body.foreach(collectAnnotationParameterNames(_, parameterNames))
          case _ =>
      case _ =>

  def collectAnnotationDefaultValues(
      tree: tpd.Tree,
      parameterNames: Map[String, List[String]],
      defaultValues: scala.collection.mutable.LinkedHashMap[String, scala.collection.mutable.LinkedHashMap[String, Object]]
  )(using Context, AnnotationDefaults): Unit =
    tree match
      case packageDef: tpd.PackageDef =>
        packageDef.stats.foreach(collectAnnotationDefaultValues(_, parameterNames, defaultValues))
      case typeDef: tpd.TypeDef if typeDef.isClassDef =>
        typeDef.rhs match
          case template: tpd.Template =>
            val ownerName = className(typeDef.symbol).stripSuffix("$")
            parameterNames.get(ownerName).foreach { names =>
              template.body.collect { case method: tpd.DefDef => method }.foreach { method =>
                defaultGetterIndex(method.name.toString).foreach { index =>
                  if index > 0 && index <= names.size then
                    val value = annotationValue(method.rhs)
                    if value != null then
                      val values = defaultValues.getOrElseUpdate(ownerName, scala.collection.mutable.LinkedHashMap[String, Object]())
                      values.put(names(index - 1), value)
                }
              }
            }
            template.body.foreach(collectAnnotationDefaultValues(_, parameterNames, defaultValues))
          case _ =>
      case _ =>

  def defaultGetterIndex(name: String): Option[Int] =
    val prefix = "$lessinit$greater$default$"
    if name.startsWith(prefix) then
      name.stripPrefix(prefix).toIntOption
    else
      None

  def syntheticAnnotation(name: String)(using Context, AnnotationDefaults): ScalaAnnotationData =
    val symbol = classSymbolForName(name)
    val annotationType = if isAnnotationSymbol(symbol) then annotationTypeData(symbol, Set.empty) else null
    ScalaAnnotationData(name, java.util.Map.of[CharSequence, Object](), annotationType)

  /** Whether an annotation is the named one or carries it as a stereotype. */
  def hasStereotype(annotation: ScalaAnnotationData, name: String, visited: Set[String]): Boolean =
    annotation.name() == name
      || (!visited.contains(annotation.name())
        && annotation.annotationType() != null
        && annotation.annotationType().annotations().asScala.exists(hasStereotype(_, name, visited + annotation.name())))

  /** Whether an annotation is `@Requires`, its container, or a stereotype of either. */
  def isRequirement(annotation: ScalaAnnotationData, visited: Set[String]): Boolean =
    annotation.name() == RequiresAnnotationName
      || annotation.name() == RequirementsAnnotationName
      || (!visited.contains(annotation.name())
        && annotation.annotationType() != null
        && annotation.annotationType().annotations().asScala.exists(isRequirement(_, visited + annotation.name())))

  def annotations(symbol: Symbol)(using Context, AnnotationDefaults): List[ScalaAnnotationData] =
    if symbol == Symbols.NoSymbol then
      Nil
    else
      // `scala.annotation.internal.*` is the compiler's own bookkeeping -- dotty attaches
      // `SourceFile` to every class it compiles, for instance. It is not part of the user's
      // model, and leaving it in wrote it into the annotation metadata of every generated
      // bean definition.
      // `@throws` is a declaration of thrown types, which `thrownTypes` models, not an
      // annotation on the member -- javac reports a `throws` clause the same way. Its argument
      // is a type reference in one of its spellings, which no annotation value can hold.
      val defaults = summon[AnnotationDefaults]
      if !defaults.lenient then
        defaults.runCaches match
          case Some(run) =>
            val cached = run.symbolAnnotations.get(symbol)
            if cached != null then return cached
            val modelled = modelledAnnotations(symbol)
            val result = if modelled.isEmpty then Nil else modelled.map(annotationData(_, Set.empty))
            run.symbolAnnotations.put(symbol, result)
            return result
          case None =>
      val modelled = modelledAnnotations(symbol)
      if modelled.isEmpty then Nil else modelled.map(annotationData(_, Set.empty))

  /**
   * The annotations of a symbol that belong in the model; see `annotations`. An annotation type's
   * own meta-annotations go through the same filter: reading them unfiltered put dotty's
   * `scala.annotation.internal.SourceFile` among the stereotypes of every element carrying an
   * annotation declared in Scala.
   */
  def modelledAnnotations(symbol: Symbol)(using Context): List[Annotation] =
    declaredAnnotations(symbol).filter { annotation =>
      val annotationSymbol = annotation.symbol
      if isThrowsAnnotation(annotation) then false
      else
        val name = className(annotationSymbol)
        !name.startsWith(InternalAnnotationPrefix) && name != SpecializedAnnotationName
    }

  /**
   * A symbol's annotations in the order they were written.
   *
   * dotty's `addAnnotation` prepends (`annot :: myAnnotations`), so `denot.annotations` is in
   * reverse declaration order. That is visible wherever order carries meaning: two
   * `@Location` annotations written `first` then `second` reached the metadata as
   * `second, first`, and so did the entries of the `@Repeatable` container built from them,
   * and the `@throws` clauses of a method.
   */
  def declaredAnnotations(symbol: Symbol)(using Context): List[Annotation] =
    symbol.denot.annotations.reverse

  def annotationData(
      annotation: dotty.tools.dotc.core.Annotations.Annotation,
      visitedAnnotationTypes: Set[String]
  )(using Context, AnnotationDefaults): ScalaAnnotationData =
    val symbol = annotation.symbol
    val name = className(symbol)
    val annotationType = annotationTypeData(symbol, visitedAnnotationTypes)
    ScalaAnnotationData(
      name,
      annotationValues(annotation, annotationType).asInstanceOf[JMap[CharSequence, Object]],
      annotationType
    )

  /**
   * Resolves an annotation type by name, for annotations that were never seen on an
   * extracted element -- one a visitor added programmatically, or one read from a class
   * file. Without this the metadata builder has no mirror for such an annotation and
   * silently resolves none of its meta-annotations.
   *
   * Member defaults are the ones harvested from this run's trees, for an annotation declared in
   * the compilation, and otherwise the class file's.
   */
  def resolveAnnotationType(name: String)(using Context): ScalaAnnotationTypeData | Null =
    given AnnotationDefaults = AnnotationDefaults(harvestedDefaults)
    val symbol = classSymbolForName(name)
    if isAnnotationSymbol(symbol) then annotationTypeData(symbol, Set.empty) else null

  def annotationTypeData(symbol: Symbol, visitedAnnotationTypes: Set[String])(using Context, AnnotationDefaults): ScalaAnnotationTypeData | Null =
    // Cached per run, for the complete build only: a type reached while already inside itself
    // is cut short, and that shorter form must not be what every later use sees.
    summon[AnnotationDefaults].runCaches match
      case Some(run) if visitedAnnotationTypes.isEmpty =>
        if run.annotationTypes.containsKey(symbol) then run.annotationTypes.get(symbol)
        else
          val built = uncachedAnnotationTypeData(symbol, visitedAnnotationTypes)
          run.annotationTypes.put(symbol, built)
          built
      case _ => uncachedAnnotationTypeData(symbol, visitedAnnotationTypes)

  def uncachedAnnotationTypeData(symbol: Symbol, visitedAnnotationTypes: Set[String])(using Context, AnnotationDefaults): ScalaAnnotationTypeData | Null =
    if !isAnnotationSymbol(symbol) then
      null
    else
      val name = className(symbol)
      if visitedAnnotationTypes.contains(name) then
        ScalaAnnotationTypeData(name, java.util.List.of(), java.util.Map.of(), null, null, hasFlag(symbol, Flags.JavaDefined), symbol)
      else
        val defaults = summon[AnnotationDefaults]
        declaredAnnotationTypeData(symbol, name, visitedAnnotationTypes + name)(using
          summon[Context],
          defaults.copy(enclosingAnnotationTypes = defaults.enclosingAnnotationTypes + name)
        )

  private def declaredAnnotationTypeData(symbol: Symbol, name: String, visitedAnnotationTypes: Set[String])(using
      Context,
      AnnotationDefaults
  ): ScalaAnnotationTypeData =
    val annotations = modelledAnnotations(symbol)
      .filterNot(annotation => className(annotation.symbol) == name)
      .map(annotationData(_, visitedAnnotationTypes))
    val members = annotationMembers(symbol)
    ScalaAnnotationTypeData(
      name,
      annotations.asJava,
      members,
      retentionPolicyName(annotations).orNull,
      repeatableContainerName(annotations).orNull,
      hasFlag(symbol, Flags.JavaDefined),
      symbol
    )

  /**
   * The type of an annotation written as a value of another one, or `null` inside the declaration
   * of that type itself, for which the metadata builder resolves the type by name. A type cut
   * short here would be cached as part of the type around it, and registered as the type.
   */
  def embeddedAnnotationTypeData(symbol: Symbol)(using Context, AnnotationDefaults): ScalaAnnotationTypeData | Null =
    if summon[AnnotationDefaults].enclosingAnnotationTypes.contains(className(symbol)) then null
    else annotationTypeData(symbol, Set.empty)

  def annotationMembers(symbol: Symbol)(using Context, AnnotationDefaults): LinkedHashMap[String, ScalaAnnotationMemberData] =
    val defaults = summon[AnnotationDefaults]
    if !defaults.lenient then
      defaults.runCaches match
        case Some(run) =>
          val cached = run.annotationMemberData.get(symbol)
          if cached != null then return cached
          val computed = buildAnnotationMembers(symbol)
          run.annotationMemberData.put(symbol, computed)
          return computed
        case None =>
    buildAnnotationMembers(symbol)

  private def buildAnnotationMembers(symbol: Symbol)(using Context, AnnotationDefaults): LinkedHashMap[String, ScalaAnnotationMemberData] =
    val members = LinkedHashMap[String, ScalaAnnotationMemberData]()
    // Defaults of an annotation declared in this compilation are harvested from its trees. For
    // one read from a class file the compiler keeps only that a default exists, so the value is
    // read from the class file itself -- no annotation class is loaded for it.
    val defaults = summon[AnnotationDefaults].values.get(className(symbol)) match
      case Some(harvested) if harvested.nonEmpty => harvested
      case _ => classFileAnnotationDefaults(symbol)
    val constructorParameters =
      if symbol.primaryConstructor == Symbols.NoSymbol then Map.empty[String, Symbol]
      else
        symbol.primaryConstructor.paramSymss.flatten
          .filter(_.isTerm)
          .map(parameter => parameter.name.toString -> parameter)
          .toMap
    symbol.info.decls.toList.foreach { member =>
      val memberName = member.name.toString
      if isAnnotationMember(member, memberName) then
        val memberType = annotationMemberType(member)
        members.put(
          memberName,
          ScalaAnnotationMemberData(
            memberName,
            memberAnnotations(member, constructorParameters.get(memberName)).asJava,
            defaults.getOrElse(memberName, null),
            memberType.name,
            memberType.array,
            memberType.classType,
            memberType.enumType,
            memberType.annotationType,
            member
          )
        )
    }
    members

  /**
   * An annotation member is one thing, but Scala spreads a declaration across up to three
   * symbols: the constructor parameter, the backing field, and the accessor. An annotation
   * written as `@NonBinding val debug: Boolean` lands on the parameter and the field, not on
   * the accessor -- Scala targets the accessor only for `@(NonBinding @getter)`, a
   * meta-annotation nobody writes on an annotation class, because in Java there is only one
   * place the annotation could go. Reading the accessor alone therefore dropped it, and Core,
   * which collects `@NonBinding` and `@InstantiatedMember` from the member, saw a bare member:
   * a member excluded from interceptor binding was compared anyway, and an interceptor that
   * should have matched did not.
   */
  def memberAnnotations(member: Symbol, parameter: Option[Symbol])(using
      Context,
      AnnotationDefaults
  ): List[ScalaAnnotationData] =
    val fromMember = annotations(member)
    val field = member.field
    val extra =
      parameter.toList.flatMap(annotations) ++
        (if field == Symbols.NoSymbol || field == member then Nil else annotations(field))
    if extra.isEmpty then
      fromMember
    else
      val seen = collection.mutable.LinkedHashSet.from(fromMember.map(_.name()))
      fromMember ++ extra.filter(annotation => seen.add(annotation.name()))

  def isAnnotationMember(symbol: Symbol, name: String)(using Context): Boolean =
    name.nonEmpty &&
      !name.contains("$") &&
      !name.startsWith("<") &&
      symbol.isTerm &&
      !symbol.denot.isConstructor &&
      !hasFlag(symbol, Flags.Module) &&
      !hasFlag(symbol, Flags.Synthetic) &&
      !hasFlag(symbol, Flags.Artifact)

  def annotationMemberType(symbol: Symbol)(using Context): AnnotationMemberType =
    val resultType = symbol.info match
      case methodType: MethodType => methodType.resultType
      case info => info
    annotationMemberType(resultType, array = false)

  def annotationMemberType(tpe: Type, array: Boolean)(using Context): AnnotationMemberType =
    val widened = tpe.widenDealias
    widened match
      case applied: AppliedType if typeName(applied.tycon) == "scala.Array" && applied.args.nonEmpty =>
        annotationMemberType(applied.args.head, array = true)
      case _ =>
        val name = typeName(widened)
        val symbol = widened.classSymbol
        AnnotationMemberType(
          name,
          array,
          name == classOf[Class[?]].getName,
          symbol != Symbols.NoSymbol && isEnumType(symbol),
          isAnnotationSymbol(symbol)
        )

  def retentionPolicyName(annotations: List[ScalaAnnotationData]): Option[String] =
    annotations.find(_.name() == classOf[java.lang.annotation.Retention].getName)
      .flatMap(annotation => annotationValue(annotation, "value"))
      .map(_.toString)

  def repeatableContainerName(annotations: List[ScalaAnnotationData]): Option[String] =
    annotations.find(_.name() == classOf[java.lang.annotation.Repeatable].getName)
      .flatMap(annotation => annotationValue(annotation, "value"))
      .map(classValueName)


  def annotationValue(annotation: ScalaAnnotationData, memberName: String): Option[Object] =
    annotation.values().asScala.collectFirst {
      case (key, value) if memberName.contentEquals(key) => value
    }

  def classValueName(value: Object): String =
    value match
      case classValueData: ScalaClassValueData => classValueData.name()
      case other => other.toString

  def annotationValues(
      annotation: dotty.tools.dotc.core.Annotations.Annotation,
      annotationType: ScalaAnnotationTypeData | Null
  )(using Context, AnnotationDefaults): JMap[String, Object] =
    normalizeAnnotationArgumentValues(annotationArgumentValues(annotation.arguments), annotationType)

  def annotationArgumentValues(arguments: List[tpd.Tree])(using Context, AnnotationDefaults): JMap[String, Object] =
    val values = LinkedHashMap[String, Object]()
    var positionalIndex = 0
    arguments.foreach {
      case named: tpd.NamedArg =>
        val value = annotationValue(named.arg)
        if value != null then
          values.put(named.name.toString, value)
      case tree =>
        val memberName = PositionalAnnotationMemberPrefix + positionalIndex
        val value = annotationValue(tree)
        if value != null then
          values.put(memberName, value)
        positionalIndex += 1
    }
    values

  def normalizeAnnotationArgumentValues(
      values: JMap[String, Object],
      annotationType: ScalaAnnotationTypeData | Null
  ): JMap[String, Object] =
    if values.isEmpty then
      values
    else if annotationType == null then
      val normalized = LinkedHashMap[String, Object]()
      values.asScala.foreach { case (key, value) =>
        if defaultGetterReferenceIndex(value).isEmpty then
          normalized.put(legacyPositionalAnnotationMemberName(key).getOrElse(key), value)
      }
      normalized
    else
      normalizeAnnotationArgumentValues(values, annotationType.members().keySet().asScala.toList)

  private def normalizeAnnotationArgumentValues(values: JMap[String, Object], memberNames: List[String]): JMap[String, Object] =
    val normalized = LinkedHashMap[String, Object]()
    values.asScala.foreach { case (key, value) =>
      // A member that was not supplied has no value, as in Java, where the metadata holds the
      // declared defaults apart from the values. Recording the default as a value made it one
      // the author wrote: `@AliasFor` then copied it over the member that was supplied.
      if defaultGetterReferenceIndex(value).isEmpty then
        normalized.put(positionalAnnotationMemberName(key, memberNames).getOrElse(key), value)
    }
    normalized

  /** The names of an annotation type's members, in the order `buildAnnotationMembers` models them. */
  private def annotationMemberNames(symbol: Symbol)(using Context): List[String] =
    symbol.info.decls.toList.collect {
      case member if isAnnotationMember(member, member.name.toString) => member.name.toString
    }.distinct

  def positionalAnnotationMemberName(key: String, memberNames: List[String]): Option[String] =
    if memberNames.isEmpty || !key.startsWith(PositionalAnnotationMemberPrefix) then
      None
    else
      key.stripPrefix(PositionalAnnotationMemberPrefix).toIntOption.flatMap(index => memberNames.lift(index))

  def legacyPositionalAnnotationMemberName(key: String): Option[String] =
    if !key.startsWith(PositionalAnnotationMemberPrefix) then
      None
    else
      key.stripPrefix(PositionalAnnotationMemberPrefix).toIntOption.map {
        case 0 => "value"
        case index => "value" + index
      }

  def defaultGetterReferenceIndex(value: Object): Option[Int] =
    value match
      case reference: DefaultGetterReference => Some(reference.index)
      case _ => None

  // Scala passes a call to the annotation constructor's default-argument getter for every
  // member the author did not supply. That call is not a value -- the annotation's own
  // declared default is -- so it is recognised from the callee's *symbol name*, which the
  // compiler encodes stably, rather than from the printed form of the tree.
  def defaultGetterReference(tree: tpd.Tree)(using Context): Option[DefaultGetterReference] =
    val symbol = tree.symbol
    if symbol == Symbols.NoSymbol then
      None
    else
      val name = symbol.name.toString
      if name.startsWith(ConstructorDefaultGetterPrefix) then
        name.stripPrefix(ConstructorDefaultGetterPrefix).toIntOption.map(DefaultGetterReference.apply)
      else
        None

  // Wrappers the typer adds around an annotation argument that carry no value of their
  // own. Unwrapping them structurally is what lets the cases below stay exact.
  def unwrapAnnotationTree(tree: tpd.Tree): tpd.Tree =
    tree match
      case typed: tpd.Typed => unwrapAnnotationTree(typed.expr)
      case inlined: tpd.Inlined => unwrapAnnotationTree(inlined.expansion)
      case block: tpd.Block if block.stats.isEmpty => unwrapAnnotationTree(block.expr)
      case _ => tree

  def annotationValue(tree: tpd.Tree)(using Context, AnnotationDefaults): Object | Null =
    val unwrapped = unwrapAnnotationTree(tree)
    arrayLiteralValues(unwrapped)
      .orElse(classLiteralValue(unwrapped))
      .orElse(nestedAnnotationValue(unwrapped))
      .orElse(typedConstantValue(unwrapped))
      .orElse(defaultGetterReference(unwrapped))
      .getOrElse {
        unwrapped match
          case literal: tpd.Literal =>
            annotationConstantValue(literal.const.value).orNull
          case select: tpd.Select if isEnumConstant(select.symbol) =>
            select.name.toString
          case ident: tpd.Ident if ident.name.toString == "_" =>
            null
          case ident: tpd.Ident if isEnumConstant(ident.symbol) =>
            ident.name.toString
          case _ if summon[AnnotationDefaults].lenient =>
            null
          case _ =>
            // Previously this stored the compiler's *display string* for the argument, so
            // `@Value(Foo.BAR)` -- where `BAR` is a plain `val`, which in Scala 3 has no
            // `ConstantType` -- was baked into the bean definition as the literal text
            // "Foo.BAR". Silently recording something that was never the author's value is
            // worse than refusing, so say so, at the argument's own position.
            report.error(
              "Unsupported Scala annotation value: " + unwrapped.show +
                ". Annotation members must be compile-time constants, class literals, enum " +
                "constants, arrays or nested annotations. A plain `val` is not a constant in " +
                "Scala 3; declare it `final val` to use it here.",
              unwrapped.srcPos
            )
            null
      }

  def typedConstantValue(tree: tpd.Tree)(using Context, AnnotationDefaults): Option[Object] =
    def symbolConstantValue(symbol: Symbol): Option[Object] =
      if symbol == Symbols.NoSymbol then None
      else constantTypeValue(symbol.info)

    constantTypeValue(tree.tpe)
      .orElse(symbolConstantValue(tree.symbol))
      .orElse {
        tree match
          case typed: tpd.Typed =>
            typedConstantValue(typed.expr)
          case apply: tpd.Apply =>
            typedConstantValue(apply.fun)
          case typeApply: tpd.TypeApply =>
            typedConstantValue(typeApply.fun)
          case select: tpd.Select =>
            symbolConstantValue(select.symbol)
          case ident: tpd.Ident =>
            symbolConstantValue(ident.symbol)
          case _ =>
            None
      }

  def constantTypeValue(tpe: Type)(using Context, AnnotationDefaults): Option[Object] =
    // Dealiased: a `final val` declared with an alias of a literal type, `final val X: Lit = "a"`
    // for `type Lit = "a"`, holds its constant behind the alias.
    tpe.dealias match
      case constant: ConstantType =>
        annotationConstantValue(constant.value.value)
      case method: MethodType =>
        constantTypeValue(method.resultType)
      case _ =>
        None

  def annotationConstantValue(value: Any)(using Context, AnnotationDefaults): Option[Object] =
    value match
      case null => None
      case value: String => Some(value)
      case value: java.lang.Boolean => Some(value)
      case value: java.lang.Byte => Some(value)
      case value: java.lang.Short => Some(value)
      case value: java.lang.Integer => Some(value)
      case value: java.lang.Long => Some(value)
      case value: java.lang.Float => Some(value)
      case value: java.lang.Double => Some(value)
      case value: java.lang.Character => Some(value)
      case _ => None

  /**
   * An array written as an annotation argument: `Array(...)`, `Array.empty[T]`, or the sequence
   * literal a repeated argument is passed as.
   *
   * Only those trees. Descending into every application looked for a sequence literal anywhere
   * below the argument, so in `@Outer(new Inner(Array("a", "b")))` the array inside `Inner`'s
   * arguments was taken as `Outer`'s value and the nested annotation was lost. And the elements
   * are every argument of the factory, not the first sequence found: `Array(1, 2, 3)` resolves to
   * the primitive overload `Array.apply(x: Int, xs: Int*)`, whose first element is an argument of
   * its own beside the `SeqLiteral` of the rest, so taking the sequence alone read `[2, 3]`.
   */
  def arrayLiteralValues(tree: tpd.Tree)(using Context, AnnotationDefaults): Option[Object] =
    tree match
      case seq: tpd.SeqLiteral =>
        Some(annotationArray(seq.elems.map(annotationValue).filter(_ != null), seq.elemtpt.tpe))
      case typed: tpd.Typed =>
        arrayLiteralValues(typed.expr)
      case _: tpd.Apply | _: tpd.TypeApply if isArrayFactory(tree.symbol) =>
        val elements =
          if tree.symbol.name.toString == "empty" then Nil
          // The first argument list holds the elements; a second is the `ClassTag` a generic
          // array is built with.
          else valueArgumentLists(tree).headOption.getOrElse(Nil).flatMap(arrayElementTrees)
        Some(annotationArray(elements.map(annotationValue).filter(_ != null), arrayElementType(tree.tpe)))
      case _ =>
        None

  def isArrayFactory(symbol: Symbol)(using Context): Boolean =
    symbol != Symbols.NoSymbol
      && symbol.owner == Symbols.defn.ArrayModuleClass
      && (symbol.name.toString == "apply" || symbol.name.toString == "empty")

  def valueArgumentLists(tree: tpd.Tree): List[List[tpd.Tree]] =
    tree match
      case apply: tpd.Apply => valueArgumentLists(apply.fun) :+ apply.args
      case typeApply: tpd.TypeApply => valueArgumentLists(typeApply.fun)
      case _ => Nil

  /** The elements an argument of an array factory stands for: a repeated argument is several. */
  def arrayElementTrees(tree: tpd.Tree): List[tpd.Tree] =
    tree match
      case typed: tpd.Typed => arrayElementTrees(typed.expr)
      case seq: tpd.SeqLiteral => seq.elems
      case other => List(other)

  def arrayElementType(tpe: Type)(using Context): Type =
    tpe.widenDealias match
      case applied: AppliedType if applied.tycon.typeSymbol == Symbols.defn.ArrayClass && applied.args.nonEmpty =>
        applied.args.head
      case _ => NoType

  /**
   * The JVM array for an annotation's array value, typed by its element type where that is known:
   * an `Array[Int]` member is an `int[]`, as the Java builder reads one, and an empty one is an
   * empty `int[]` rather than an empty `String[]`.
   */
  def annotationArray(values: List[Object], elementType: Type = NoType)(using Context, AnnotationDefaults): Object =
    val elementName = if elementType.exists then ScalaPrimitiveNames.get(typeName(elementType.widenDealias)) else None
    val primitive = elementName.flatMap(primitiveAnnotationArray(values, _))
    if primitive.isDefined then
      primitive.get
    else if values.forall(_.isInstanceOf[String]) then
      values.map(_.asInstanceOf[String]).toArray[String]
    else if values.forall(_.isInstanceOf[ScalaAnnotationData]) then
      values.map(_.asInstanceOf[ScalaAnnotationData]).toArray[ScalaAnnotationData]
    else
      values.toArray

  def primitiveAnnotationArray(values: List[Object], primitiveName: String): Option[Object] =
    try
      primitiveName match
        case "int" => Some(values.map(_.asInstanceOf[java.lang.Integer].intValue).toArray)
        case "long" => Some(values.map(_.asInstanceOf[java.lang.Long].longValue).toArray)
        case "short" => Some(values.map(_.asInstanceOf[java.lang.Short].shortValue).toArray)
        case "byte" => Some(values.map(_.asInstanceOf[java.lang.Byte].byteValue).toArray)
        case "char" => Some(values.map(_.asInstanceOf[java.lang.Character].charValue).toArray)
        case "boolean" => Some(values.map(_.asInstanceOf[java.lang.Boolean].booleanValue).toArray)
        case "float" => Some(values.map(_.asInstanceOf[java.lang.Float].floatValue).toArray)
        case "double" => Some(values.map(_.asInstanceOf[java.lang.Double].doubleValue).toArray)
        case _ => None
    catch case _: ClassCastException => None

  def nestedAnnotationValue(tree: tpd.Tree)(using Context, AnnotationDefaults): Option[ScalaAnnotationData] =
    tree match
      case typed: tpd.Typed =>
        nestedAnnotationValue(typed.expr)
      case apply: tpd.Apply =>
        val symbol = annotationClassSymbol(apply)
        if isAnnotationSymbol(symbol) then
          val annotationType = embeddedAnnotationTypeData(symbol)
          val values =
            if annotationType == null then
              // The type is left out inside its own declaration, but not the names of its members
              normalizeAnnotationArgumentValues(annotationArgumentValues(apply.args), annotationMemberNames(symbol))
            else annotationValuesFromArguments(apply.args, annotationType)
          Some(
            ScalaAnnotationData(
              className(symbol),
              values.asInstanceOf[JMap[CharSequence, Object]],
              annotationType
            )
          )
        else
          nestedAnnotationValue(apply.fun)
      case typeApply: tpd.TypeApply =>
        nestedAnnotationValue(typeApply.fun)
      case _ =>
        None

  def annotationClassSymbol(tree: tpd.Tree)(using Context): Symbol =
    tree match
      case typed: tpd.Typed =>
        annotationClassSymbol(typed.expr)
      case apply: tpd.Apply =>
        annotationClassSymbol(apply.fun)
      case typeApply: tpd.TypeApply =>
        annotationClassSymbol(typeApply.fun)
      case select: tpd.Select =>
        annotationClassSymbol(select.qualifier)
      case newTree: tpd.New =>
        newTree.tpt.tpe.classSymbol
      case _ =>
        tree.tpe.classSymbol

  def isClassOf(typeApply: tpd.TypeApply)(using Context): Boolean =
    typeApply.args.nonEmpty && typeApply.fun.symbol != Symbols.NoSymbol &&
      (typeApply.fun.symbol.showFullName == "scala.Predef.classOf" || typeApply.fun.symbol.name.toString == "classOf")

  def annotationValuesFromArguments(
      arguments: List[tpd.Tree],
      annotationType: ScalaAnnotationTypeData | Null
  )(using Context, AnnotationDefaults): JMap[String, Object] =
    normalizeAnnotationArgumentValues(annotationArgumentValues(arguments), annotationType)

  // A class literal carries its referenced type in a `ClazzTag` constant on the tree's
  // *type*, whatever tree shape it takes -- `classOf[Foo]` types as
  // `ConstantType(Constant(Foo, ClazzTag))`. Reading it here is what makes recognising a
  // class literal exact, where matching the callee symbol is not: the symbol of
  // `classOf` reports its name as plain `classOf`, not `scala.Predef.classOf`.
  def classConstantType(tpe: Type)(using Context): Option[Type] =
    tpe match
      case constant: ConstantType if constant.value.tag == Constants.ClazzTag =>
        Some(constant.value.typeValue)
      case _ =>
        None

  def classLiteralValue(tree: tpd.Tree)(using Context, AnnotationDefaults): Option[ScalaClassValueData] =
    classConstantType(tree.tpe)
      .map(referencedClassValue)
      .orElse(classLiteralValueFromTree(tree))

  /**
   * The class a class literal names. An array class is named as `Class.getName` names it --
   * `[Ljava.lang.String;`, `[I` -- which is how the Java builder records `String[].class`; its
   * class symbol is `scala.Array` whatever the component, so naming it by symbol recorded every
   * array class literal as the unloadable `scala.Array`.
   */
  def referencedClassValue(referenced: Type)(using Context, AnnotationDefaults): ScalaClassValueData =
    arrayClassLiteralName(referenced) match
      case Some(arrayName) => ScalaClassValueData(arrayName, null)
      case None => classValueData(classLiteralTypeName(referenced), referenced.classSymbol)

  def arrayClassLiteralName(tpe: Type)(using Context): Option[String] =
    tpe.widenDealias match
      case applied: AppliedType if applied.tycon.typeSymbol == Symbols.defn.ArrayClass && applied.args.nonEmpty =>
        val component = applied.args.head.widenDealias
        arrayClassLiteralName(component) match
          case Some(nested) => Some("[" + nested)
          case None =>
            val name = typeName(component)
            ScalaPrimitiveNames.get(name) match
              // Dotty erases an array's Unit element to BoxedUnit, not to `void`: there is no
              // `[V`, and Class.forName fails on it.
              case Some("void") => Some(s"[L${BoxedUnitName};")
              case Some(primitive) => Some("[" + primitiveDescriptor(primitive))
              case None => Some(s"[L${erasedBinaryName(component)};")
      case _ => None

  def primitiveDescriptor(primitive: String): String =
    primitive match
      case "boolean" => "Z"
      case "byte" => "B"
      case "char" => "C"
      case "double" => "D"
      case "float" => "F"
      case "int" => "I"
      case "long" => "J"
      case "short" => "S"
      case other => throw IllegalArgumentException(s"No array descriptor for the primitive $other")

  def classLiteralValueFromTree(tree: tpd.Tree)(using Context, AnnotationDefaults): Option[ScalaClassValueData] =
    tree match
      case typeApply: tpd.TypeApply if isClassOf(typeApply) =>
        Some(referencedClassValue(typeApply.args.head.tpe))
      case typed: tpd.Typed =>
        classLiteralValue(typed.expr)
      case apply: tpd.Apply =>
        classLiteralValue(apply.fun)
      case typeApply: tpd.TypeApply =>
        classLiteralValue(typeApply.fun)
      case _ =>
        None

  def classValueData(name: String, fallback: Symbol = Symbols.NoSymbol)(using Context, AnnotationDefaults): ScalaClassValueData =
    val resolvedName = resolveClassLiteralName(name, fallback)
    val classSymbol =
      if fallback != Symbols.NoSymbol then fallback
      else classSymbolForName(resolvedName)
    // Only the name inside the declaration of that very type: a type cut short here would be
    // registered as the type, and what a class value names is resolved by name when it is needed.
    val annotationType =
      if isAnnotationSymbol(classSymbol)
        && !summon[AnnotationDefaults].enclosingAnnotationTypes.contains(className(classSymbol))
      then annotationTypeData(classSymbol, Set.empty)
      else null
    ScalaClassValueData(resolvedName, annotationType)

  def classLiteralTypeName(tpe: Type)(using Context): String =
    val rawName = tpe.widenDealias match
      case applied: AppliedType if typeName(applied.tycon) != "scala.Array" => typeName(applied.tycon)
      case widened => typeName(widened)
    ScalaPrimitiveNames.getOrElse(rawName, rawName)

  def resolveClassLiteralName(name: String, fallback: Symbol)(using Context): String =
    if fallback != Symbols.NoSymbol then
      val symbolName = className(fallback)
      ScalaPrimitiveNames.getOrElse(symbolName, symbolName)
    else
      val aliased = ScalaClassLiteralAliases.getOrElse(name, name)
      val symbol = classSymbolForName(aliased)
      if symbol != Symbols.NoSymbol then
        className(symbol)
      else if aliased.contains(".") then
        javaNestedClassLiteralName(aliased).getOrElse(aliased)
      else if aliased.indexOf('$') > -1 then
        aliased
      else
        val javaLangName = s"java.lang.$aliased"
        if classSymbolForName(javaLangName) != Symbols.NoSymbol then javaLangName else aliased

  def javaNestedClassLiteralName(name: String)(using Context): Option[String] =
    val packageIndex = name.lastIndexOf('.')
    if packageIndex < 0 then
      None
    else
      val prefix = name.substring(0, packageIndex + 1)
      val simpleName = name.substring(packageIndex + 1)
      simpleName.indices.drop(1).iterator
        .filter(index => simpleName.charAt(index).isUpper)
        .map { index =>
          val candidate = s"$prefix${simpleName.substring(0, index)}$$${simpleName.substring(index)}"
          val symbol = classSymbolForName(candidate)
          if symbol != Symbols.NoSymbol then Some(className(symbol)) else None
        }
        .collectFirst { case Some(resolved) => resolved }

  // `Flags.EnumValue` (`Enum | StableRealizable`) covers simple Scala enum cases and
  // `Flags.EnumCase` (`Case | Enum`) the parameterised ones. Java enum constants are read by
  // dotty's classfile parser, which translates `ACC_ENUM` to a bare `Enum` flag without
  // `StableRealizable`, so `Flags.JavaEnumValue` never matches one; `JavaDefined | Enum` is
  // the correct set, narrowed to term symbols so the enum class itself is not mistaken for
  // one of its constants.
  //
  // Written as the union rather than as `Flags.JavaEnum`, which is exactly this pair but
  // exists only from 3.4 onwards -- the union compiles on every supported compiler.
