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
import spock.lang.Unroll

/**
 * A {@code var} annotated with {@code @Property} is injected through its field, as a Java field is, also if the class
 * makes its accessors executable, which {@code @MicronautTest} does.
 */
class ScalaPropertyInjectionSpec extends AbstractScalaTypeElementSpec {

    @Unroll
    void "injects the vars of a class annotated with #annotation once each"() {
        given:
        def source = """
package propertyinjection

import io.micronaut.context.annotation.{Executable, Property, Value}
import jakarta.inject.{Inject, Singleton}
import scala.annotation.meta.field

$annotation
class Holder(@Property(name = "foo.bar") var parameter: String):
  @Property(name = "foo.bar") var plain: String = null
  @(Property @field)(name = "foo.bar") var fielded: String = null
  @Property(name = "foo.bar") private var hidden: String = null
  @Inject @Property(name = "foo.bar") var injected: String = null
  @Value("\${foo.bar}") var value: String = null
  def readHidden: String = hidden
"""

        when:
        def definition = buildBeanDefinition('propertyinjection.Holder', source)

        then:
        definition.injectedFields*.name.sort() == ['fielded', 'hidden', 'plain']
        definition.injectedMethods*.name.sort() == ['injected_$eq', 'value_$eq']
        definition.executableMethods*.methodName.sort() == (executable
            ? ['fielded', 'fielded_$eq', 'injected', 'parameter', 'parameter_$eq', 'plain', 'plain_$eq', 'readHidden', 'value']
            : [])

        when:
        def context = buildContext(source, ['foo.bar': 'stuff'])
        def holder = getBean(context, 'propertyinjection.Holder')

        then:
        ['parameter', 'plain', 'fielded', 'readHidden', 'injected', 'value'].every { holder."$it"() == 'stuff' }

        cleanup:
        context?.close()

        where:
        annotation               | executable
        '@Singleton'             | false
        '@Singleton @Executable' | true
    }

    void "a property injected through its field leaves the field out, also with other annotation metadata"() {
        given:
        def element = buildClassElement('propertyinjection.Holder', '''
package propertyinjection

import io.micronaut.context.annotation.Property
import jakarta.inject.Singleton

@Singleton
class Holder:
  @Property(name = "foo.bar") var plain: String = null
  var other: String = null
''')

        when:
        def properties = element.syntheticBeanProperties.collectEntries { [it.name, it] }
        def copies = properties.collectEntries { name, property -> [name, property.withAnnotationMetadata(property.annotationMetadata)] }

        then:
        [properties, copies].every { it.plain.field.empty && it.other.field.present }
        [properties, copies].every { it.plain.readMethod.present && it.plain.writeMethod.present }
    }

    void "injects a var of an advised class"() {
        given:
        def context = buildContext('''
package propertyinjection

import io.micronaut.aop.{Around, InterceptorBean, MethodInterceptor, MethodInvocationContext}
import io.micronaut.context.annotation.Property
import jakarta.inject.Singleton
import java.lang.annotation.{Retention, RetentionPolicy}

@Around
@Retention(RetentionPolicy.RUNTIME)
class Advice extends scala.annotation.StaticAnnotation, java.lang.annotation.Annotation:
  override def annotationType(): Class[? <: java.lang.annotation.Annotation] = classOf[Advice]

@Singleton
@InterceptorBean(Array(classOf[Advice]))
class AdviceInterceptor extends MethodInterceptor[Object, Object]:
  override def intercept(context: MethodInvocationContext[Object, Object]): Object =
    context.proceed() match
      case text: String => "advised " + text
      case other => other

@Singleton
@Advice
class Holder:
  @Property(name = "foo.bar") var plain: String = null
''', ['foo.bar': 'stuff'])

        when:
        def holder = getBean(context, 'propertyinjection.Holder')

        then:
        holder.plain() == 'advised stuff'

        cleanup:
        context.close()
    }
}
