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

import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import scala.concurrent.{ExecutionContext, Future}

// tag::clazz[]
@Singleton
class Shelf(books: BookRepository)(using ExecutionContext):

  /** Saves all the books or, if one of them is refused, none. */
  @Transactional
  def add(added: List[Book]): Unit = added.foreach(books.save)

  /** Does the same without holding the thread of the caller. */
  def addLater(added: List[Book]): Future[Unit] = Future(add(added))
// end::clazz[]
