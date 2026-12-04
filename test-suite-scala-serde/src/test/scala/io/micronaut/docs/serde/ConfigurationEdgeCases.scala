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

import io.micronaut.context.annotation.ConfigurationProperties

import scala.collection.mutable
import scala.concurrent.duration.FiniteDuration

/** Configuration declared with Scala's own value types rather than the Java ones. */
@ConfigurationProperties("scheduling")
case class Scheduling(
    priority: Priority,
    timeout: FiniteDuration,
    retries: Option[List[Int]] = None,
    budget: BigDecimal = BigDecimal(0),
    queue: mutable.ArrayDeque[String] = mutable.ArrayDeque.empty
)
