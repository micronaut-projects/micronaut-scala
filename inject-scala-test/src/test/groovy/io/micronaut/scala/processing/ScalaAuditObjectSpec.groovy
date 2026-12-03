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
import io.micronaut.scala.processing.test.ScalaCompiler
import io.micronaut.scala.processing.test.ScalaDiagnosticVisitor

/**
 * How a Scala {@code object} is modelled beyond {@link ScalaObjectBeanSpec}: which objects have a
 * static instance to be a bean through, which of them are static classes, and what the factory
 * class an object is modelled as keeps of the object's annotations.
 */
class ScalaAuditObjectSpec extends AbstractScalaTypeElementSpec {

    void 'only an object nested in another object is a static class'() {
        given:
        def top = buildClassElement('probe.Top$', '''
package probe

import jakarta.inject.Singleton

@Singleton
object Top
''')
        def nested = buildClassElement('probe.Outer$Nested$', '''
package probe

import jakarta.inject.Singleton

object Outer:
  @Singleton
  object Nested
''')

        expect: 'as javac reports a top-level class and a static nested one'
        !top.isStatic()
        nested.isStatic()
    }

    void 'an object nested in a class is reported, and is not a bean'() {
        when:
        def result = ScalaCompiler.buildAndGetDiagnostics('test.Holder', '''
package test

import jakarta.inject.Singleton

class Holder:
  @Singleton
  object Inner:
    def name = "inner"
''')

        then: 'it has no static MODULE$, so a bean of it failed when the context first created it'
        result.errors().isEmpty()
        result.warnings().any { it.contains('object Inner') && it.contains('no static instance') }

        when:
        def context = buildContext('''
package test

import jakarta.inject.Singleton

class Holder:
  @Singleton
  object Inner:
    def name = "inner"
''', false)

        then:
        context.getAllBeanDefinitions().findAll { it.beanType.name.startsWith('test.') }.isEmpty()

        cleanup:
        context?.close()
    }

    void "a factory object's requirements condition the beans it produces"() {
        given:
        def source = '''
package test

import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires

class Widget(val name: String)

@Factory
@Requires(property = "widgets.enabled")
object WidgetFactory:
  @Bean
  def widget(): Widget = Widget("w")
'''
        def disabled = buildContext(source, false)
        def enabled = buildContext(source, ['widgets.enabled': true], false)

        expect:
        !disabled.containsBean(disabled.classLoader.loadClass('test.Widget'))
        getBean(enabled, 'test.Widget').name() == 'w'

        cleanup:
        disabled?.close()
        enabled?.close()
    }

    void "a diagnostic about an object's instance is placed at the object"() {
        when:
        ScalaCompiler.Diagnostics result = null
        ScalaDiagnosticVisitor.reporting(ScalaDiagnosticVisitor.Severity.WARN, ScalaDiagnosticVisitor.Target.FIELD, 'field is questionable', {
            result = ScalaCompiler.buildAndGetDiagnostics('test.Target', '''
package test

import jakarta.inject.Singleton

@Singleton
object Target
''')
        })

        then: 'the MODULE$ field is the only one, and it has the position of the object it holds'
        result.warnings().find { it.contains('field is questionable') }.startsWith('Target.scala:7:')
    }
}
