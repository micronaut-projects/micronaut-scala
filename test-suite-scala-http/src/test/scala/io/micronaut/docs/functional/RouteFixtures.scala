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

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import io.micronaut.context.annotation.{Factory, Requires}
import io.micronaut.http.{HttpResponse, HttpStatus}
import io.micronaut.http.annotation.{Controller, Error}
import io.micronaut.web.router.builder.{HttpRouteSpec, HttpRoutes}
import jakarta.inject.Singleton
import scala.compiletime.testing.typeChecks
import zio.{Runtime, ZIO}

@Requires(property = "spec.name", value = "FunctionalRoutesSpec")
@Factory
class RouteFixtures:

  @Singleton
  def failing(using IORuntime, Runtime[Any]): HttpRoutes = routes =>
    routes.GET("/failing/cats").handleIO { (_, _) =>
      IO.raiseError(RouteFailure("cats"))
    }
    routes.GET("/failing/zio").handleZIO { (_, _) =>
      ZIO.die(RouteFailure("zio"))
    }

/** An exception that only the handler below maps to a response. */
class RouteFailure(message: String) extends RuntimeException(message)

@Requires(property = "spec.name", value = "FunctionalRoutesSpec")
@Controller
class RouteFailureHandler:

  @Error(global = true)
  def handle(failure: RouteFailure): HttpResponse[String] =
    HttpResponse.status[String](HttpStatus.CONFLICT).body(s"Handled: ${failure.getMessage}")

object RouteTypes:
  /** Whether a route compiles whose effect has an error that is not handled. */
  def unhandledErrorCompiles: Boolean = typeChecks(
    """def route(spec: HttpRouteSpec)(using Runtime[Any]) = spec.handleZIO((_, _) => ZIO.fail("error"))""")

  /** The same route with the error handled, so that the check above fails for that reason. */
  def handledErrorCompiles: Boolean = typeChecks(
    """def route(spec: HttpRouteSpec)(using Runtime[Any]) = spec.handleZIO((_, _) => ZIO.fail("error").fold(e => HttpResponse.badRequest(e), _ => HttpResponse.ok()))""")
