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

import io.micronaut.core.type.Argument
import spock.lang.Specification

class ScalaTypeInformationProviderSpec extends Specification {

    void "an Option is a wrapper of its value"() {
        given:
        def option = Argument.of(scala.Option, Argument.of(String, 'A'))

        expect:
        option.isWrapperType()
        option.wrappedType.type == String

        and: 'other Scala types are not'
        !Argument.of(scala.collection.immutable.List, Argument.of(String, 'A')).isWrapperType()
        !Argument.of(scala.util.Either).isWrapperType()
    }
}
