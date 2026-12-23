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
package io.micronaut.scala.processing

import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec

/**
 * An annotation member that is not supplied has no value of its own, only the declared default,
 * so an alias cannot copy that default over the member that is supplied.
 */
class ScalaOmittedAnnotationMemberSpec extends AbstractScalaTypeElementSpec {

    void "the default of an omitted member does not replace its alias in #use"() {
        when:
        def element = buildClassElement('omitted.Bean', """
package omitted

import io.micronaut.context.annotation.AliasFor
import scala.annotation.StaticAnnotation

class Name(
  @AliasFor(member = "name") val value: String = "",
  @AliasFor(member = "value") val name: String = ""
) extends StaticAnnotation

$use
class Bean
""")

        then:
        element.stringValue('omitted.Name').get() == 'Bob'
        element.stringValue('omitted.Name', 'name').get() == 'Bob'

        where:
        use << ['@Name(name = "Bob")', '@Name("Bob")', '@Name(value = "Bob")']
    }

    void "the default of an omitted member is a default and not a value"() {
        when:
        def element = buildClassElement('omitted.Bean', '''
package omitted

import scala.annotation.StaticAnnotation

class Limits(val min: Int = 3, val max: Int = 7) extends StaticAnnotation

@Limits(max = 9)
class Bean
''')
        def limits = element.getAnnotation('omitted.Limits')

        then:
        limits.values == [max: 9]
        limits.defaultValues.get('min') == 3
    }
}
