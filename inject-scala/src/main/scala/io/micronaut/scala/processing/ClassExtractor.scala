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
import io.micronaut.scala.processing.visitor.ScalaPackageData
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
import MemberExtractor.*
import SymbolUtils.*
import TypeExtractor.*

private[processing] object ClassExtractor:

  /**
   * The documentation comments written on the declarations of the collected classes.
   *
   * A comment is not part of the tree it documents. The parser puts it in a side table keyed
   * by symbol -- `Comments.docCtx`, which dotty populates without any compiler flag -- so
   * unlike an annotation it cannot be carried inside the extracted model, and is paired here
   * with the native object each element reports as its own identity.
   *
   * Parameters are absent on purpose: no language documents a parameter where the parameter
   * is. A `@param` tag on the method, or on the class for a case class's properties, is what
   * documents one, and reading it is the parameter element's job.
   *
   * @param classes The classes just collected from this unit
   * @return The raw comments, keyed by native compiler object
   */
  def documentation(classes: List[ScalaClassData], packages: List[ScalaPackageData] = Nil)(using Context): JMap[Object, String] =
    val comments = JIdentityHashMap[Object, String]()
    Comments.docCtx(summon[Context]).foreach { docstrings =>
      def record(nativeType: Object): Unit =
        symbolOf(nativeType).foreach { symbol =>
          if symbol.exists then
            docstrings.docstring(symbol).foreach(comment => comments.put(nativeType, comment.raw))
        }
      classes.foreach { classData =>
        record(classData.nativeType())
        classData.methods().asScala.foreach(method => record(method.nativeType()))
        classData.constructors().asScala.foreach(constructor => record(constructor.nativeType()))
        classData.fields().asScala.foreach(field => record(field.nativeType()))
        classData.properties().asScala.foreach(property => record(property.nativeType()))
      }
      packages.foreach(packageData => record(packageData.nativeType()))
    }
    comments

  def collectPackages(unit: CompilationUnit, defaults: Map[String, Map[String, Object]])(using Context): List[ScalaPackageData] =
    caches.foreach(_.harvestedDefaults = defaults)
    given AnnotationDefaults = AnnotationDefaults(defaults)
    val packages = ListBuffer.empty[ScalaPackageData]
    collectPackageTree(unit.tpdTree, packages)
    packages.toList

  private def collectPackageTree(tree: tpd.Tree, packages: ListBuffer[ScalaPackageData])(using Context, AnnotationDefaults): Unit =
    tree match
      case packageDef: tpd.PackageDef =>
        packageDef.stats.foreach(stat => collectPackageTree(stat, packages))
      // `isPackageObject` also holds for the `<file>$package` wrapper dotty makes for a file's
      // top-level definitions, which carries no package's annotations or Scaladoc; collected, it
      // replaced the `package object` of a package another file of the same package declared.
      case typeDef: tpd.TypeDef if typeDef.isClassDef
          && typeDef.symbol.denot.isPackageObject
          && !typeDef.symbol.denot.isTopLevelDefinitionsObject =>
        val rawName = typeDef.symbol.enclosingPackageClass.fullName.toString
        val packageName = if rawName == "<empty>" || rawName == "_root_" then "" else rawName
        packages += ScalaPackageData(packageName, annotations(typeDef.symbol).asJava, typeDef)
      case _ =>

  /** The model of a package object read from its class file. */
  def packageObjectData(packageName: String, packageObject: Symbol)(using Context): ScalaPackageData =
    given AnnotationDefaults = AnnotationDefaults(harvestedDefaults)
    ScalaPackageData(packageName, annotations(packageObject).asJava, packageObject)

  def resolvePackageFromClassFile(packageName: String, bytes: Array[Byte])(using Context): ScalaPackageData | Null =
    given AnnotationDefaults = AnnotationDefaults(harvestedDefaults)
    val packageAnnotations = classFilePackageAnnotations(bytes)
    if packageAnnotations.isEmpty then null
    else ScalaPackageData(packageName, packageAnnotations.asJava, packageName)

  def collect(unit: CompilationUnit, defaults: Map[String, Map[String, Object]])(using Context): List[ScalaClassData] =
    caches.foreach(_.harvestedDefaults = defaults)
    given AnnotationDefaults = AnnotationDefaults(defaults)
    val classes = ListBuffer.empty[ScalaClassData]
    collectTree(unit.tpdTree, classes, null)
    classes.toList

  def collectTree(tree: tpd.Tree, classes: ListBuffer[ScalaClassData], enclosingTypeName: String | Null)(using Context, AnnotationDefaults): Unit =
    tree match
      case packageDef: tpd.PackageDef =>
        packageDef.stats.foreach(stat => collectTree(stat, classes, null))
      case typeDef: tpd.TypeDef if typeDef.isClassDef =>
        val classData = toClassData(typeDef, enclosingTypeName)
        classData.foreach(classes += _)
        typeDef.rhs match
          case template: tpd.Template =>
            val nestedEnclosingTypeName = classData
              .map(_.name())
              .orElse(companionClassName(typeDef.symbol))
              .orNull
            if nestedEnclosingTypeName != null then
              template.body.foreach(stat => collectTree(stat, classes, nestedEnclosingTypeName))
          case _ =>
      case _ =>

  /**
   * The native identity of an object's synthetic instance field; see `moduleClassData`.
   *
   * A position as well, the object's own: a diagnostic reported against the field is placed by
   * its native type, and an identity that was not one put every error about an `object` bean's
   * instance at no position at all.
   */
  final case class ModuleInstance(module: Symbol, executableMethodsOnly: Boolean)
      extends SrcPos, ScalaModuleInstance:
    def sourcePos(using Context): SourcePosition = module.sourcePos
    def span: Span = module.span

  /**
   * The native identity of the factory an object from the classpath is modelled as; see
   * `moduleClassData`. Annotation metadata is cached by the native object, and the plain class
   * a sealed parent lists for the same object is keyed by its symbol; sharing that, both had the
   * annotations of whichever was looked up first. A source object's factory is keyed by its tree.
   */
  final case class ModuleFactory(module: Symbol) extends SrcPos:
    def sourcePos(using Context): SourcePosition = module.sourcePos
    def span: Span = module.span

  /**
   * A Scala `object` compiles to a class with a private constructor and a public static
   * `MODULE$` holding the single instance, so Micronaut cannot instantiate it the way it
   * instantiates a class. It is modelled instead as a factory that produces that field:
   * the synthetic `MODULE$` field carries the object's own annotations, so the bean keeps
   * its scope and qualifiers, and the class carries `@Factory` and the object's requirements
   * -- annotating the class with its scope or qualifiers would make the class itself a bean,
   * built through the private constructor.
   *
   * The requirements stay on the class as well as the field. They are what conditions the
   * factory, and a factory's requirements are what condition the beans it produces: with them
   * moved to the field alone, `@Factory @Requires(property = "x") object F` produced its
   * `@Bean` methods' beans whether or not `x` was set.
   */
  def moduleClassData(data: ScalaClassData, symbol: Symbol)(using Context, AnnotationDefaults): ScalaClassData =
    val instanceType = ScalaTypeData(data.name(), primitive = false, arrayDimensions = 0, interfaceType = false, java.util.Map.of())
    val instanceAnnotations = data.annotations().asScala.toList :+ syntheticAnnotation(BeanAnnotationName)
    // Executable as a whole, as `@Executable` on a class makes every method of a Java bean
    // executable; otherwise only the methods that are executable themselves.
    val executableMethodsOnly =
      !instanceAnnotations.exists(hasStereotype(_, ExecutableAnnotationName, Set.empty)) && hasExecutableMethods(data, symbol)
    val instanceField = ScalaFieldData(
      ModuleInstanceFieldName,
      instanceType,
      (if executableMethodsOnly then instanceAnnotations :+ syntheticAnnotation(ExecutableAnnotationName)
       else instanceAnnotations).asJava,
      java.util.Set.of(ElementModifier.PUBLIC, ElementModifier.STATIC, ElementModifier.FINAL),
      false,
      null,
      // Its own identity, not the class's symbol. Annotation metadata is cached by the native
      // object an element was built from, and a classpath class is itself keyed by its symbol,
      // so the field shared the class's metadata and reported `@Factory` instead of its own
      // `@Bean`; a source class is keyed by its tree, which is why it never showed there.
      ModuleInstance(symbol, executableMethodsOnly)
    )
    ScalaClassData(
      data.name(),
      (syntheticAnnotation(FactoryAnnotationName) :: data.annotations().asScala.toList.filter(isRequirement(_, Set.empty))).asJava,
      data.modifiers(),
      data.annotationType(),
      data.interfaceType(),
      data.enumType(),
      data.typeParameters(),
      data.superType(),
      data.interfaces(),
      data.constructors(),
      data.methods(),
      (data.fields().asScala.toList :+ instanceField).asJava,
      data.properties(),
      data.enclosingTypeName(),
      data.nativeType() match
        case module: Symbol => ModuleFactory(module)
        case tree => tree
    )

  /**
   * Whether an object that is not itself a factory declares methods that are executable -- a
   * `@Controller object`'s `@Get` methods, an `@EventListener`, a `@Scheduled` job.
   *
   * The object is a bean produced from its `MODULE$` field, and core gives a produced bean
   * executable methods only when the producing element is itself `@Executable`: the methods'
   * own stereotypes are read for a declared bean, never for a produced one. So a controller
   * object had no routes -- every request was a 404 -- and nothing said why. Marking the
   * instance field `@Executable` is what a Java factory field has to say for the same bean,
   * and it is said only where there is an executable method to serve.
   *
   * A method the object inherits counts as one it declares: `object Api extends Routes` serves
   * the `@Get` of its trait as a class extending the trait does.
   */
  def hasExecutableMethods(data: ScalaClassData, symbol: Symbol)(using Context, AnnotationDefaults): Boolean =
    !data.annotations().asScala.exists(_.name() == FactoryAnnotationName)
      && (data.methods().asScala.exists(method =>
        !method.constructor() && method.annotations().asScala.exists(hasStereotype(_, ExecutableAnnotationName, Set.empty)))
        || inheritsExecutableMethods(symbol))

  def inheritsExecutableMethods(symbol: Symbol)(using Context, AnnotationDefaults): Boolean =
    symbol.isClass && symbol.asClass.baseClasses.drop(1).exists { base =>
      base != Symbols.defn.ObjectClass
        && base != Symbols.defn.AnyClass
        // `Scope.exists` is `filter(p).nonEmpty` in the supported releases, so it would model the
        // annotations of every later method after a match; the iterator stops at the first.
        && base.info.decls.iterator.exists(member =>
          member.is(Flags.Method) && !member.isConstructor && member.denot.annotations.nonEmpty
            && annotations(member).exists(hasStereotype(_, ExecutableAnnotationName, Set.empty)))
    }

  def toClassData(typeDef: tpd.TypeDef, enclosingTypeName: String | Null)(using Context, AnnotationDefaults): Option[ScalaClassData] =
    val symbol = typeDef.symbol
    if skipClass(symbol) || isUnusableObject(symbol) then
      None
    else
      typeDef.rhs match
        case template: tpd.Template =>
          val declarations = symbol.info.decls.toList
          val allMethods = template.body.collect { case method: tpd.DefDef => method }
          // Computed once per method: this record was previously built twice for every
          // method in the body, once for the accessor map and once for the method list.
          val parameterAnnotations = constructorParameterAnnotations(template.constr)
          val extractedMethods = allMethods.map(method =>
            method -> withParameterAnnotations(
              methodData(method, constructor = false, owner = symbol), parameterAnnotations))
          val methodByName = accessorCandidates(
            extractedMethods.map((method, data) => method.symbol -> data), declarations, parameterAnnotations)
          val methods = extractedMethods
            .filterNot((method, _) => skipMethod(method.symbol))
            .map((_, data) => data)
          val enumMethods =
            if isEnumType(symbol) && !hasFlag(symbol, Flags.JavaDefined) then List(enumValueOfMethodData(symbol))
            else Nil
          val companionCreators = companionStaticCreators(symbol)
          val fields = template.body.collect {
            case field: tpd.ValDef if !skipField(field.symbol) => fieldData(field)
          }
          val enumConstants = enumConstantSymbols(symbol)
            .map(enumConstantFieldData(_, symbol))
          val allFields = (fields ++ enumConstants).distinctBy(_.name())
          // `template.constr` is only the primary constructor. Scala secondary constructors are
          // ordinary `DefDef`s in the template body whose symbol is a constructor, and Micronaut
          // needs them so `@Inject` on one is honoured and so a class whose only no-argument
          // constructor is secondary still reports a default constructor.
          val secondaryConstructors = allMethods
            .filter(method => method.symbol != template.constr.symbol && method.symbol.denot.isConstructor)
            .filterNot(method => hasFlag(method.symbol, Flags.Synthetic) || hasFlag(method.symbol, Flags.Artifact))
            .map(method => methodData(method, constructor = true, owner = symbol))
          // The compiler gives a trait a constructor as well, but the interface it compiles to has
          // none, and an introspection which was told of one tried to instantiate the interface.
          val constructors =
            if isInterfaceSymbol(symbol) then Nil
            else methodData(template.constr, constructor = true, owner = symbol) +: secondaryConstructors
          val constructorProps = constructorProperties(constructorParameters(template.constr), methodByName, allFields)
          val properties = withPropertyAnnotations(
            constructorProps ++ bodyProperties(declarations, methodByName, allFields, constructorProps.map(_.name).toSet),
            parameterAnnotations
          )
          val parents = withoutObject(template.parents.map(typeData))
          val superType = parents.find(parent => !parent.interfaceType()).orNull
          val interfaces = parents.filter(_.interfaceType())
          val permitted = permittedClasses(symbol)
          val classData = ScalaClassData(
            className(symbol),
            annotations(symbol).asJava,
            modifiers(symbol).asJava,
            isAnnotationSymbol(symbol),
            isInterfaceSymbol(symbol),
            isEnumType(symbol),
            typeParameters(symbol).asJava,
            superType,
            interfaces.asJava,
            constructors.asJava,
            (methods ++ enumMethods ++ companionCreators).asJava,
            allFields.asJava,
            properties.asJava,
            enclosingTypeName,
            typeDef,
            java.util.List.of(),
            permitted.map(className).asJava,
            permittedObjects(permitted).asJava,
            hasFlag(symbol, Flags.JavaDefined)
          )
          Some(if hasFlag(symbol, Flags.ModuleClass) then moduleClassData(classData, symbol) else classData)
        case _ =>
          None

  /**
   * A class's parents as the model reports them, without `Object`.
   *
   * `Object` is never a supertype worth reporting, and filtering it by the parent's own name
   * was not enough: the compiler gives `java.lang.Object` itself the parent `scala.Any`, and
   * `Any` is modelled as `Object` because that is what it erases to -- so `Object` reported
   * `Object` as its superclass, and every walk up a hierarchy that reached it never returned.
   * The filter has to apply to the name the model reports.
   */
  def withoutObject(parents: List[ScalaTypeData]): List[ScalaTypeData] =
    parents.filterNot(parent => parent.name() == classOf[Object].getName)

  /**
   * The members that may back a property, by name: accessor-shaped methods and the `val`/`var`
   * declarations themselves.
   *
   * Only accessor-shaped methods are candidates. Keying every method by its bare name meant an
   * overload displaced the accessor -- for `def value: String` plus `def value(i: Int): String`
   * the last one written won, and the property took its type, modifiers and annotations from
   * the overload. A setter can be overloaded as well: it is the one which takes the type of the
   * getter, and `def value_=(i: Int)` alone is none for a `String`.
   */
  def accessorCandidates(
      extractedMethods: List[(Symbol, ScalaMethodData)],
      declarations: List[Symbol],
      parameterAnnotations: Map[String, List[ScalaAnnotationData]]
  )(using Context, AnnotationDefaults): LinkedHashMap[String, ScalaMethodData] =
    val methodByName = LinkedHashMap[String, ScalaMethodData]()
    val setters = ListBuffer.empty[(String, ScalaMethodData)]
    extractedMethods.foreach { (method, data) =>
      if !skipAccessorCandidate(method) then
        val name = method.name.toString
        val isWriteAccessor = name.endsWith("_=")
        val parameterCount = data.parameters().size
        if isWriteAccessor && parameterCount == 1 then setters += name -> data
        else if !isWriteAccessor && parameterCount == 0 then methodByName.put(name, data)
    }
    declarations.foreach { declaration =>
      val declarationName = declaration.name.toString
      if isPropertyDeclaration(declaration, declarationName) || isPropertySetterDeclaration(declaration, declarationName) then
        methodByName.put(declarationName, withParameterAnnotations(
          methodData(declaration, constructor = false, owner = declaration.owner), parameterAnnotations))
    }
    setters.foreach { (name, setter) =>
      val getter = methodByName.get(name.stripSuffix("_="))
      if getter != null && setter.parameters().get(0).resolvedType().isSameType(getter.resolvedReturnType()) then
        methodByName.putIfAbsent(name, setter)
    }
    methodByName

  /**
   * The model of a Scala class the compiler read from the classpath, or `null` when the name is
   * not a Scala class it knows.
   *
   * This is the shape of every incremental build: the files that changed are compiled, and
   * every type they refer to is read back from its class file and TASTy. Reading those with
   * Java's conventions -- the only thing a classloader can do -- described a case class by the
   * tuple accessors it compiles to, `_1, _2, _3`, because a Scala accessor is named for its
   * property and follows no getter convention there is to recognise. Micronaut Data rejected
   * every entity on the second compilation of a repository.
   *
   * The compiler already knows better. A classpath Scala type is unpickled into the same
   * symbols a source type has, flags and all, so the model is built from those with the same
   * rules the source path applies. The two paths differ only where a class file has nothing to
   * read: constant expressions and doc comments.
   *
   * A Java class is read the same way. Its symbol is the compiler's reading of the class file
   * -- generics from the `Signature` attribute, names from `MethodParameters`, annotations of
   * both retentions on the class and its members -- with one omission: dotty's parser does not
   * read the annotations on parameters, and those are where Micronaut looks most. They are
   * read from the class file's bytes with the JDK's class-file API and added to the model;
   * see [[ClassFileParameterAnnotations]]. Nothing is loaded for any of it.
   */
  def resolveClasspathClass(name: String)(using Context): ScalaClassData | Null =
    given AnnotationDefaults = AnnotationDefaults(harvestedDefaults)
    val symbol = classSymbolForName(name)
    if symbol == Symbols.NoSymbol || !symbol.isClass || hasFlag(symbol, Flags.PackageClass) then
      null
    // The same rule as for a source class: an annotated `object` is a bean factory, and an
    // unannotated one -- the ordinary companion of a class -- is not modelled at all. Modelling
    // it made every library's companion object a `@Factory` `@Singleton`.
    else if hasFlag(symbol, Flags.ModuleClass) && !isModelledObject(symbol) then
      null
    else
      val classData = classpathClassData(symbol.asClass)
      if hasFlag(symbol, Flags.ModuleClass) then moduleClassData(classData, symbol) else classData

  /**
   * The models of the objects among the subtypes of a sealed type, as the plain classes they
   * compile to. A lookup by name finds no unannotated object, or it would import every library's
   * companions, and an annotated one it finds as a factory of itself, without its annotations.
   */
  def permittedObjects(permitted: List[Symbol])(using Context, AnnotationDefaults): List[ScalaClassData] =
    permitted.filter(hasFlag(_, Flags.ModuleClass)).map(child => classpathClassData(child.asClass))

  private def isModelledObject(symbol: Symbol)(using Context, AnnotationDefaults): Boolean =
    hasFlag(symbol, Flags.ModuleClass) && isStaticObject(symbol) && annotations(symbol).nonEmpty

  def classpathClassData(symbol: ClassSymbol)(using Context, AnnotationDefaults): ScalaClassData =
    val java = hasFlag(symbol, Flags.JavaDefined)
    // As from a source: what an object encloses is nested in the class it is the companion of,
    // unless the object is modelled itself
    val enclosingTypeName =
      if symbol.owner.isClass && !isModelledObject(symbol.owner) then
        companionClassName(symbol.owner).filterNot(_ => hasFlag(symbol.owner, Flags.PackageClass | Flags.JavaDefined)).getOrElse(enclosingClassName(symbol))
      else enclosingClassName(symbol)
    // The compiler keeps a Java class's static members on its companion module class, which
    // is where a Scala object's members live too; for a Java class they are simply the rest
    // of the class.
    val declarations = symbol.info.decls.toList ++ (if java then javaStaticDeclarations(symbol) else Nil)
    val classFile = if java then classFileParameterAnnotations(symbol) else None
    val primaryConstructor = symbol.primaryConstructor
    val parameters = constructorParameters(primaryConstructor)
    // On a classpath type, a constructor parameter's annotations can come from the class
    // file even when dotty did not retain them on the TASTy symbol. Reuse the extracted
    // constructor parameters so property annotations see both sources.
    val primaryConstructorData =
      if primaryConstructor == Symbols.NoSymbol then None
      else Some(methodData(primaryConstructor, constructor = true, owner = symbol, classFileAnnotations(classFile, primaryConstructor)))
    val parameterAnnotations = primaryConstructorData.toList
      .flatMap(_.parameters().asScala)
      .map(parameter => parameter.name() -> parameter.annotations().asScala.toList.filterNot(
        _.name() == DefaultAccessorAnnotationName
      ))
      .filter(_._2.nonEmpty)
      .toMap
    val extractedMethods = declarations
      .filter(member => member.isTerm && hasFlag(member, Flags.Method) && !member.denot.isConstructor)
      .map(method => method -> withParameterAnnotations(
        methodData(method, constructor = false, owner = symbol, classFileAnnotations(classFile, method)), parameterAnnotations))
    val methodByName = accessorCandidates(extractedMethods, declarations, parameterAnnotations)
    val methods = extractedMethods
      .filterNot((method, _) => skipMethod(method))
      .map((_, data) => data) ++ classFile.toList.flatMap(reader => javaPrivateMethods(symbol, reader))
    // A Java enum has real `values` and `valueOf` statics, and a Java class's statics are
    // already its own; the two companion-object devices are Scala's.
    val enumMethods =
      if isEnumType(symbol) && !java then List(enumValueOfMethodData(symbol))
      else Nil
    val companionCreators = if java then Nil else companionStaticCreators(symbol)
    // The compiler enters a Java class's nested classes with a module val each, for their
    // statics. That is the compiler's device, not a field the class file declares -- and
    // modelling it as one resolved its type, which completes the nested class, and dotty
    // cannot parse the class file of a JDK inner class on its own: `ArrayList$Itr` refers to
    // the `E` of its outer class, which the reader has not put in scope, and the file is
    // reported as broken. That turned `class Strings extends java.util.ArrayList[String]`
    // into a compilation error.
    val fields = declarations
      .filter(member => member.isTerm && !hasFlag(member, Flags.Method) && !member.denot.isConstructor && !skipField(member))
      .filterNot(member => java && hasFlag(member, Flags.Module))
      .map(field => fieldData(field, classFileFieldAnnotations(classFile, field)))
      ++ classFile.toList.flatMap(reader => javaPrivateFields(symbol, reader))
    val enumConstants = enumConstantSymbols(symbol)
      .map(enumConstantFieldData(_, symbol))
    val allFields = (fields ++ enumConstants).distinctBy(_.name())
    val secondaryConstructors = declarations
      .filter(member => member != primaryConstructor && member.denot.isConstructor)
      .filterNot(member => hasFlag(member, Flags.Synthetic) || hasFlag(member, Flags.Artifact))
      .map(constructor => methodData(constructor, constructor = true, owner = symbol, classFileAnnotations(classFile, constructor)))
    // As for a trait in source, there is no constructor in the interface.
    val constructors = if isInterfaceSymbol(symbol) then Nil else primaryConstructorData.toList ++ secondaryConstructors
    // A Java class has no Scala properties. What it has are getters and setters, which core
    // derives from the methods by Java's own conventions when the element is asked.
    val constructorProps = if java then Nil else constructorProperties(parameters, methodByName, allFields)
    val properties =
      if java then Nil
      else withPropertyAnnotations(
        constructorProps ++ bodyProperties(declarations, methodByName, allFields, constructorProps.map(_.name).toSet),
        parameterAnnotations
      )
    val parents = parentTypes(symbol, symbol.classInfo.declaredParents, typeData(_))
    val permitted = permittedClasses(symbol)
    ScalaClassData(
      className(symbol),
      annotations(symbol).asJava,
      modifiers(symbol).asJava,
      isAnnotationSymbol(symbol),
      isInterfaceSymbol(symbol),
      isEnumType(symbol),
      typeParameters(symbol).asJava,
      parents.superType,
      parents.interfaces.asJava,
      constructors.asJava,
      (methods ++ enumMethods ++ companionCreators).asJava,
      allFields.asJava,
      properties.asJava,
      enclosingTypeName,
      symbol,
      nestedClassNames(symbol, java).asJava,
      permitted.map(className).asJava,
      permittedObjects(permitted).asJava,
      java
    )


/**
 * Facade exposing Scala AST/symbol extraction to the compiler plugin phases.
 */
private[processing] object ScalaModelExtractor:

  type ExtractionCaches = ExtractionContext.ExtractionCaches
  def ExtractionCaches(): ExtractionCaches = new ExtractionContext.ExtractionCaches()
  val ExtractionCachesKey: Property.Key[ExtractionCaches] = ExtractionContext.ExtractionCachesKey

  def annotationDefaults(units: List[CompilationUnit])(using Context): Map[String, Map[String, Object]] =
    AnnotationExtractor.annotationDefaults(units)

  def documentation(classes: List[ScalaClassData], packages: List[ScalaPackageData] = Nil)(using Context): JMap[Object, String] =
    ClassExtractor.documentation(classes, packages)

  def collectPackages(unit: CompilationUnit, defaults: Map[String, Map[String, Object]])(using Context): List[ScalaPackageData] =
    ClassExtractor.collectPackages(unit, defaults)

  def collect(unit: CompilationUnit, defaults: Map[String, Map[String, Object]])(using Context): List[ScalaClassData] =
    ClassExtractor.collect(unit, defaults)

  def resolvePackageFromClassFile(packageName: String, bytes: Array[Byte])(using Context): ScalaPackageData | Null =
    ClassExtractor.resolvePackageFromClassFile(packageName, bytes)

  def packageObjectData(packageName: String, packageObject: Symbol)(using Context): ScalaPackageData =
    ClassExtractor.packageObjectData(packageName, packageObject)

  def resolveClasspathClass(name: String)(using Context): ScalaClassData | Null =
    ClassExtractor.resolveClasspathClass(name)

  def resolveAnnotationType(name: String)(using Context): ScalaAnnotationTypeData | Null =
    AnnotationExtractor.resolveAnnotationType(name)
