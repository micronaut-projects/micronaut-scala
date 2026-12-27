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
import dotty.tools.dotc.core.Flags
import dotty.tools.dotc.core.Symbols.{Symbol, defn}
import dotty.tools.dotc.core.{SourceLanguage, TypeErasure}
import dotty.tools.dotc.core.Types.{AppliedType, JavaArrayType, MethodType, PolyType, Type, TypeBounds, TypeRef}
import io.micronaut.scala.processing.SymbolUtils.{className, hasFlag, symbolOf}
import io.micronaut.scala.processing.visitor.ScalaOverrideResolver

import scala.annotation.tailrec

/**
 * Relates the methods a class inherits by the types the compiler sees them with from that class.
 *
 * @param compilerContext The context of the run, taken anew for each question
 */
private[processing] final class OverrideResolver(compilerContext: () => Context) extends ScalaOverrideResolver:

  override def overrides(site: Object, name: String, method: Object, other: Object): Boolean =
    given Context = compilerContext()
    (for
      siteClass <- symbolOf(site) if siteClass.isClass
      first <- methodSymbol(method, name)
      second <- methodSymbol(other, name)
    yield
      val prefix = siteClass.thisType
      val firstInfo = prefix.memberInfo(first)
      val secondInfo = prefix.memberInfo(second)
      first.allOverriddenSymbols.contains(second)
        || first.targetName == second.targetName && withinBounds(firstInfo, secondInfo) && firstInfo.matches(secondInfo)
        || isInheritedByJavaClass(siteClass, first, second) && isErasureOf(first, firstInfo, secondInfo)
    ).getOrElse(false)

  override def isResolvedByJava(site: Object, method: Object, other: Object): Boolean =
    given Context = compilerContext()
    (for
      siteClass <- symbolOf(site) if siteClass.isClass
      first <- symbolOf(method) if first.maybeOwner.isClass
      second <- symbolOf(other) if second.maybeOwner.isClass
    yield isResolvedInJava(siteClass, first, second)).getOrElse(false)

  /** The first class which has both methods chooses, and those below it inherit what it chose. */
  @tailrec
  private def isResolvedInJava(site: Symbol, first: Symbol, second: Symbol)(using Context): Boolean =
    site.asClass.parentSyms.headOption match
      case Some(superClass) if superClass.isClass && superClass.derivesFrom(first.owner) && superClass.derivesFrom(second.owner) =>
        isResolvedInJava(superClass, first, second)
      case _ => hasFlag(site, Flags.JavaDefined)

  private def isInheritedByJavaClass(site: Symbol, first: Symbol, second: Symbol)(using Context): Boolean =
    first.maybeOwner.isClass && second.maybeOwner.isClass && site.asClass.baseClasses.exists { base =>
      hasFlag(base, Flags.JavaDefined) && base.derivesFrom(first.owner) && base.derivesFrom(second.owner)
    }

  override def position(site: Object, method: Object): Int =
    given Context = compilerContext()
    (for
      siteClass <- symbolOf(site) if siteClass.isClass
      declaration <- symbolOf(method)
    yield siteClass.asClass.baseClasses.indexOf(declaration.maybeOwner)).getOrElse(-1)

  override def isMemberInsteadOf(site: Object, name: String, method: Object, other: Object): Boolean =
    given Context = compilerContext()
    (for
      siteClass <- symbolOf(site) if siteClass.isClass
      first <- methodSymbol(method, name)
      second <- methodSymbol(other, name)
    yield
      if first.maybeOwner.isClass && second.maybeOwner.isClass && isResolvedInJava(siteClass, first, second) then
        if hasFlag(first.owner, Flags.Trait) == hasFlag(second.owner, Flags.Trait) then
          // Of two classes, or two interfaces, the one below overrides the method of the other
          first.owner != second.owner && first.owner.derivesFrom(second.owner) && isInheritedInJava(siteClass, first)
        // In Java the method of any superclass comes before a default method, wherever the
        // interface is, if the class inherits it
        else if hasFlag(first.owner, Flags.Trait) then !isInheritedInJava(siteClass, second)
        else isInheritedInJava(siteClass, first)
      else
        val members = siteClass.thisType.member(first.name).alternatives.map(_.symbol)
        members.contains(first) && !members.contains(second)
    ).getOrElse(false)

  /** A package-private method is not inherited through a class of another package. */
  private def isInheritedInJava(site: Symbol, method: Symbol)(using Context): Boolean =
    !hasFlag(method, Flags.Private) &&
      (hasFlag(method, Flags.Protected) || !method.privateWithin.exists ||
        site.asClass.baseClasses.forall { base =>
          !hasFlag(base, Flags.JavaDefined) || !base.derivesFrom(method.owner) ||
            base.enclosingPackageClass == method.owner.enclosingPackageClass
        })

  override def qualifiedName(classType: Object): String | Null =
    given Context = compilerContext()
    symbolOf(classType).filter(_.isClass).map(declaredName).orNull

  private def declaredName(symbol: Symbol)(using Context): String =
    val owner = symbol.owner
    if !owner.isClass || hasFlag(owner, Flags.PackageClass) then className(symbol)
    else s"${ownerName(owner)}.${symbol.name.mangledString}"

  /** The class of an object is named after the object, as are the static members of a Java class. */
  private def ownerName(owner: Symbol)(using Context): String =
    if hasFlag(owner, Flags.ModuleClass) then
      val module = owner.sourceModule
      val name = module.name.mangledString
      if hasFlag(owner.owner, Flags.PackageClass) then
        val packageName = className(owner).stripSuffix("$").stripSuffix(name)
        s"$packageName$name"
      else if owner.owner.isClass then s"${ownerName(owner.owner)}.$name"
      else className(owner).stripSuffix("$")
    else declaredName(owner)

  /**
   * In Java a method also overrides one whose erasure is its own signature, for the types the
   * class binds: `accept(Number)` the `<T extends P> accept(T)` of a `Contract<Number>`, and
   * `accept(List)` the `accept(T)` of a `Contract<List<String>>`, which `accept(List<Integer>)`
   * does not.
   */
  private def isErasureOf(method: Symbol, info: Type, other: Type)(using Context): Boolean =
    val otherParameters = parameters(other match
      case polyType: PolyType => polyType.resType
      case _ => other)
    !info.isInstanceOf[PolyType] &&
      parameters(info).forall(isErased(_, hasFlag(method, Flags.JavaDefined))) &&
      parameters(info).map(TypeErasure.sigName(_, SourceLanguage.Java)) ==
        otherParameters.map(TypeErasure.sigName(_, SourceLanguage.Java))

  private def parameters(info: Type)(using Context): List[Type] =
    info match
      case methodType: MethodType => methodType.paramInfos.map(_.translateFromRepeated(toArray = true))
      case _ => Nil

  private def isErased(tpe: Type, java: Boolean)(using Context): Boolean =
    tpe.stripAnnots.dealias match
      case JavaArrayType(element) => isErased(element, java)
      case defn.ArrayOf(element) => isErased(element, java)
      // The compiler's reading of a raw type. The bound of a Java `?` is another
      case AppliedType(constructor, arguments) =>
        java && arguments.forall(_ == TypeBounds.empty) && isErased(constructor, java)
      case reference: TypeRef =>
        // An inner class has the type arguments of its outer one in the prefix: Outer<String>.Inner
        reference.symbol.isClass && (reference.prefix match
          case outer: (AppliedType | TypeRef) => isErased(outer, java)
          case _ => true)
      case _ => false

  /**
   * Whether the type parameters of a method accept every type those of the one it overrides do.
   * `Type.matches` compares their number only.
   */
  private def withinBounds(first: Type, second: Type)(using Context): Boolean =
    (first, second) match
      case (first: PolyType, second: PolyType) =>
        first.paramInfos.length == second.paramInfos.length &&
          first.paramInfos.zip(second.paramInfos).forall { (firstBounds, secondBounds) =>
            firstBounds.lo <:< secondBounds.lo.subst(second, first) && secondBounds.hi.subst(second, first) <:< firstBounds.hi
          }
      case _ => true

  /** The setter of a `var` has the definition of the `var` as its native type. */
  private def methodSymbol(nativeType: Object, name: String)(using Context): Option[Symbol] =
    symbolOf(nativeType).map { symbol =>
      if (name.endsWith("_=") || name.endsWith("_$eq")) && !symbol.isSetter && symbol.setter.exists then symbol.setter else symbol
    }.filter(symbol => symbol.exists && symbol.isTerm)
