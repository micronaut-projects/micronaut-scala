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

import com.fasterxml.jackson.annotation.{JsonSubTypes, JsonTypeInfo}
import io.micronaut.serde.annotation.Serdeable

/** Subtypes which are told apart by the names their parent gives them. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME)
@JsonSubTypes(Array(
  new JsonSubTypes.Type(value = classOf[RoundTile], name = "round"),
  new JsonSubTypes.Type(value = classOf[EvenTile], name = "even")
))
@Serdeable
trait Tile

@Serdeable
case class RoundTile(radius: Int) extends Tile

@Serdeable
case class EvenTile(side: Int) extends Tile

/** The same, with the subtypes before their parent and nested in an object. */
object Tracks:
  @Serdeable
  case class Rail(length: Int) extends Track

  @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
  @JsonSubTypes(Array(new JsonSubTypes.Type(value = classOf[Rail], name = "steel-rail")))
  @Serdeable
  trait Track
