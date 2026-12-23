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

import io.micronaut.serde.annotation.SerdeImport

/** Classes without annotations of their own, for others to import. */
class Coordinate(val name: String)
class District(val name: String)
class Harbour(val name: String)

/** `Vertex` is compiled already, so it is looked up on the classpath, and its builder while it
  * is. That this compiles is the test: `Vertex` has its introspection, and gets no other.
  */
@SerdeImport(value = classOf[Vertex])
class VertexImport

@SerdeImport.Repeated(Array(new SerdeImport(value = classOf[Coordinate])))
class ContainerImport

@SerdeImport(value = classOf[District])
@SerdeImport(value = classOf[Harbour])
class RepeatedImport
