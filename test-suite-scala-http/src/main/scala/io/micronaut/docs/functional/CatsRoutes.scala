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
import cats.effect.IO
import cats.effect.unsafe.IORuntime
import io.micronaut.http.{HttpRequest, HttpResponse, PathVariables}
import io.micronaut.web.router.builder.{HttpBodyRouteSpec, HttpRouteSpec}

extension (route: HttpRouteSpec)
  def handleIO(handler: (HttpRequest[?], PathVariables) => IO[HttpResponse[?]])(using IORuntime): Unit =
    route.handleAsync((request, path) => handler(request, path).unsafeToCompletableFuture())

extension [B](route: HttpBodyRouteSpec[B])
  def handleIO(handler: (HttpRequest[?], PathVariables, B) => IO[HttpResponse[?]])(using IORuntime): Unit =
    route.handleAsync((request, path, body) => handler(request, path, body).unsafeToCompletableFuture())
// end::clazz[]
