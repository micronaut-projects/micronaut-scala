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

import io.micronaut.docs.async.Forecast
import jakarta.inject.Singleton

// tag::clazz[]
enum AlmanacError:
  case UnknownCity(city: String)
  case OutOfRange(degrees: Int)

@Singleton
class Almanac:
  private val averages = Map("Oslo" -> 6, "Bergen" -> 8)

  def average(city: String): Either[AlmanacError, Forecast] =
    averages.get(city).map(Forecast(city, _)).toRight(AlmanacError.UnknownCity(city))

  def check(forecast: Forecast): Either[AlmanacError, Forecast] =
    if (-60 to 60).contains(forecast.degrees) then Right(forecast)
    else Left(AlmanacError.OutOfRange(forecast.degrees))
// end::clazz[]
