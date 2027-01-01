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
import org.apache.pekko.actor.typed.{ActorRef, Behavior}
import org.apache.pekko.actor.typed.scaladsl.Behaviors

// tag::clazz[]
object Station:
  enum Command:
    case Record(forecast: Forecast)
    case Read(city: String, replyTo: ActorRef[Forecast])

  def apply(degrees: Map[String, Int] = Map.empty): Behavior[Command] =
    Behaviors.receiveMessage {
      case Command.Record(Forecast(city, measured)) =>
        Station(degrees.updated(city, measured))
      case Command.Read(city, replyTo) =>
        replyTo ! Forecast(city, degrees.getOrElse(city, 0))
        Behaviors.same
    }
// end::clazz[]
