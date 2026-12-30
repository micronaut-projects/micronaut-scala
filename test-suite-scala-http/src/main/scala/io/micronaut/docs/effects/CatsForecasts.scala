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
package io.micronaut.docs.effects

import cats.effect.IO
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.docs.async.{Forecast, ForecastClient}
import jakarta.inject.Singleton
import scala.concurrent.duration.DurationInt

// tag::clazz[]
@Singleton
class CatsForecasts(client: ForecastClient):

  def forecast(city: String): IO[Forecast] =
    IO.fromFuture(IO(client.forecast(city))).timeoutAndForget(5.seconds)
// end::clazz[]

// tag::context[]
  def forecastInContext(city: String): IO[Forecast] =
    // Read when the method is called, on the thread of the request
    val context = PropagatedContext.getOrEmpty()
    IO.fromFuture(IO(context.propagate(() => client.forecast(city))))
// end::context[]
