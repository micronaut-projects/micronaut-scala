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
import dotty.tools.dotc.core.Names.Name
import dotty.tools.dotc.core.Symbols.Symbol
import dotty.tools.dotc.core.{SourceLanguage, TypeErasure}
import dotty.tools.dotc.core.Types.{MethodType, PolyType, Type}
import io.micronaut.scala.processing.SymbolUtils.{hasFlag, symbolOf}
import io.micronaut.scala.processing.visitor.ScalaOverrideResolver

/**
 * Relates the methods a class inherits by the types the compiler sees them with from that class.
 *
 * @param compilerContext The context of the run, taken anew for each question
 */
private[processing] final class OverrideResolver(compilerContext: () => Context) extends ScalaOverrideResolver:

  override def isSameSignature(site: Object, name: String, method: Object, other: Object): Boolean =
    given Context = compilerContext()
    (for
      siteClass <- symbolOf(site) if siteClass.isClass
      first <- methodSymbol(method, name)
      second <- methodSymbol(other, name)
    yield
      val prefix = siteClass.thisType
      val firstInfo = prefix.memberInfo(first)
      val secondInfo = prefix.memberInfo(second)
      first.targetName == second.targetName && withinBounds(firstInfo, secondInfo) && firstInfo.matches(secondInfo)
        // In Java a method also overrides one it is the same as once that is erased, for the
        // types the class binds: accept(Number) a <T extends P> accept(T) of a Contract<Number>
        || isInheritedByJavaClass(site, method, other) && erasedParameters(firstInfo) == erasedParameters(secondInfo)
    ).getOrElse(false)

  override def isInheritedByJavaClass(site: Object, method: Object, other: Object): Boolean =
    given Context = compilerContext()
    (for
      siteClass <- symbolOf(site) if siteClass.isClass
      first <- symbolOf(method) if first.maybeOwner.isClass
      second <- symbolOf(other) if second.maybeOwner.isClass
    yield siteClass.asClass.baseClasses.exists { base =>
      hasFlag(base, Flags.JavaDefined) && base.derivesFrom(first.owner) && base.derivesFrom(second.owner)
    }).getOrElse(false)

  override def isMixedInAfter(site: Object, method: Object, other: Object): Boolean =
    given Context = compilerContext()
    (for
      siteClass <- symbolOf(site) if siteClass.isClass
      first <- symbolOf(method)
      second <- symbolOf(other)
    yield
      // The linearization, which starts with the class itself
      val order = siteClass.asClass.baseClasses
      val firstIndex = order.indexOf(first.maybeOwner)
      firstIndex >= 0 && firstIndex < order.indexOf(second.maybeOwner)
    ).getOrElse(false)

  private def erasedParameters(info: Type)(using Context): List[Name] =
    info match
      case polyType: PolyType => erasedParameters(polyType.resType)
      case methodType: MethodType => methodType.paramInfos.map(TypeErasure.sigName(_, SourceLanguage.Java))
      case _ => Nil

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
      if name.endsWith("_=") && !symbol.isSetter && symbol.setter.exists then symbol.setter else symbol
    }.filter(symbol => symbol.exists && symbol.isTerm)
