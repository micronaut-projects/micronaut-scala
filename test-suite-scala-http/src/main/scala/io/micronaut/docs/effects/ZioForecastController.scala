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

import io.micronaut.docs.async.Forecast
import io.micronaut.http.annotation.{Controller, Get, PathVariable}
import scala.concurrent.Future
import zio.{Runtime, Unsafe}

// tag::clazz[]
@Controller("/zio/forecasts")
class ZioForecastController(forecasts: ZioForecasts, runtime: Runtime[Any]):

  @Get("/{city}")
  def forecast(@PathVariable city: String): Future[Forecast] =
    Unsafe.unsafely(runtime.unsafe.runToFuture(forecasts.forecast(city)))
// end::clazz[]
