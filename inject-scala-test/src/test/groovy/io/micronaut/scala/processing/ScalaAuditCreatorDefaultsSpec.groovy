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
import jakarta.inject.Named

/**
 * A companion object's {@code @Creator} is modelled as completely as any other method, and a
 * parameter's default is reported only where a caller can actually evaluate it.
 *
 * <p>Answers inject-kotlin's companion-creator and default-argument cases in
 * {@code BeanIntrospectionSpec}; Scala's defaults are caller-side accessors rather than Kotlin's
 * synthetic overload, see {@code ScalaParameterDefaultValueProvider}.</p>
 */
class ScalaAuditCreatorDefaultsSpec extends AbstractScalaTypeElementSpec {

    void 'a generic, curried companion creator keeps every parameter and its annotations'() {
        given:
        def element = buildClassElement('probe.Widget', '''
package probe

import io.micronaut.core.annotation.Creator
import jakarta.inject.Named

class Widget private (val name: String, val size: Int)

object Widget:
  @Creator
  def of[T](@Named("n") name: String)(size: Int): Widget = new Widget(name, size)
''')

        when:
        def creator = element.getPrimaryConstructor().get()

        then: 'a PolyType creator once had no parameters at all, and was passed over'
        creator.name == 'of'
        creator.isStatic()
        creator.parameters*.name == ['name', 'size']
        creator.parameters[0].stringValue(Named).get() == 'n'
        creator.returnType.name == 'probe.Widget'
    }

    void 'a companion creator with annotated parameters is used to build the bean'() {
        given:
        def context = buildContext('''
package test

import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.core.annotation.Creator
import jakarta.inject.Named
import jakarta.inject.Singleton

@Factory
class Names:
  @Bean @Named("first") def first(): String = "first"
  @Bean @Named("second") def second(): String = "second"

@Singleton
class Greeter private (val name: String)

object Greeter:
  @Creator
  def create(@Named("second") name: String): Greeter = new Greeter(name)
''', false)

        expect: 'without its @Named the parameter was ambiguous between the two String beans'
        getBean(context, 'test.Greeter').name() == 'second'

        cleanup:
        context?.close()
    }

    void "a companion creator's default is applied through its static forwarder"() {
        given:
        def introspection = buildBeanIntrospection('probe.Target', '''
package probe

import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected

@Introspected
class Target private (val a: String)

object Target:
  @Creator
  def of(a: String = "from-default"): Target = new Target(a)
''')

        expect:
        introspection.instantiate().a() == 'from-default'
    }

    void 'a default in a later parameter list is not called as a zero-argument accessor'() {
        given:
        def introspection = buildBeanIntrospection('probe.Target', '''
package probe

import io.micronaut.core.annotation.Introspected

@Introspected
class Target(val a: String = "a")(val b: String = a + "b")
''')

        when: 'the accessor for b takes a, and calling it with nothing failed with a NoSuchMethodError'
        introspection.instantiate()

        then: 'b has no default a caller can evaluate, so not every argument can be omitted'
        thrown(io.micronaut.core.reflect.exception.InstantiationException)

        and: 'both arguments can still be given'
        introspection.instantiate('x', 'y').b() == 'y'
    }

    void 'a constructor default is not reported when -Xno-forwarders removes its accessor'() {
        given:
        def introspection = buildBeanIntrospection('probe.Target', '''
package probe

import io.micronaut.core.annotation.Introspected

@Introspected
class Target(val a: String = "from-default")
''', ['-Xno-forwarders'])

        when: 'without the forwarder there is no static $lessinit$greater$default$1 to call'
        introspection.instantiate()

        then:
        thrown(io.micronaut.core.reflect.exception.InstantiationException)

        and:
        introspection.instantiate('given').a() == 'given'
    }

    void 'a constructor default is still applied by default'() {
        given:
        def introspection = buildBeanIntrospection('probe.Target', '''
package probe

import io.micronaut.core.annotation.Introspected

@Introspected
class Target(val a: String = "from-default")
''')

        expect:
        introspection.instantiate().a() == 'from-default'
    }
}
