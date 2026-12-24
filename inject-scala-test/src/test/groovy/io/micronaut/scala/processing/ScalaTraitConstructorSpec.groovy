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

import io.micronaut.core.beans.exceptions.IntrospectionException
import io.micronaut.core.reflect.exception.InstantiationException
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec

/**
 * A trait compiles to an interface, which has no constructor, as a Java interface has none.
 */
class ScalaTraitConstructorSpec extends AbstractScalaTypeElementSpec {

    void "a trait has no constructor"() {
        given:
        def plain = buildClassElement('shelf.Plain', '''
package shelf

trait Plain:
  def name: String
''')
        def withParameter = buildClassElement('shelf.WithParameter', '''
package shelf

trait WithParameter(val name: String)
''')

        expect:
        plain.interface
        plain.primaryConstructor.empty
        plain.defaultConstructor.empty
        plain.getEnclosedElements(ElementQuery.CONSTRUCTORS).empty

        and: 'the property which a parameter declares is still one'
        withParameter.primaryConstructor.empty
        withParameter.beanProperties*.name == ['name']
    }

    void "a trait of the classpath has no constructor"() {
        given:
        def holder = buildClassElement('shelf.Holder', '''
package shelf

class Holder:
  def ordered: scala.math.Ordering[String] = null
''')

        when:
        def ordering = holder.getEnclosedElement(ElementQuery.ALL_METHODS.named('ordered')).get().returnType

        then:
        ordering.interface
        ordering.primaryConstructor.empty
        ordering.defaultConstructor.empty
    }

    void "the introspection of a trait reads its properties and cannot be instantiated"() {
        given:
        def introspection = buildBeanIntrospection('shelf.Named', '''
package shelf

import io.micronaut.core.annotation.Introspected

@Introspected
trait Named:
  val name: String
''')

        expect:
        introspection.propertyNames as List == ['name']
        !introspection.buildable

        when:
        introspection.instantiate()

        then:
        def e = thrown(Exception)
        e instanceof InstantiationException || e instanceof IntrospectionException
    }
}
