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
package io.micronaut.docs.serde

import com.fasterxml.jackson.annotation.JsonInclude
import io.micronaut.serde.annotation.Serdeable

import scala.collection.immutable.SortedSet
import scala.collection.mutable

/** An enum that is also a `java.lang.Enum`, which is how the guide says to write one that is
  * bound from configuration. Both Micronaut Serialization's enum support and the Scala one
  * accept it, which is the case that has to resolve to exactly one of them.
  */
enum Level extends java.lang.Enum[Level]:
  case Debug, Info

@Serdeable
case class Logging(level: Level)

/** An enum whose cases carry data: an algebraic data type written as an enum. The cases are
  * case classes, and there is no `valueOf` to read a name back with.
  */
enum Shape:
  @Serdeable case Circle(radius: Double)
  @Serdeable case Square(side: Double)

@Serdeable
case class Drawing(circle: Shape.Circle)

/** Values Scala allows that a format still has to say something about. */
@Serdeable
case class WithNulls(
    names: List[String],
    byName: Map[String, String],
    maybe: Option[String]
)

/** Empty collections and maps, written by a type that asks for empty values to be left out. */
@Serdeable
@JsonInclude(JsonInclude.Include.NON_EMPTY)
case class Sparse(reference: String, tags: List[String], attributes: Map[String, String])

/** A map keyed by an enum. */
@Serdeable
case class Rota(byPriority: Map[Priority, String])

/** Collections the converters used to produce as a supertype of what was declared. */
@Serdeable
case class Concrete(
    buffer: mutable.ArrayBuffer[Int],
    listBuffer: mutable.ListBuffer[String],
    sorted: SortedSet[String],
    ordered: mutable.LinkedHashMap[String, Int],
    nested: List[List[Int]]
)

/** Collections whose element type is fixed by the collection rather than declared. */
@Serdeable
case class Flags(immutableBits: scala.collection.immutable.BitSet, mutableBits: mutable.BitSet)

object EdgeFixtures:

  def flags: Flags = Flags(scala.collection.immutable.BitSet(3, 1), mutable.BitSet(2))


  def logging: Logging = Logging(Level.Info)

  def circle: Shape.Circle = Shape.Circle(2.0)

  def drawing: Drawing = Drawing(Shape.Circle(1.5))

  def withNulls: WithNulls = WithNulls(List("a", null), Map("k" -> null), Some(null))

  def emptySparse: Sparse = Sparse("A-1", Nil, Map.empty)

  def rota: Rota = Rota(Map(Priority.High -> "alice", Priority.Low -> "bob"))

  def concrete: Concrete = Concrete(
    mutable.ArrayBuffer(1, 2),
    mutable.ListBuffer("x"),
    SortedSet("b", "a"),
    mutable.LinkedHashMap("z" -> 1, "a" -> 2),
    List(List(1, 2), List(3))
  )
