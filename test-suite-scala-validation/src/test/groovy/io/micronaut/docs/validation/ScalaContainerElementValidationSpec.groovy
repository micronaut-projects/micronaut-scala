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
package io.micronaut.docs.validation

import io.micronaut.context.ApplicationContext
import io.micronaut.validation.validator.Validator
import jakarta.validation.ConstraintViolationException
import scala.Option
import scala.Tuple2
import scala.jdk.javaapi.CollectionConverters
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

class ScalaContainerElementValidationSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run()

    void "constraints apply to the elements of Option, List, Set and Map"() {
        expect:
        violations(new Playlist(owner, list(tracks.collect { new Track(it) }), set(tags), map(ratings))) == paths as Set

        where:
        owner           | tracks    | tags  | ratings         || paths
        Option.apply('a') | ['b']   | ['c'] | [d: 1]          || []
        Option.empty()  | []        | []    | [:]             || []
        Option.apply('')  | ['b']   | ['c'] | [d: 1]          || ['owner']
        Option.empty()  | ['b', ''] | []    | [:]             || ['tracks[1].title']
        Option.empty()  | []        | ['']  | [:]             || ['tags[]<iterable element>']
        Option.empty()  | []        | []    | [d: 0]          || ['ratings[d]<map value>']
        Option.empty()  | []        | []    | ['': 1]         || ['ratings[]<map key>']
    }

    void "constraints apply to other collections, numbers and nested containers"() {
        given:
        def buffer = new scala.collection.mutable.ArrayBuffer<String>()
        buffer.addOne('')

        expect:
        violations(new Containers(Option.empty(), list(['a', '']).toVector(), buffer, list([1, 0]), map([k: list(['a', ''])]))) == [
            'required',
            'vector[1]<list element>',
            'buffer[0]<list element>',
            'numbers[1]<list element>',
            'nested[k][1]<list element>'
        ] as Set
    }

    void "constraints apply to the elements of properties declared in the body or inherited"() {
        expect:
        violations(new Body()) == [
            'tags[0]<list element>',
            'lines',
            'numbers[0]<list element>',
            'names[0]<list element>',
            'owners[1]<list element>'
        ] as Set
    }

    void "the constraints of a type variable and of the type it is bound to both apply"() {
        expect:
        violations(new ShortCodes()) == ['codes[0]<list element>', 'codes[2]<list element>'] as Set
    }

    void "constraints apply to the elements of method parameters"() {
        given:
        def service = context.getBean(PlaylistService)

        when:
        service.add(list(['a', '']), Option.apply(''))

        then:
        def e = thrown(ConstraintViolationException)
        e.constraintViolations*.propertyPath*.toString() as Set == ['add.titles[1]<list element>', 'add.owner'] as Set

        expect:
        service.add(list(['a']), Option.empty()) == 1
    }

    void "an extractor the application declares is used instead"() {
        given:
        def ownContext = ApplicationContext.run('own.extractor': true)

        when:
        def violations = ownContext.getBean(Validator).validate(new Playlist(Option.apply(''), list([]), set(['']), map([:])))

        then: 'for the type it is declared for, and the others are still there'
        violations*.propertyPath*.toString() as Set == ['owner<own>', 'tags[]<iterable element>'] as Set

        cleanup:
        ownContext.close()
    }

    private Set<String> violations(Object bean) {
        context.getBean(Validator).validate(bean)*.propertyPath*.toString() as Set
    }

    private static list(List<?> values) {
        CollectionConverters.asScala(values).toList()
    }

    private static set(List<?> values) {
        list(values).toSet()
    }

    private static map(Map<?, ?> values) {
        list(values.collect { k, v -> new Tuple2(k, v) }).toMap(scala.$less$colon$less$.MODULE$.refl())
    }
}
