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
package io.micronaut.scala.convert

import io.micronaut.core.async.publisher.Publishers
import io.micronaut.core.convert.ConversionContext
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.convert.DefaultMutableConversionService
import io.micronaut.core.type.Argument
import io.micronaut.inject.annotation.MutableAnnotationMetadata
import io.micronaut.scala.annotation.ScalaUnit
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import scala.concurrent.Future
import scala.concurrent.Future$
import scala.concurrent.Promise
import scala.concurrent.Promise$
import scala.runtime.BoxedUnit
import spock.lang.Specification

class ScalaFutureConvertersSpec extends Specification {

    /** The type argument of a Future[Unit], as the compiler plugin writes it. */
    static final Argument<Void> UNIT = Argument.of(Void,
        new MutableAnnotationMetadata().tap { addDeclaredAnnotation(ScalaUnit.name, [:]) }, new Argument[0])

    ConversionService conversionService = ConversionService.SHARED

    void "a Future is a reactive type with a single result"() {
        given:
        def argument = Argument.of(Future, String)

        expect:
        argument.reactive
        Publishers.isSingle(Future)
        Publishers.isSingle(Promise$.MODULE$.apply().future().getClass())
    }

    void "a Future is registered once however many conversion services there are"() {
        when:
        3.times { new DefaultMutableConversionService() }

        then:
        Publishers.knownReactiveTypes.count { it == Future } == 1
        Publishers.knownSingleTypes.count { it == Future } == 1
    }

    void "the value of a Future is published when it completes"() {
        given:
        Promise<Object> promise = Promise$.MODULE$.apply()
        def received = subscribe(conversionService.convert(promise.future(), Publisher).get())

        expect:
        received.events == []

        when:
        promise.success(value)

        then:
        received.events == events

        where:
        value          | events
        'done'         | ['done', 'complete']
        null           | ['complete']
        BoxedUnit.UNIT | [BoxedUnit.UNIT, 'complete']
    }

    void "a subscriber that cancels does not take the value of a Future from another"() {
        given:
        Promise<Object> promise = Promise$.MODULE$.apply()
        def publisher = conversionService.convert(promise.future(), Publisher).get()
        def cancelling = subscribe(publisher)
        def waiting = subscribe(publisher)

        when:
        cancelling.subscription.cancel()
        promise.success('done')

        then:
        waiting.events == ['done', 'complete']
        promise.future().value().get().get() == 'done'
    }

    void "the exception of a Future is published as it is"() {
        given:
        def failure = new IOException('gone')

        expect:
        subscribe(conversionService.convert(Future$.MODULE$.failed(failure), Publisher).get()).events == [failure]
    }

    void "a Future has the value of a publisher once that has completed"() {
        given:
        def source = new Source()

        when:
        Future<?> future = conversionService.convert(source, Future).get()

        then: 'it is subscribed to at once'
        source.requested > 0
        !future.completed

        when:
        source.subscriber.onNext('value')

        then:
        !future.completed

        when:
        source.subscriber.onComplete()

        then:
        future.value().get().get() == 'value'
        !source.cancelled
    }

    void "a Future fails with an error that follows the value"() {
        given:
        def source = new Source()
        def failure = new IOException('commit failed')
        Future<?> future = conversionService.convert(source, Future).get()

        when:
        source.subscriber.onNext('value')
        source.subscriber.onError(failure)

        then:
        future.value().get().failed().get().is(failure)
    }

    void "a Future has the first value of a publisher of several, which is then cancelled"() {
        given:
        def source = new Source()
        Future<?> future = conversionService.convert(source, Future).get()

        expect: 'the second value is requested, or a publisher would not emit it'
        source.requested >= 2

        when:
        source.subscriber.onNext('first')
        source.subscriber.onNext('second')

        then:
        future.value().get().get() == 'first'
        source.cancelled

        when: 'the publisher had already emitted more when it was cancelled'
        source.subscriber.onNext('third')
        source.subscriber.onError(new IOException('late'))

        then:
        noExceptionThrown()
        future.value().get().get() == 'first'
    }

    void "a Future of a publisher without a value has #expected for #type.type.simpleName"() {
        given:
        def source = new Source()

        when:
        Future<?> future = conversionService.convert(source, ConversionContext.of(Argument.of(Future, type))).get()
        source.subscriber.onComplete()

        then:
        future.value().get().get().is(expected)

        where:
        type                   | expected
        Argument.STRING        | null
        Argument.of(Void)      | null
        UNIT                   | BoxedUnit.UNIT
        Argument.of(BoxedUnit) | BoxedUnit.UNIT
    }

    void "a Future fails with the error of the publisher"() {
        given:
        def source = new Source()
        def failure = new IOException('gone')

        when:
        Future<?> future = conversionService.convert(source, Future).get()
        source.subscriber.onError(failure)

        then:
        future.value().get().failed().get().is(failure)
    }

    void "a publisher is not subscribed to for a subtype of Future that cannot be produced"() {
        given:
        def source = new Source()

        expect:
        !conversionService.convert(source, ScalaCollectionConverterRegistrarSpec.CustomFuture).present
        source.subscriber == null
    }

    void "a Future does not convert to a subtype of Publisher that cannot be produced"() {
        expect:
        !conversionService.convert(Future$.MODULE$.successful('done'), Source).present
    }

    void "the other converters work without Core's reactive module"() {
        given: 'the classpath of these tests without the module, which is optional'
        def urls = System.getProperty('java.class.path').split(File.pathSeparator)
            .findAll { !it.contains('core-reactive') && !it.contains('reactive-streams') }
            .collect { new File(it).toURI().toURL() } as URL[]
        def loader = new URLClassLoader(urls, ClassLoader.platformClassLoader)

        when:
        loader.loadClass('io.micronaut.core.async.publisher.Publishers')

        then:
        thrown(ClassNotFoundException)

        when:
        def shared = loader.loadClass('io.micronaut.core.convert.ConversionService').getField('SHARED').get(null)
        def future = loader.loadClass('java.util.concurrent.CompletableFuture').getMethod('completedFuture', Object).invoke(null, 'x')
        def converted = shared.convert(future, loader.loadClass('scala.concurrent.Future'))

        then:
        converted.get().value().get().get() == 'x'

        cleanup:
        loader.close()
    }

    private static Received subscribe(Publisher<?> publisher) {
        def received = new Received()
        publisher.subscribe(received)
        received
    }

    static class Received implements Subscriber<Object> {
        final List<Object> events = []
        Subscription subscription

        @Override
        void onSubscribe(Subscription subscription) {
            this.subscription = subscription
            subscription.request(Long.MAX_VALUE)
        }

        @Override
        void onNext(Object value) {
            events << value
        }

        @Override
        void onError(Throwable error) {
            events << error
        }

        @Override
        void onComplete() {
            events << 'complete'
        }
    }

    static class Source implements Publisher<Object>, Subscription {
        Subscriber<? super Object> subscriber
        long requested
        boolean cancelled

        @Override
        void subscribe(Subscriber<? super Object> subscriber) {
            this.subscriber = subscriber
            subscriber.onSubscribe(this)
        }

        @Override
        void request(long n) {
            requested += n
        }

        @Override
        void cancel() {
            cancelled = true
        }
    }
}
