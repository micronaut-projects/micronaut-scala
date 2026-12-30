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
package io.micronaut.docs.async

import io.micronaut.context.annotation.{Factory, Requires}
import io.micronaut.core.propagation.{PropagatedContext, PropagatedContextElement}
import io.micronaut.http.{HttpRequest, HttpResponse, HttpStatus, MutableHttpResponse}
import io.micronaut.http.annotation.{Body, Controller, Error, Get, Post, RequestFilter, ResponseFilter, ServerFilter, Status}
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.context.ServerHttpRequestContext
import io.micronaut.retry.annotation.Retryable
import io.micronaut.scala.concurrent.PropagatedExecutionContext
import jakarta.inject.Singleton
import scala.concurrent.{ExecutionContext, Future, Promise}

class OutOfStock(message: String) extends RuntimeException(message)

@Controller("/async")
class AsyncController(client: AsyncClient)(using ExecutionContext):
  @volatile var unitDone: Boolean = false

  /** Completes after the method has returned, so nothing can pass by reading it too early. */
  private def later[T](value: => T): Future[T] = Future { Thread.sleep(20); value }

  @Get("/forecast") def forecast(): Future[Forecast] = later(Forecast("Oslo", 3))
  @Get("/completed") def completed(): Future[Forecast] = Future.successful(Forecast("Rome", 30))
  @Get("/list") def list(): Future[List[Forecast]] = later(List(Forecast("Oslo", 3), Forecast("Rome", 30)))
  @Get("/int") def int(): Future[Int] = later(42)
  @Get("/missing") def missing(): Future[Forecast | Null] = later(null)
  @Get("/none") def none(): Future[Option[Forecast]] = later(None)
  @Get("/none-without-future") def noneWithoutFuture(): Option[Forecast] = None
  @Get("/some") def some(): Future[Option[Forecast]] = later(Some(Forecast("Oslo", 3)))
  @Post("/unit") def unit(): Future[Unit] = later { unitDone = true }
  @Post("/any-unit") def anyUnit(): Future[Any] = later(())
  @Post("/unit-response") def unitResponse(): Future[HttpResponse[Unit]] = later(HttpResponse.accepted().body(()))
  @Status(HttpStatus.NO_CONTENT) @Post("/no-content") def noContent(): Future[Unit] = later(())

  @Get("/response")
  def response(): Future[HttpResponse[Forecast]] =
    later(HttpResponse.created(Forecast("Oslo", 3)).header("X-Station", "north"))

  @Post("/body")
  def body(@Body forecast: Forecast): Future[Forecast] = later(forecast.copy(degrees = forecast.degrees + 1))

  @Get("/failed") def failed(): Future[Forecast] = later(throw OutOfStock("none left"))
  @Get("/failed-in-map") def failedInMap(): Future[Forecast] = later(1).map(_ => throw OutOfStock("none left"))
  @Error def outOfStock(e: OutOfStock): Future[HttpResponse[String]] = later(HttpResponse.status[String](HttpStatus.CONFLICT).body(e.getMessage))

  private def path: String =
    val request = ServerHttpRequestContext.find[Any]()
    if request.isPresent then request.get.getPath else "no request"

  @Get("/context") def context(): Future[String] = later(1).map(_ => path)

  /** The client completes its future on an event loop, which has no request of this server. */
  @Get("/context-after-client")
  def contextAfterClient(): Future[String] = client.completed().map(_ => path)

  @Get("/filtered") def filtered(): Future[String] = later("filtered")

@Client("/async")
trait AsyncClient:
  @Get("/forecast") def forecast(): Future[Forecast]
  @Get("/completed") def completed(): Future[Forecast]
  @Get("/list") def list(): Future[List[Forecast]]
  @Get("/int") def int(): Future[Int]
  @Get("/missing") def missing(): Future[Forecast | Null]
  @Get("/some") def some(): Future[Option[Forecast]]
  @Post("/unit") def unit(): Future[Unit]
  @Post("/unit") def void(): Future[Void]
  @Get("/response") def response(): Future[HttpResponse[Forecast]]
  @Post("/body") def body(@Body forecast: Forecast): Future[Forecast]
  @Get("/failed") def failed(): Future[Forecast]

@ServerFilter(Array("/async/filtered"))
class AsyncFilter(using ExecutionContext):

  @RequestFilter
  def before(request: HttpRequest[?]): Future[Unit] =
    Future { Thread.sleep(20); request.setAttribute("seen", "yes") }

  @ResponseFilter
  def after(request: HttpRequest[?], response: MutableHttpResponse[?]): Future[MutableHttpResponse[?]] =
    Future { Thread.sleep(20); response.header("X-Seen", request.getAttribute("seen", classOf[String]).orElse("no")) }

case class Tenant(name: String) extends PropagatedContextElement

object Tenant:
  def current: String =
    val tenant = PropagatedContext.getOrEmpty().find(classOf[Tenant])
    if tenant.isPresent then tenant.get.name else "none"

  def as[T](name: String)(body: => T): T =
    val supplier: java.util.function.Supplier[T] = () => body
    PropagatedContext.getOrEmpty().plus(Tenant(name)).propagate(supplier)

@Singleton
class RetriedFutures(using ExecutionContext):
  @Retryable def any(): Future[Any] = Future(())
  @Retryable def unit(): Future[Unit] = Future(())
  @Retryable def void(): Future[Void] = Future(null)
  @Retryable def orNull(): Future[String | Null] = Future(null)

object Futures:
  def onUnit(future: Future[Unit])(using ExecutionContext): Future[String] =
    future.map { (value: Unit) => value match { case () => "unit" } }

  def onVoid(future: Future[Void])(using ExecutionContext): Future[String] =
    future.map { (value: Void) => if value == null then "void" else value.toString }

  def onVirtualThread(target: ExecutionContext): Future[Boolean] = Future(Thread.currentThread.isVirtual)(using target)

/** Callbacks that are added in one context and run by whatever completes the future. */
object Callbacks:

  /** Adds a callback as one tenant, and completes the future as another. */
  def addedAsCompletedAs(target: ExecutionContext, added: String, completed: String): Future[String] =
    val promise = Promise[Int]()
    val result = Tenant.as(added)(promise.future.map(_ => Tenant.current)(using PropagatedExecutionContext.of(target)))
    Tenant.as(completed)(promise.success(1))
    result

  /** Adds a callback outside any tenant, and completes the future as one. */
  def addedOutsideCompletedAs(target: ExecutionContext, completed: String): Future[String] =
    val promise = Promise[Int]()
    val result = promise.future.map(_ => Tenant.current)(using PropagatedExecutionContext.of(target))
    Tenant.as(completed)(promise.success(1))
    result

  def startedAs(target: ExecutionContext, tenant: String): Future[String] =
    Tenant.as(tenant)(Future(Tenant.current)(using PropagatedExecutionContext.of(target)))

  /** Runs a task as an executor does, on a thread that is busy for another tenant. */
  def executedOutsideRunAs(running: String): String =
    val busy = new ExecutionContext:
      def execute(task: Runnable): Unit = Tenant.as(running)(task.run())
      def reportFailure(cause: Throwable): Unit = throw cause
    var seen = ""
    PropagatedExecutionContext.of(busy).execute(() => seen = Tenant.current)
    seen

@Requires(property = "custom.execution-context")
@Factory
class CustomExecutionContext:
  @Singleton
  def custom(): ExecutionContext = ExecutionContext.global
