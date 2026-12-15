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
import MemberExtractor.*
import SymbolUtils.*
import TypeExtractor.*

private[processing] object JavaClassFileBridge:

  def overriddenClassFileAnnotations(overridden: Symbol)(using Context, AnnotationDefaults): ClassFileAnnotations =
    val owner = overridden.owner
    if owner.isClass && hasFlag(owner, Flags.JavaDefined) then
      classFileAnnotations(classFileParameterAnnotations(owner.asClass), overridden)
    else
      ClassFileAnnotations.None

  /**
   * A method's name as the class file spells it. Scala encodes every operator character of a
   * name -- `x_=` is `x_$eq`, `+` is `$plus`, a backticked `my-name` is `my$minusname` -- and a
   * generated call has to name the method the JVM has. Encoding only the setter suffix left
   * `def +(x: Int)` modelled as `+`, and invoking it failed with a NoSuchMethodError.
   */
  /** A Java class's static members, which the compiler keeps on the companion module class. */
  def javaStaticDeclarations(symbol: ClassSymbol)(using Context): List[Symbol] =
    val companion = symbol.companionModule
    if companion == Symbols.NoSymbol then Nil
    else companion.moduleClass.info.decls.toList.filter(member => member.isTerm && !member.isType)

  /**
   * The class file a Java class was read from, opened for its parameter annotations, or `None`
   * when the symbol did not come from a class file -- a Java source compiled jointly is parsed
   * by the compiler's own Java parser, which reads parameter annotations itself.
   */
  def classFileParameterAnnotations(symbol: ClassSymbol)(using Context): Option[ClassFileParameterAnnotations] =
    caches match
      case Some(run) if run.classFiles.containsKey(symbol) => run.classFiles.get(symbol)
      case other =>
        val file = symbol.associatedFile
        val parsed =
          if file == null || !file.name.toLowerCase(Locale.ROOT).endsWith(".class") then None
          else
            try Some(ClassFileParameterAnnotations.parse(file.toByteArray))
            catch case _: Exception => None
        other.foreach(_.classFiles.put(symbol, parsed))
        parsed

  /** A method's annotations read from its class file, in the model's terms. */
  final case class ClassFileAnnotations(
      returnType: List[ScalaAnnotationData],
      parameters: List[List[ScalaAnnotationData]],
      parameterNames: List[String] = Nil
  )

  object ClassFileAnnotations:
    val None: ClassFileAnnotations = ClassFileAnnotations(Nil, Nil)

  def classFileAnnotations(
      classFile: Option[ClassFileParameterAnnotations],
      method: Symbol
  )(using Context, AnnotationDefaults): ClassFileAnnotations =
    classFile match
      case None => ClassFileAnnotations.None
      case Some(reader) =>
        val parameters = method.paramSymss.flatten.filter(_.isTerm)
        val name = if method.denot.isConstructor then "<init>" else method.name.toString
        val read = reader.forMethod(name, parameters.map(parameter => erasedBinaryName(parameter.info)).asJava)
        ClassFileAnnotations(
          read.returnType.asScala.toList.flatMap(annotation => Option(classFileAnnotationData(annotation))),
          read.parameters.asScala.toList.map(_.asScala.toList.flatMap(annotation => Option(classFileAnnotationData(annotation)))),
          read.parameterNames.asScala.toList
        )

  def classFileFieldAnnotations(
      classFile: Option[ClassFileParameterAnnotations],
      field: Symbol
  )(using Context, AnnotationDefaults): List[ScalaAnnotationData] =
    classFile match
      case None => Nil
      case Some(reader) =>
        reader.forField(field.name.toString).asScala.toList.flatMap(annotation => Option(classFileAnnotationData(annotation)))

  def classFileAnnotationDefaults(symbol: Symbol)(using Context, AnnotationDefaults): Map[String, Object] =
    if !symbol.isClass then Map.empty
    else
      caches match
        case Some(run) if run.classFileDefaults.containsKey(symbol) => run.classFileDefaults.get(symbol)
        case other =>
          val defaults = classFileParameterAnnotations(symbol.asClass) match
            case None => Map.empty[String, Object]
            case Some(reader) =>
              reader.annotationDefaults.asScala.toList
                .flatMap((member, value) => Option(classFileAnnotationValue(value)).map(member -> _))
                .toMap
          other.foreach(_.classFileDefaults.put(symbol, defaults))
          defaults

  /**
   * A member the compiler did not enter, as the identity an element built from it is keyed on.
   * Annotation metadata is cached by native type, so the same member has to be the same object
   * every time; the class data is built once per class and holds these, which makes it so.
   */
  final case class ClassFileMember(owner: String, name: String, descriptor: String)

  /**
   * The private fields of a Java class, which the compiler does not enter; see
   * [[ClassFileParameterAnnotations.privateFields]].
   *
   * Their types are built by turning the class file's signature into the compiler's own type
   * and handing it to the same `typeData` every other member goes through, so a private
   * `List<Foo>` is modelled as one and not as a second reading of what the descriptor meant.
   */
  def javaPrivateFields(symbol: ClassSymbol, reader: ClassFileParameterAnnotations)(using Context, AnnotationDefaults): List[ScalaFieldData] =
    reader.privateFields.asScala.toList.map { field =>
      val fieldType = typeData(signatureType(field.signature, symbol, Map.empty))
      val declared = (field.annotations.asScala.toList ++ field.typeAnnotations.asScala.toList)
        .flatMap(annotation => Option(classFileAnnotationData(annotation)))
      val modifiers = LinkedHashSet[ElementModifier]()
      modifiers.add(ElementModifier.PRIVATE)
      if field.isStatic then modifiers.add(ElementModifier.STATIC)
      if field.isFinal then modifiers.add(ElementModifier.FINAL)
      ScalaFieldData(
        field.name,
        fieldType,
        (declared ++ newAnnotations(declared, typeUseNullabilityAnnotations(fieldType))).asJava,
        modifiers,
        false,
        classFileConstant(field.constantValue, field.signature),
        ClassFileMember(className(symbol), field.name, field.signature.signatureString)
      )
    }

  /**
   * The private methods of a Java class, which the compiler does not enter; see
   * [[ClassFileParameterAnnotations.privateMethods]]. A type variable the method declares
   * itself is read as its bound: nothing outside the method can name it, and its erasure is
   * what the method compiles to.
   */
  def javaPrivateMethods(symbol: ClassSymbol, reader: ClassFileParameterAnnotations)(using Context, AnnotationDefaults): List[ScalaMethodData] =
    reader.privateMethods.asScala.toList.map { method =>
      val signature = method.signature
      // The method's type parameters as symbols of their own, so that a parameter of type `K`
      // is modelled as the type variable it is -- not as its bound, which lost the variable and
      // left the method declaring none. The compiler never made these symbols, since it never
      // read the method; they are owned by a stand-in for the method and entered nowhere.
      val methodTypeParameters = javaMethodTypeParameters(symbol, method.name, signature.typeParameters.asScala.toList)
      val methodTypeVariables = methodTypeParameters.map(parameter => parameter.name.toString -> parameter.typeRef).toMap
      val owner = className(symbol)
      val parameters = signature.arguments.asScala.toList.zipWithIndex.map { (argument, index) =>
        val parameterType = typeData(signatureType(argument, symbol, methodTypeVariables))
        val name = method.parameterNames.asScala.lift(index).flatMap(Option(_)).getOrElse(s"arg$index")
        val fromClassFile = method.parameterAnnotations.parameters.asScala.lift(index)
          .map(_.asScala.toList.flatMap(annotation => Option(classFileAnnotationData(annotation))))
          .getOrElse(Nil)
        ScalaParameterData(
          name,
          parameterType,
          (fromClassFile ++ newAnnotations(fromClassFile, typeUseNullabilityAnnotations(parameterType))).asJava,
          ClassFileMember(owner, method.name, s"${signature.signatureString}#$index")
        )
      }
      val returnType = typeData(signatureType(signature.result, symbol, methodTypeVariables))
      val declared = method.annotations.asScala.toList.flatMap(annotation => Option(classFileAnnotationData(annotation)))
        ++ method.parameterAnnotations.returnType.asScala.toList.flatMap(annotation => Option(classFileAnnotationData(annotation)))
      val modifiers = LinkedHashSet[ElementModifier]()
      modifiers.add(ElementModifier.PRIVATE)
      if method.isStatic then modifiers.add(ElementModifier.STATIC)
      ScalaMethodData(
        method.name,
        returnType,
        parameters.asJava,
        methodTypeParameters.map(typeParameterData(_, Nil, explicitNullable = false, Map.empty)).asJava,
        signature.throwableSignatures.asScala.toList.map(thrown => typeData(signatureType(thrown, symbol, methodTypeVariables))).asJava,
        (declared ++ newAnnotations(declared, typeUseNullabilityAnnotations(returnType))).asJava,
        modifiers,
        false,
        ClassFileMember(owner, method.name, signature.signatureString)
      )
    }

  /**
   * Type-parameter symbols for a method read from a class file, bounded as its signature says.
   * A bound may name the parameter itself -- `<T extends Comparable<T>>` -- so the symbols
   * exist before their bounds are computed, which is what `newTypeParams` arranges.
   */
  def javaMethodTypeParameters(
      owner: ClassSymbol,
      methodName: String,
      typeParameters: List[java.lang.classfile.Signature.TypeParam]
  )(using Context): List[Symbol] =
    if typeParameters.isEmpty then Nil
    else
      val method = Symbols.newSymbol(
        owner,
        Names.termName(methodName),
        Flags.Method | Flags.Private | Flags.JavaDefined | Flags.Synthetic,
        NoType
      )
      Symbols.newTypeParams(
        method,
        typeParameters.map(parameter => Names.typeName(parameter.identifier)),
        Flags.JavaDefined,
        references =>
          val variables = typeParameters.map(_.identifier).zip(references).toMap[String, Type]
          typeParameters.map { parameter =>
            val bounds = parameter.classBound.toScala.toList ++ parameter.interfaceBounds.asScala.toList
            bounds.map(bound => signatureType(bound, owner, variables)) match
              case Nil => TypeBounds.empty
              case single :: Nil => TypeBounds.upper(single)
              case first :: rest => TypeBounds.upper(rest.foldLeft(first)(AndType.apply))
          }
      )

  /**
   * A JVM signature as the compiler's type, so that the model built from it is the model
   * built from everything else. A class the compiler cannot find is `Object`, which is what
   * javac's model says of a missing type too.
   */
  def signatureType(
      signature: java.lang.classfile.Signature,
      owner: ClassSymbol,
      methodTypeVariables: Map[String, Type]
  )(using Context): Type =
    signature match
      case base: java.lang.classfile.Signature.BaseTypeSig =>
        base.baseType match
          case 'B' => Symbols.defn.ByteType
          case 'C' => Symbols.defn.CharType
          case 'D' => Symbols.defn.DoubleType
          case 'F' => Symbols.defn.FloatType
          case 'I' => Symbols.defn.IntType
          case 'J' => Symbols.defn.LongType
          case 'S' => Symbols.defn.ShortType
          case 'Z' => Symbols.defn.BooleanType
          case _ => Symbols.defn.UnitType
      case array: java.lang.classfile.Signature.ArrayTypeSig =>
        Symbols.defn.ArrayOf(signatureType(array.componentSignature, owner, methodTypeVariables))
      case variable: java.lang.classfile.Signature.TypeVarSig =>
        methodTypeVariables.get(variable.identifier)
          .orElse(owner.typeParams.find(_.name.toString == variable.identifier).map(_.typeRef))
          .getOrElse(Symbols.defn.ObjectType)
      case classType: java.lang.classfile.Signature.ClassTypeSig =>
        val symbol = classSymbolForName(signatureClassName(classType))
        if symbol == Symbols.NoSymbol then
          Symbols.defn.ObjectType
        else
          val arguments = classType.typeArgs.asScala.toList.map(argument => signatureTypeArgument(argument, owner, methodTypeVariables))
          if arguments.isEmpty then symbol.typeRef else AppliedType(symbol.typeRef, arguments)

  def signatureTypeArgument(
      argument: java.lang.classfile.Signature.TypeArg,
      owner: ClassSymbol,
      methodTypeVariables: Map[String, Type]
  )(using Context): Type =
    argument match
      case _: java.lang.classfile.Signature.TypeArg.Unbounded =>
        TypeBounds.empty
      case bounded: java.lang.classfile.Signature.TypeArg.Bounded =>
        val bound = signatureType(bounded.boundType, owner, methodTypeVariables)
        bounded.wildcardIndicator match
          case java.lang.classfile.Signature.TypeArg.Bounded.WildcardIndicator.EXTENDS => TypeBounds.upper(bound)
          case java.lang.classfile.Signature.TypeArg.Bounded.WildcardIndicator.SUPER => TypeBounds.lower(bound)
          case _ => bound

  def signatureClassName(classType: java.lang.classfile.Signature.ClassTypeSig): String =
    classType.outerType.toScala match
      case Some(outer) => signatureClassName(outer) + "$" + classType.className.replace('/', '.')
      case None => classType.className.replace('/', '.')

  /** A field's `ConstantValue`, which the class file keeps as an int for the small types. */
  def classFileConstant(value: Object | Null, signature: java.lang.classfile.Signature): Object | Null =
    (value, signature) match
      case (null, _) => null
      case (number: Integer, base: java.lang.classfile.Signature.BaseTypeSig) =>
        base.baseType match
          case 'Z' => java.lang.Boolean.valueOf(number.intValue != 0)
          case 'C' => java.lang.Character.valueOf(number.intValue.toChar)
          case 'S' => java.lang.Short.valueOf(number.shortValue)
          case 'B' => java.lang.Byte.valueOf(number.byteValue)
          case _ => number
      case (other, _) => other

  /**
   * The binary name of a parameter type's erasure, as a JVM descriptor spells it -- what a
   * class file's method has to be matched by. A Java varargs parameter is an array.
   */
  def erasedBinaryName(tpe: Type)(using Context): String =
    tpe match
      case AppliedType(tycon, List(element)) if tycon.typeSymbol == Symbols.defn.RepeatedParamClass =>
        erasedBinaryName(element) + "[]"
      case _ =>
        TypeErasure.erasure(tpe) match
          case JavaArrayType(element) => erasedBinaryName(element) + "[]"
          case erased =>
            val symbol = erased.classSymbol
            if symbol == Symbols.NoSymbol then classOf[Object].getName
            else
              val name = className(symbol)
              ScalaPrimitiveNames.getOrElse(name, name)

  /**
   * An annotation read from a class file, in the model's terms. The type is resolved through
   * the compiler like any other, so its meta-annotations and members are the same ones an
   * annotation written in source would have.
   */
  def classFileAnnotationData(annotation: ClassFileParameterAnnotations.Annotation)(using Context, AnnotationDefaults): ScalaAnnotationData | Null =
    val symbol = classSymbolForName(annotation.typeName)
    val annotationType = if isAnnotationSymbol(symbol) then annotationTypeData(symbol, Set.empty) else null
    val values = LinkedHashMap[String, Object]()
    annotation.values.forEach { (member, value) =>
      val converted = classFileAnnotationValue(value)
      if converted != null then values.put(member, converted)
    }
    ScalaAnnotationData(
      if symbol == Symbols.NoSymbol then annotation.typeName else className(symbol),
      normalizeAnnotationArgumentValues(values, annotationType).asInstanceOf[JMap[CharSequence, Object]],
      annotationType
    )

  def classFilePackageAnnotations(bytes: Array[Byte])(using Context, AnnotationDefaults): List[ScalaAnnotationData] =
    ClassFileParameterAnnotations.classAnnotations(bytes).asScala.toList
      .flatMap(annotation => Option(classFileAnnotationData(annotation)))

  def classFileAnnotationValue(value: Object)(using Context, AnnotationDefaults): Object | Null =
    value match
      case enumValue: ClassFileParameterAnnotations.EnumValue => enumValue.constantName
      case classLiteral: ClassFileParameterAnnotations.ClassLiteral => classValueData(classLiteral.typeName)
      case nested: ClassFileParameterAnnotations.Annotation => classFileAnnotationData(nested)
      case values: java.util.List[?] =>
        annotationArray(values.asScala.toList.map(element => classFileAnnotationValue(element.asInstanceOf[Object])).filter(_ != null))
      case other => other

  def javaVarargsTypeData(symbol: Symbol)(using Context, AnnotationDefaults): Option[ScalaTypeData] =
    symbol.info match
      case AppliedType(tycon, List(element))
        if tycon.typeSymbol == Symbols.defn.RepeatedParamClass && hasFlag(symbol.owner, Flags.JavaDefined) =>
        Some(typeData(Symbols.defn.ArrayOf(element)))
      case _ =>
        None

  /**
   * Whether a class has the static forwarder of the given member of its companion.
   *
   * For a class compiled in this run that is whatever this run's `-Xno-forwarders` says. A class
   * read from the classpath was compiled by another run, with settings of its own: a library
   * built with `-Xno-forwarders` has no forwarders whatever its consumer is built with, and one
   * built without has them. Its class file is asked instead; when it cannot be read, the
   * forwarder is assumed absent, since a call to a missing method fails at run time and a
   * missing default only makes an argument required.
   */
  def hasStaticForwarder(cls: Symbol, member: String)(using Context): Boolean =
    if cls.isDefinedInCurrentRun then !summon[Context].settings.XnoForwarders.value
    else classFileStaticMethods(cls).contains(member)

  /**
   * The static methods of a classpath class, read from its class file.
   *
   * The class file is found by binary name on the compilation's classpath, which is where the
   * compiler found the class. Its symbol's `associatedFile` is no guide: for a Scala class it is
   * the TASTy file, for a class nested in an object that of the top-level owner, and on 3.3 the
   * entry of a jar has no `container` to look a sibling up in -- `VirtualFile.container` is
   * `NoAbstractFile` there -- so a library jar's forwarders were never found.
   */
  def classFileStaticMethods(cls: Symbol)(using Context): Set[String] =
    caches match
      case Some(run) if run.staticMethods.containsKey(cls) => run.staticMethods.get(cls)
      case other =>
        val methods = summon[Context].platform.classPath.findClassFile(className(cls)) match
          case Some(classFile) =>
            try ClassFileParameterAnnotations.staticMethodNames(classFile.toByteArray).asScala.toSet
            catch case _: Exception => Set.empty[String]
          case None => Set.empty[String]
        other.foreach(_.staticMethods.put(cls, methods))
        methods

