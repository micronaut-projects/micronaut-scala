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
package io.micronaut.docs.functional

// tag::clazz[]
import io.micronaut.context.annotation.Factory
import io.micronaut.docs.async.Forecast
import io.micronaut.http.HttpResponse
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton

@Factory
class AlmanacRoutes:

  @Singleton
  def routes(almanac: Almanac): HttpRoutes = routes =>
    routes.GET("/almanac/{city}").handle { (_, path) =>
      almanac.average(path.getString("city")).fold(rejected, HttpResponse.ok(_))
    }
    routes.POST("/almanac").body(classOf[Forecast]).handle { (_, _, forecast) =>
      almanac.check(forecast).fold(rejected, HttpResponse.ok(_))
    }

def rejected(error: AlmanacError): HttpResponse[?] = error match
  case AlmanacError.UnknownCity(city) => HttpResponse.notFound(s"Unknown city: $city")
  case AlmanacError.OutOfRange(degrees) => HttpResponse.badRequest(s"Out of range: $degrees")
// end::clazz[]
