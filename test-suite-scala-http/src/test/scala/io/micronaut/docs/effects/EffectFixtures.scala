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
import cats.effect.unsafe.IORuntime
import io.micronaut.context.annotation.Requires
import io.micronaut.docs.async.Forecast
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.{ClientFilter, Controller, Get, RequestFilter}
import io.micronaut.http.context.ServerHttpRequestContext
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.retry.annotation.Retryable
import jakarta.inject.Singleton
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.{Future, Promise}
import zio.{Runtime, Task, Unsafe, ZIO}

@Requires(property = "spec.name", value = "EffectLibrariesSpec")
@Controller("/effects")
class EffectController(forecasts: CatsForecasts, runtime: Runtime[Any])(using IORuntime):

  @Get("/cats/conflict")
  def catsConflict(): Future[String] =
    IO.raiseError[String](HttpStatusException(HttpStatus.CONFLICT, "cats")).unsafeToFuture()

  @Get("/zio/conflict")
  def zioConflict(): Future[String] =
    Unsafe.unsafely(runtime.unsafe.runToFuture(ZIO.fail(HttpStatusException(HttpStatus.CONFLICT, "zio"))))

  @Get("/cats/direct")
  def catsDirect(): IO[String] = IO.pure("cats")

  @Get("/zio/direct")
  def zioDirect(): Task[String] = ZIO.succeed("zio")

  @Get("/without-context")
  def withoutContext(): Future[Forecast] = forecasts.forecast("Oslo").unsafeToFuture()

  @Get("/in-context")
  def inContext(): Future[Forecast] = forecasts.forecastInContext("Oslo").unsafeToFuture()

/** Effects that always fail, and count how often they run. */
@Requires(property = "spec.name", value = "EffectLibrariesSpec")
@Singleton
class RetriedEffects(runtime: Runtime[Any])(using IORuntime):
  val runs = AtomicInteger()

  private def fail(): String =
    runs.incrementAndGet()
    throw IllegalStateException("failed")

  @Retryable(attempts = "2", delay = "1ms")
  def cats(): IO[String] = IO(fail())

  @Retryable(attempts = "2", delay = "1ms")
  def zio(): Task[String] = ZIO.attempt(fail())

  @Retryable(attempts = "2", delay = "1ms")
  def future(): Future[String] = IO(fail()).unsafeToFuture()

  def run(name: String): Future[String] = name match
    case "cats" => cats().unsafeToFuture()
    case "zio" => Unsafe.unsafely(runtime.unsafe.runToFuture(zio()))
    case "future" => future()

/** Records the server request that each call of the forecast client is made for. */
@Requires(property = "spec.name", value = "EffectLibrariesSpec")
@ClientFilter(Array("/forecasts/**"))
class CallerFilter:
  val callers = ConcurrentLinkedQueue[String]()

  @RequestFilter
  def record(): Unit =
    val request = ServerHttpRequestContext.find[Any]()
    callers.add(if request.isPresent then request.get.getPath else "none")

/** A client whose calls never complete. */
class SilentClient extends io.micronaut.docs.async.ForecastClient:
  override def forecast(city: String): Future[Forecast] = Promise[Forecast]().future
