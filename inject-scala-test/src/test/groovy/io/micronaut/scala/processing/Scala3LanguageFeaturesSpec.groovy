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

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Executable
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ast.ClassElement
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec

/**
 * Verifies Scala 3 language features: export forwarders, inline definitions, erased definitions,
 * and multi-branch explicit-null union types.
 */
class Scala3LanguageFeaturesSpec extends AbstractScalaTypeElementSpec {

    void 'models export forwarder methods cleanly and supports executable dispatch'() {
        given:
        String source = '''
package probe

import io.micronaut.context.annotation.Executable
import jakarta.inject.Singleton

class Delegate:
  @Executable
  def hello(name: String): String = s"hello $name"
  val label: String = "delegate-label"

@Singleton
class Facade:
  private val delegate = new Delegate
  export delegate.{hello, label}
'''
        ClassElement facadeElement = buildClassElement('probe.Facade', source)

        when:
        ApplicationContext context = buildContext(source)
        def facadeBean = getBean(context, 'probe.Facade')
        BeanDefinition<?> facadeDef = getBeanDefinition(context, 'probe.Facade')

        then:
        facadeElement.findMethod('hello').isPresent()
        facadeElement.findMethod('label').isPresent()
        facadeDef.findMethod('hello', String).get().invoke(facadeBean, 'Micronaut') == 'hello Micronaut'

        cleanup:
        context?.close()
    }

    void 'omits inline defs and inline vals from bean definitions and introspections'() {
        given:
        String source = '''
package probe

import io.micronaut.context.annotation.Executable
import io.micronaut.core.annotation.Introspected
import jakarta.inject.Singleton

@Singleton
@Introspected
class InlineBean:
  inline val constantTag = "constant"
  inline def inlinedAdd(x: Int): Int = x + 1
  transparent inline def transparentId(x: Int): Any = x
  @Executable
  def realMethod(x: Int): Int = x * 2
  val realProp: String = "real"
'''
        ClassElement element = buildClassElement('probe.InlineBean', source)
        BeanIntrospection<?> introspection = buildBeanIntrospection('probe.InlineBean', source)

        when:
        ApplicationContext context = buildContext(source)
        BeanDefinition<?> definition = getBeanDefinition(context, 'probe.InlineBean')
        def bean = getBean(context, 'probe.InlineBean')

        then:
        !element.findMethod('inlinedAdd').isPresent()
        !element.findMethod('transparentId').isPresent()
        !element.findField('constantTag').isPresent()
        element.findMethod('realMethod').isPresent()
        element.beanProperties*.name == ['realProp']
        introspection.propertyNames.toList() == ['realProp']
        definition.findMethod('realMethod', int).get().invoke(bean, 21) == 42

        cleanup:
        context?.close()
    }

    void 'an inline override of a method that is not inline is retained, and is executable'() {
        given: '''dotty keeps an inline member that overrides one that is not inline, for runtime
                 dispatch, so its @Executable has a method to call'''
        String source = '''
package probe

import io.micronaut.context.annotation.Executable
import jakarta.inject.Singleton

trait Greeter:
  def greet(name: String): String

@Singleton
class InlineGreeter extends Greeter:
  @Executable
  inline override def greet(name: String): String = "hello " + name
'''
        ClassElement element = buildClassElement('probe.InlineGreeter', source)

        when:
        ApplicationContext context = buildContext(source)
        BeanDefinition<?> definition = getBeanDefinition(context, 'probe.InlineGreeter')
        def bean = getBean(context, 'probe.InlineGreeter')

        then:
        element.findMethod('greet').isPresent()
        definition.findMethod('greet', String).get().invoke(bean, 'Scala') == 'hello Scala'

        cleanup:
        context?.close()
    }

    void 'omits erased members and erased parameters from Micronaut models'() {
        given:
        String source = '''
package probe

import scala.language.experimental.erasedDefinitions
import io.micronaut.context.annotation.Executable
import jakarta.inject.Singleton

@Singleton
class TokenService:
  def tag: String = "token"

@Singleton
class ErasedService(erased ctorEvidence: String, val tokenService: TokenService):
  erased val secret: String = "hidden"
  @Executable
  def call(erased evidence: String, value: Int): Int = value + 1
'''
        ClassElement element = buildClassElement('probe.ErasedService', source)

        when:
        ApplicationContext context = buildContext(source)
        BeanDefinition<?> definition = getBeanDefinition(context, 'probe.ErasedService')
        def bean = getBean(context, 'probe.ErasedService')

        then:
        !element.findField('secret').isPresent()
        element.primaryConstructor.get().parameters*.name == ['tokenService']
        element.findMethod('call').get().parameters*.name == ['value']
        element.findMethod('call').get().parameters[0].type.name == 'int'
        definition.findMethod('call', int).get().invoke(bean, 41) == 42
        bean.tokenService().tag() == 'token'

        cleanup:
        context?.close()
    }

    void 'models multi-branch explicit-null union types as nullable with erased non-null types'() {
        given:
        ClassElement element = buildClassElement('probe.UnionHolder', '''
package probe

class UnionHolder:
  def first(x: Null | String | CharSequence): Null | String | CharSequence = x
  def middle(x: String | Null | CharSequence): String | Null | CharSequence = x
  def last(x: String | Int | Null): String | Int | Null = x
  def nonNull(x: String | Int): String | Int = x
''', ['-Yexplicit-nulls'])

        when:
        def first = element.findMethod('first').get()
        def middle = element.findMethod('middle').get()
        def last = element.findMethod('last').get()
        def nonNull = element.findMethod('nonNull').get()

        then:
        first.isNullable()
        first.parameters[0].isNullable()
        first.returnType.name == 'java.lang.CharSequence'
        first.parameters[0].type.name == 'java.lang.CharSequence'

        and:
        middle.isNullable()
        middle.parameters[0].isNullable()
        middle.returnType.name == 'java.lang.CharSequence'

        and:
        last.isNullable()
        last.parameters[0].isNullable()
        last.returnType.name == 'java.lang.Object'

        and:
        !nonNull.isNullable()
        !nonNull.parameters[0].isNullable()
        nonNull.returnType.name == 'java.lang.Object'
    }
}
