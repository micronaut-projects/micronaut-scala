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

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.scala.concurrent.PropagatedExecutionContext
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.duration.Duration
import scala.runtime.BoxedUnit
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * {@code scala.concurrent.Future} where Micronaut has to wait for it, against a running server.
 *
 * <p>The endpoints complete their futures after the method has returned. A future that Micronaut
 * took for the result itself is therefore written as an object rather than as its value, and
 * advice that did not wait for it sees no failure.</p>
 */
class ScalaFutureSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'ScalaFutureSpec'])

    @Shared
    @AutoCleanup
    HttpClient httpClient = server.applicationContext.createBean(HttpClient, server.URL)

    BlockingHttpClient getHttp() {
        httpClient.toBlocking()
    }

    AsyncClient getClient() {
        server.applicationContext.getBean(AsyncClient)
    }

    static <T> T resultOf(Future<T> future) {
        Await.result(future, Duration.create(10, 'seconds'))
    }

    void "the guide example is served, called and retried"() {
        given:
        def forecasts = server.applicationContext.getBean(ForecastClient)
        def station = server.applicationContext.getBean(WeatherStation)

        expect: 'the first reading fails and the second is returned'
        resultOf(forecasts.forecast('Oslo')) == new Forecast('Oslo', 21)
        station.attempts().get() == 2
    }

    void "a controller answers #path with the value of its future"() {
        expect:
        http.retrieve("/async/$path") == body

        where:
        path        | body
        'forecast'  | '{"city":"Oslo","degrees":3}'
        'completed' | '{"city":"Rome","degrees":30}'
        'list'      | '[{"city":"Oslo","degrees":3},{"city":"Rome","degrees":30}]'
        'int'       | '42'
        'some'      | '{"city":"Oslo","degrees":3}'
    }

    void "a future of null is not found"() {
        when:
        http.retrieve('/async/missing')

        then:
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.NOT_FOUND
    }

    void "a future of None is answered as None is"() {
        when:
        def future = http.exchange('/async/none', String)
        def value = http.exchange('/async/none-without-future', String)

        then: 'JSON null, and not the 404 of a null'
        future.status == HttpStatus.OK
        future.body() == 'null'
        future.status == value.status
        future.body() == value.body()
    }

    void "a Future[Unit] is awaited and has no body"() {
        when:
        def response = http.exchange(HttpRequest.POST('/async/unit', ''), String)

        then:
        response.status == HttpStatus.OK
        !response.getBody().present
        server.applicationContext.getBean(AsyncController).unitDone()

        when:
        response = http.exchange(HttpRequest.POST('/async/no-content', ''), String)

        then:
        response.status == HttpStatus.NO_CONTENT
    }

    void "a future of a response keeps its status and headers"() {
        when:
        def response = http.exchange('/async/response', String)

        then:
        response.status == HttpStatus.CREATED
        response.header('X-Station') == 'north'
        response.body() == '{"city":"Oslo","degrees":3}'
    }

    void "the exception of a future reaches the error handler of #path as it was thrown"() {
        when:
        http.retrieve("/async/$path")

        then: 'the handler for OutOfStock matched, so it was not wrapped'
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.CONFLICT
        e.response.getBody(String).get() == 'none left'

        where:
        path << ['failed', 'failed-in-map']
    }

    void "filters that return a future are awaited"() {
        when:
        def response = http.exchange('/async/filtered', String)

        then:
        response.body() == 'filtered'
        response.header('X-Seen') == 'yes'
    }

    void "a client returns futures of what was sent"() {
        expect:
        resultOf(client.forecast()) == new Forecast('Oslo', 3)
        resultOf(client.int()) == 42
        resultOf(client.list()).size() == 2
        resultOf(client.list()).head() == new Forecast('Oslo', 3)
        resultOf(client.some()).get() == new Forecast('Oslo', 3)
        resultOf(client.body(new Forecast('Oslo', 3))) == new Forecast('Oslo', 4)
        resultOf(client.response()).status() == HttpStatus.CREATED
        resultOf(client.response()).body() == new Forecast('Oslo', 3)
    }

    void "a unit value at #path is written as no body"() {
        when:
        def response = http.exchange(HttpRequest.POST("/async/$path", ''), String)

        then:
        response.status == status
        response.header('Content-Length') == '0'
        !response.getBody().present

        where:
        path            | status
        'unit'          | HttpStatus.OK
        'any-unit'      | HttpStatus.OK
        'unit-response' | HttpStatus.ACCEPTED
    }

    void "a future of Unit has the unit value and a future of Void has null"() {
        given:
        def ec = server.applicationContext.getBean(ExecutionContext)
        def retried = server.applicationContext.getBean(RetriedFutures)

        expect: 'callbacks that are typed as either take the value'
        resultOf(Futures.onUnit(client.unit(), ec)) == 'unit'
        resultOf(Futures.onVoid(client.void(), ec)) == 'void'
        resultOf(Futures.onUnit(retried.unit(), ec)) == 'unit'
        resultOf(Futures.onVoid(retried.void(), ec)) == 'void'
    }

    void "advice returns the value of a #method future as it was"() {
        given:
        def retried = server.applicationContext.getBean(RetriedFutures)

        expect:
        resultOf(retried."$method"()).is(value)

        where:
        method   | value
        'any'    | BoxedUnit.UNIT
        'unit'   | BoxedUnit.UNIT
        'orNull' | null
    }

    void "a client future fails with the #status response of #method"() {
        when:
        resultOf(client."$method"())

        then:
        def e = thrown(HttpClientResponseException)
        e.status == status

        where:
        method    | status
        'failed'  | HttpStatus.CONFLICT
        'missing' | HttpStatus.NOT_FOUND
    }

    void "the request is in scope in callbacks at #path"() {
        expect:
        http.retrieve("/async/$path") == "/async/$path"

        where:
        path << ['context', 'context-after-client']
    }

    void "a callback has the context it was added in on #name"() {
        expect:
        resultOf(Callbacks.addedAsCompletedAs(target, 'a', 'b')) == 'a'
        resultOf(Callbacks.addedOutsideCompletedAs(target, 'b')) == 'none'
        resultOf(Callbacks.startedAs(target, 'a')) == 'a'

        where:
        name        | target
        'global'    | ExecutionContext.global()
        'parasitic' | ExecutionContext.parasitic$.MODULE$
    }

    void "a task without a context does not take the one of the thread it runs on"() {
        expect:
        Callbacks.executedOutsideRunAs('b') == 'none'
    }

    void "an execution context is wrapped once"() {
        given:
        def once = PropagatedExecutionContext.of(ExecutionContext.global())

        expect:
        PropagatedExecutionContext.of(once).is(once)
    }

    void "the execution context runs on virtual threads and gives way to one of the application"() {
        given:
        def context = server.applicationContext
        def ec = context.getBean(ExecutionContext)

        expect:
        ec instanceof PropagatedExecutionContext
        resultOf(Futures.onVirtualThread(ec))

        when:
        def custom = ApplicationContext.run(['custom.execution-context': 'true'])

        then:
        custom.getBean(ExecutionContext).is(ExecutionContext.global())

        cleanup:
        custom?.close()
    }
}
