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
package io.micronaut.docs.serde

import io.micronaut.context.ApplicationContext
import io.micronaut.core.convert.ConversionService
import spock.lang.Specification

/**
 * Configuration bound into Scala's own value types through the converters in
 * {@code micronaut-runtime-scala}, end to end: the plugin generates the configuration bean and
 * the property binder asks the conversion service for each declared type.
 */
class ScalaConfigurationBindingSpec extends Specification {

    void "Scala value types bind from configuration"() {
        given:
        def context = ApplicationContext.run([
            'scheduling.priority': 'High',
            'scheduling.timeout' : '10s',
            'scheduling.retries' : ['1', '2'],
            'scheduling.budget'  : '12.50',
            'scheduling.queue'   : ['a', 'b'],
        ])

        when:
        def scheduling = context.getBean(Scheduling)

        then: '''a plain Scala 3 enum is not a java.lang.Enum, so Core's enum converter does not
                 reach it and nothing else did'''
        scheduling.priority() == Priority.valueOf('High')

        and: 'a FiniteDuration is read the way a java.time.Duration is'
        scheduling.timeout() == scala.concurrent.duration.FiniteDuration.apply(10, 'seconds')

        and: '''an Option of a collection: Core's Iterable -> Object took the list as a single value
                and rejected it for having two'''
        scheduling.retries().isDefined()
        scheduling.retries().get() == scala.jdk.javaapi.CollectionConverters.asScala([1, 2]).toList()

        and:
        scheduling.budget() == scala.math.BigDecimal$.MODULE$.apply('12.50')

        and: 'a collection type with no converter of its own is built as itself'
        scheduling.queue() instanceof scala.collection.mutable.ArrayDeque
        scheduling.queue().size() == 2

        cleanup:
        context.close()
    }

    void "a name the enum does not have is a conversion error"() {
        given:
        def context = ApplicationContext.run()

        when:
        def converted = context.getBean(ConversionService).convert('Urgent', Priority)

        then:
        !converted.isPresent()

        cleanup:
        context.close()
    }
}
