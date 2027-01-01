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

import io.micronaut.context.ApplicationContext
import io.micronaut.core.type.Argument
import io.micronaut.docs.async.Forecast
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * The guide's examples of functional routes, against a running server.
 */
class FunctionalRoutesSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'FunctionalRoutesSpec'])

    @Shared
    @AutoCleanup
    HttpClient httpClient = server.applicationContext.createBean(HttpClient, server.URL)

    BlockingHttpClient getHttp() {
        httpClient.toBlocking()
    }

    void "GET #path answers with a forecast"() {
        expect:
        http.retrieve(path, Forecast) == new Forecast('Oslo', degrees)

        where:
        path                   || degrees
        '/almanac/Oslo'        || 6
        '/future/almanac/Oslo' || 21
        '/cats/almanac/Oslo'   || 21
        '/zio/almanac/Oslo'    || 6
    }

    void "POST #path answers with the forecast it received"() {
        given:
        def forecast = new Forecast('Oslo', 12)

        expect:
        http.retrieve(HttpRequest.POST(path, forecast), Forecast) == forecast

        where:
        path << ['/almanac', '/cats/almanac']
    }

    void "the error of #request.path sets the status #status"() {
        when:
        http.exchange(request, Argument.STRING, Argument.STRING)

        then:
        def e = thrown(HttpClientResponseException)
        e.status == status
        e.response.getBody(String).get() == body

        where:
        request                                                      || status                 | body
        HttpRequest.GET('/almanac/Paris')                            || HttpStatus.NOT_FOUND   | 'Unknown city: Paris'
        HttpRequest.GET('/zio/almanac/Paris')                        || HttpStatus.NOT_FOUND   | 'Unknown city: Paris'
        HttpRequest.POST('/almanac', new Forecast('Oslo', 100))      || HttpStatus.BAD_REQUEST | 'Out of range: 100'
        HttpRequest.POST('/cats/almanac', new Forecast('Oslo', 100)) || HttpStatus.BAD_REQUEST | 'Out of range: 100'
        HttpRequest.POST('/almanac', new Forecast('Oslo', Integer.MIN_VALUE)) || HttpStatus.BAD_REQUEST | "Out of range: $Integer.MIN_VALUE"
    }

    void "an exception in a #library effect is handled as that of a controller"() {
        when:
        http.exchange(HttpRequest.GET("/failing/$library"), Argument.STRING, Argument.STRING)

        then: 'by the global error handler'
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.CONFLICT
        e.response.getBody(String).get() == "Handled: $library"

        where:
        library << ['cats', 'zio']
    }

    void "a ZIO route has to handle the errors of its effect to compile"() {
        expect:
        !RouteTypes.unhandledErrorCompiles()
        RouteTypes.handledErrorCompiles()
    }
}
