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

import io.micronaut.context.annotation.Executable
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import jakarta.inject.Named

/**
 * An override inherits the annotations of the declarations it overrides wherever they are
 * declared, as inject-java's {@code InheritedAnnotationMetadataSpec} and
 * {@code InheritedNullableAnnotationSpec} assert of a Java interface and its implementation.
 *
 * <p>The inheritance was once scoped to the override's own source file, so it held only for a
 * trait and an implementation written side by side. What crosses is what core carries from a
 * hierarchy at all: an {@code @Inherited} annotation or a stereotype
 * ({@code AbstractAnnotationMetadataBuilder.addAnnotations}), so a parameter's {@code @Named}
 * stays on the trait, as it stays on a Java interface.</p>
 */
class ScalaAuditOverrideInheritanceSpec extends AbstractScalaTypeElementSpec {

    private static final String API = '''
package probe

import io.micronaut.context.annotation.Executable
import jakarta.inject.Named
import java.lang.annotation.ElementType
import java.lang.annotation.Inherited
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target
import scala.annotation.StaticAnnotation

@Retention(RetentionPolicy.RUNTIME)
@Target(Array(ElementType.PARAMETER))
@Inherited
class Tagged extends StaticAnnotation, java.lang.annotation.Annotation:
  override def annotationType(): Class[? <: java.lang.annotation.Annotation] =
    classOf[Tagged]

trait Api:
  @Executable
  def hello(@Tagged @Named("who") name: String): String
'''

    private static final String IMPL = '''
package probe

import jakarta.inject.Singleton

@Singleton
class Impl extends Api:
  def hello(name: String): String = name
'''

    void 'a trait declared in another file of the compilation'() {
        given:
        def element = buildClassElement([
                ScalaCompiler.SourceFile.scala('probe.Api', API),
                ScalaCompiler.SourceFile.scala('probe.Impl', IMPL)
        ], 'probe.Impl')

        when:
        def method = element.findMethod('hello').get()

        then: 'the method and its parameter inherit what the trait declares'
        method.hasAnnotation(Executable)
        !method.hasDeclaredAnnotation(Executable)
        method.parameters[0].hasAnnotation('probe.Tagged')
        !method.parameters[0].hasDeclaredAnnotation('probe.Tagged')

        and: 'an annotation that is not @Inherited is not, as in Java'
        !method.parameters[0].hasAnnotation(Named)
    }

    void 'a trait read from the classpath'() {
        given:
        def api = precompile(ScalaCompiler.SourceFile.scala('probe.Api', API))
        def element = buildClassElementAgainst([api], 'probe.Impl', IMPL)

        when:
        def method = element.findMethod('hello').get()

        then:
        method.hasAnnotation(Executable)
        method.parameters[0].hasAnnotation('probe.Tagged')

        and: 'an annotation that is not @Inherited is not, as in Java'
        !method.parameters[0].hasAnnotation(Named)
    }

    void 'the inherited method is executable on the bean'() {
        given:
        def api = precompile(ScalaCompiler.SourceFile.scala('probe.Api', API))
        def context = buildContextAgainst([api], IMPL)

        when:
        def definition = getBeanDefinition(context, 'probe.Impl')

        then:
        definition.findMethod('hello', String).isPresent()

        cleanup:
        context?.close()
    }

    void 'overriding a library method with a throws clause still compiles'() {
        when: 'what the same-file restriction was introduced for: java.io.Writer.write declares IOException'
        def result = ScalaCompiler.buildAndGetDiagnostics('probe.Target', '''
package probe

import jakarta.inject.Singleton

@Singleton
class Target extends java.io.Writer:
  override def write(chars: Array[Char], off: Int, len: Int): Unit = ()
  override def flush(): Unit = ()
  override def close(): Unit = ()
  override def toString(): String = "target"
''')

        then:
        result.errors().isEmpty()
    }
}
