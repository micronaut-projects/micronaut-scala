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
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.{Body, Controller, Get, PathVariable, Post, Status}
import org.apache.pekko.actor.typed.ActorSystem
import org.apache.pekko.actor.typed.scaladsl.AskPattern.*
import org.apache.pekko.stream.scaladsl.{Sink, Source}
import org.apache.pekko.util.Timeout
import org.reactivestreams.Publisher
import scala.concurrent.Future
import scala.concurrent.duration.DurationInt

// tag::clazz[]
@Controller("/pekko/forecasts")
class PekkoForecastController(station: ActorSystem[Station.Command]):
  private given ActorSystem[?] = station
  private given Timeout = 5.seconds

  @Post
  @Status(HttpStatus.ACCEPTED)
  def record(@Body forecast: Forecast): Unit =
    station ! Station.Command.Record(forecast)

  @Get("/{city}")
  def forecast(@PathVariable city: String): Future[Forecast] =
    station.ask(replyTo => Station.Command.Read(city, replyTo))
// end::clazz[]

// tag::stream[]
  @Get("/{city}/week")
  def week(@PathVariable city: String): Publisher[Forecast] =
    Source(1 to 7)
      .mapAsync(parallelism = 1)(_ => forecast(city))
      .runWith(Sink.asPublisher(fanout = false))
// end::stream[]
