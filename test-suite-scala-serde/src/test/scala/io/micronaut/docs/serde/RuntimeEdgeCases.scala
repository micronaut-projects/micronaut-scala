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

import com.fasterxml.jackson.annotation.{JsonIgnoreProperties, JsonInclude}
import io.micronaut.core.annotation.Nullable
import io.micronaut.core.convert.{MutableConversionService, TypeConverterRegistrar}
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton

import scala.collection.immutable.SortedSet
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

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

/** A map keyed by enum cases that carry data, which no field name can stand for. */
@Serdeable
case class ShapeIndex(byShape: Map[Shape, String])

/** An enum whose singleton cases pass arguments to the enum's constructor. */
enum Planet(val mass: Double):
  case Mercury extends Planet(0.33)
  case Earth extends Planet(5.97)

@Serdeable
case class Orbit(planet: Planet)

/** An enum with a singleton case and a case that carries data. */
enum Tree:
  case Leaf
  @Serdeable case Node(value: Int)

@Serdeable
case class Forest(trees: List[Tree])

/** One case of that enum, and a map keyed by it. */
@Serdeable
case class Grove(tree: Tree)

@Serdeable
case class TreeIndex(byTree: Map[Tree, String])

/** Properties that ask for a property of their value to be left out: one declared as the enum,
  * whose value is a case that carries data, one declared as that case, and one that asks for
  * nothing.
  */
@Serdeable
case class Framed(
    @JsonIgnoreProperties(Array("radius")) shape: Shape,
    @JsonIgnoreProperties(Array("radius")) circle: Shape.Circle,
    plain: Shape
)

/** An enum member that may be null, as an unknown name is read when configured to. */
@Serdeable
case class MaybeTicket(@Nullable priority: Priority)

/** A collection of the application's own: no standard companion builds it, so reading one
  * back takes a converter the application registers, from the Java list the document decodes
  * to.
  */
final class Tags(val values: List[String]) extends scala.collection.AbstractIterable[String]:
  override def iterator: Iterator[String] = values.iterator
  override def equals(other: Any): Boolean = other match
    case tags: Tags => tags.values == values
    case _          => false
  override def hashCode: Int = values.hashCode

@Singleton
class TagsConverters extends TypeConverterRegistrar:
  override def register(conversionService: MutableConversionService): Unit =
    conversionService.addConverter(
      classOf[java.util.List[?]],
      classOf[Tags],
      (list: java.util.List[?]) => Tags(list.asScala.map(String.valueOf).toList)
    )

@Serdeable
case class Tagged(tags: Tags)

/** An enum nested in an object, whose class gets no static forwarders for its cases. */
object Palette:
  enum Colour:
    case Red, Green

@Serdeable
case class Swatch(colour: Palette.Colour)

/** A value no serializer can write: nothing introspects it. */
final class Opaque

@Serdeable
case class Loose(items: List[Any], byKey: Map[String, Any])

@Serdeable
case class Keyed(byKey: Map[String, String])

object EdgeFixtures:

  def flags: Flags = Flags(scala.collection.immutable.BitSet(3, 1), mutable.BitSet(2))

  def shapeIndex: ShapeIndex = ShapeIndex(Map(Shape.Circle(1) -> "small", Shape.Circle(2) -> "large"))

  def orbit: Orbit = Orbit(Planet.Earth)

  def forest: Forest = Forest(List(Tree.Leaf, Tree.Node(1)))

  def grove: Grove = Grove(Tree.Leaf)

  def treeIndex: TreeIndex = TreeIndex(Map(Tree.Leaf -> "x"))

  def framed: Framed = Framed(Shape.Circle(1.0), Shape.Circle(2.0), Shape.Circle(3.0))

  def tagged: Tagged = Tagged(Tags(List("a", "b")))

  def swatch: Swatch = Swatch(Palette.Colour.Green)

  def opaqueElement: Loose = Loose(List("fine", Opaque()), Map.empty)

  def opaqueValue: Loose = Loose(Nil, Map("hidden" -> Opaque()))

  def nullKey: Keyed = Keyed(Map((null: String) -> "x"))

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
