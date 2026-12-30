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

import cats.effect.unsafe.IORuntime
import io.micronaut.context.ApplicationContext
import io.micronaut.core.type.Argument
import io.micronaut.docs.async.Forecast
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import java.util.concurrent.TimeoutException
import org.apache.pekko.actor.typed.ActorSystem
import scala.concurrent.Await
import scala.concurrent.duration.Duration
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

/**
 * The guide's examples of Pekko, Cats Effect and ZIO, against a running server.
 */
class EffectLibrariesSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'EffectLibrariesSpec'])

    @Shared
    @AutoCleanup
    HttpClient httpClient = server.applicationContext.createBean(HttpClient, server.URL)

    BlockingHttpClient getHttp() {
        httpClient.toBlocking()
    }

    void "a controller answers with the value of a #library effect"() {
        expect:
        http.retrieve("/$library/forecasts/Oslo", Forecast) == new Forecast('Oslo', 21)

        where:
        library << ['cats', 'zio']
    }

    void "the failure of a #library effect sets the status"() {
        when:
        http.retrieve("/effects/$library/conflict")

        then:
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.CONFLICT

        where:
        library << ['cats', 'zio']
    }

    void "a #library effect that a controller returns itself is an error"() {
        when:
        http.retrieve("/effects/$library/direct")

        then:
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.INTERNAL_SERVER_ERROR

        where:
        library << ['cats', 'zio']
    }

    void "a failing method that returns a #type is run #runs times by @Retryable"() {
        given:
        def effects = server.applicationContext.getBean(RetriedEffects)
        effects.runs().set(0)

        when:
        Await.result(effects.run(type), Duration.create(10, 'seconds'))

        then:
        thrown(IllegalStateException)
        effects.runs().get() == runs

        where:
        type     || runs
        'cats'   || 1
        'zio'    || 1
        'future' || 3
    }

    void "a client called #path sees the request of #caller"() {
        given:
        def callers = server.applicationContext.getBean(CallerFilter).callers()
        callers.clear()

        when:
        http.retrieve("/effects/$path", Forecast)

        then:
        callers.unique() as List == [caller]

        where:
        path              || caller
        'without-context' || 'none'
        'in-context'      || '/effects/in-context'
    }

    void "a call that never completes times out"() {
        given:
        def runtime = server.applicationContext.getBean(IORuntime)
        def forecast = new CatsForecasts(new SilentClient()).forecast('Oslo')

        when:
        Await.result(forecast.unsafeToFuture(runtime), Duration.create(20, 'seconds'))

        then: 'with the message of Cats Effect, and not that of the wait above'
        def e = thrown(TimeoutException)
        e.message == '5 seconds'
    }

    void "a controller asks an actor"() {
        when:
        def response = http.exchange(HttpRequest.POST('/pekko/forecasts', new Forecast('Bergen', 9)))

        then:
        response.status() == HttpStatus.ACCEPTED
        http.retrieve('/pekko/forecasts/Bergen', Forecast) == new Forecast('Bergen', 9)
    }

    void "a controller streams a Pekko source"() {
        given:
        http.exchange(HttpRequest.POST('/pekko/forecasts', new Forecast('Hamar', 4)))

        expect:
        http.retrieve(HttpRequest.GET('/pekko/forecasts/Hamar/week'), Argument.listOf(Forecast)) == [new Forecast('Hamar', 4)] * 7
    }

    void "the actor system stops with the application"() {
        given:
        def context = ApplicationContext.run()
        def system = context.getBean(ActorSystem)

        when:
        context.close()

        then:
        new PollingConditions(timeout: 10).eventually {
            assert system.whenTerminated().isCompleted()
        }
    }
}
