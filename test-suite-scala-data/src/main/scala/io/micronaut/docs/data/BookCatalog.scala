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
package io.micronaut.docs.data

import io.micronaut.data.jdbc.annotation.JdbcRepository
import io.micronaut.data.model.query.builder.sql.Dialect
import io.micronaut.data.repository.GenericRepository

/** What the catalogs of this application have in common. */
trait Catalog[E, ID] extends GenericRepository[E, ID]:

  def findById(id: ID): java.util.Optional[E]

  def save[S <: E](entity: S): S

/** Books, with inherited methods declared again to say what they return for a book. */
@JdbcRepository(dialect = Dialect.H2)
trait BookCatalog extends Catalog[Book, java.lang.Long]:

  override def findById(id: java.lang.Long): java.util.Optional[Book]

  override def save[S <: Book](entity: S): S
