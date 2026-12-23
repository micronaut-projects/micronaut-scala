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
package io.micronaut.docs.validation

import io.micronaut.core.annotation.Introspected
import jakarta.validation.Valid
import jakarta.validation.constraints.{Min, NotBlank, NotNull, Size}

// tag::elements[]
@Introspected
case class Playlist(
  owner: Option[String @Size(min = 1)],
  tracks: List[Track @Valid],
  tags: Set[String @NotBlank],
  ratings: Map[String @NotBlank, Integer @Min(value = 1)]
)

@Introspected
case class Track(@NotBlank title: String)
// end::elements[]

@Introspected
case class Containers(
  required: Option[String @NotNull] = Some("a"),
  vector: Vector[String @NotBlank] = Vector.empty,
  buffer: scala.collection.mutable.ArrayBuffer[String @NotBlank] = scala.collection.mutable.ArrayBuffer.empty,
  numbers: List[Int @Min(value = 1)] = Nil,
  nested: Map[String, List[String @NotBlank]] = Map.empty
)

trait Tagged[T]:
  def tags: List[String @NotBlank]
  def key: T

abstract class Named[T](val names: List[String @NotBlank], val owner: T, val owners: List[T @NotNull])

abstract class Codes[T](val codes: List[T @Size(min = 2)])

@Introspected
class ShortCodes extends Codes[String @Size(max = 5)](List("a", "abc", "abcdef"))

@Introspected
class Body extends Named[String](List(""), "o", List("o", null)), Tagged[String]:
  val tags: List[String @NotBlank] = List("")
  val key: String = "k"
  var lines: Option[String @NotBlank] = Some("")
  val numbers: java.util.List[String @NotBlank] = java.util.List.of("")
