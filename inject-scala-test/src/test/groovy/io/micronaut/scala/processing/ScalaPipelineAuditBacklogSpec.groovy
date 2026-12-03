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

import dotty.tools.dotc.Main
import dotty.tools.dotc.core.Contexts
import dotty.tools.io.VirtualDirectory
import io.micronaut.context.ApplicationContext
import io.micronaut.core.annotation.Introspected
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.inject.annotation.AbstractAnnotationMetadataBuilder
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.PropertyElement
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.scala.processing.fixtures.ExternalTagged
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import io.micronaut.scala.processing.test.ScalaPipelineProbeVisitor

import java.nio.file.Files

/**
 * The audit items left open after the first pass, each held against what inject-java or
 * inject-kotlin does with the same shape.
 */
class ScalaPipelineAuditBacklogSpec extends AbstractScalaTypeElementSpec {

    private static final String SOURCE_BOUNDS = '''
package bounds

@io.micronaut.core.annotation.Introspected
class Plain

trait Marker

class Generic:
  def classFirst[T <: Plain & Marker](value: T): Unit = ()
  def traitFirst[T <: Marker & Plain](value: T): Unit = ()
'''

    void 'a property query lists inherited properties unless only the declared ones are asked for'() {
        when:
        def element = buildClassElement('props.Child', '''
package props

class Parent:
  var parentName: String = null

class Child extends Parent:
  var childName: String = null
''')

        then: '''KotlinClassElement answers a PropertyElement query from the whole hierarchy, as
                 ElementQuery's other element types are answered'''
        element.getEnclosedElements(ElementQuery.of(PropertyElement))*.name as Set == ['childName', 'parentName'] as Set
        element.getEnclosedElements(ElementQuery.of(PropertyElement).onlyDeclared())*.name == ['childName']

        and: 'getBeanProperties already did, as JavaClassElement does'
        element.beanProperties*.name as Set == ['childName', 'parentName'] as Set
    }

    void 'a nullable primitive array return type carries its nullability'() {
        when:
        def element = buildClassElement('arrays.Holder', '''
package arrays

class Holder:
  def nums(): Array[Int] | Null = null
  def names(): Array[String] | Null = null
''')
        def methods = element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared()).collectEntries { [(it.name): it] }
        def nullable = 'jakarta.annotation.Nullable'

        then: 'a String[] carried it'
        methods.names.returnType.hasAnnotation(nullable)

        and: 'an int[] is as much a reference, and carries it too'
        methods.nums.isNullable()
        methods.nums.returnType.isArray()
        methods.nums.returnType.isPrimitive()
        methods.nums.returnType.hasAnnotation(nullable)
        methods.nums.genericReturnType.hasAnnotation(nullable)
    }

    /**
     * The compilation ran in this JVM, and core's static registry of annotation types kept the
     * copies the compiler's processing class loader defined. The router looks the annotation of
     * a route up there, gets the compiler's {@code Get} rather than its own, and registers no
     * route for any controller, class or object. An application never compiles in the JVM it
     * runs in, so the registry is cleared of them before the server starts.
     */
    private static void forgetCompilerAnnotationTypes() {
        def support = Class.forName('io.micronaut.inject.annotation.AnnotationMetadataSupport')
        def field = support.getDeclaredField('ANNOTATION_TYPES')
        field.accessible = true
        Map<String, Class<?>> types = (Map<String, Class<?>>) field.get(null)
        types.entrySet().removeIf { it.value.classLoader?.getClass()?.name == 'io.micronaut.scala.processing.visitor.ScalaProcessingClassLoader' }
    }

    private static Map<?, ?> annotationDefaults() {
        def field = AbstractAnnotationMetadataBuilder.getDeclaredField('ANNOTATION_DEFAULTS')
        field.accessible = true
        (Map<?, ?>) field.get(null)
    }
}
