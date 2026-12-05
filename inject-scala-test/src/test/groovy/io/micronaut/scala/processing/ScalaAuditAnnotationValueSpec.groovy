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

import io.micronaut.context.annotation.Property
import io.micronaut.core.annotation.AnnotationClassValue
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaAnnotatingVisitor
import io.micronaut.scala.processing.test.ScalaCompiler

import java.util.function.Supplier

/**
 * Annotation values the extractor read wrongly: arrays, class literals of array types, constants
 * behind a type alias, and the defaults and meta-annotations of annotations declared in Scala.
 *
 * <p>Answers inject-java's {@code AnnotationValueSpec}/{@code JavaAnnotationMetadataBuilderSpec}
 * array and class-literal cases, which javac's annotation model gets right by construction.</p>
 */
class ScalaAuditAnnotationValueSpec extends AbstractScalaTypeElementSpec {

    void 'a nested annotation whose own argument is an array stays a nested annotation'() {
        given:
        def element = buildClassElement('probe.Target', '''
package probe

import scala.annotation.StaticAnnotation

class Inner(val values: Array[String]) extends StaticAnnotation
class Outer(val value: Inner) extends StaticAnnotation

@Outer(new Inner(Array("a", "b")))
class Target
''')

        when:
        def value = element.getAnnotation('probe.Outer').getValues().get('value')

        then: 'the array inside Inner is not taken for the value of Outer'
        value instanceof AnnotationValue
        value.annotationName == 'probe.Inner'
        value.stringValues('values') == ['a', 'b'] as String[]
    }

    void 'every element of a primitive array is read, and the array is primitive'() {
        given:
        def element = buildClassElement('probe.Target', '''
package probe

import scala.annotation.StaticAnnotation

class Nums(val value: Array[Int]) extends StaticAnnotation
class One(val value: Array[Int]) extends StaticAnnotation
class Longs(val value: Array[Long]) extends StaticAnnotation
class Flags(val value: Array[Boolean]) extends StaticAnnotation

@Nums(Array(1, 2, 3))
@One(Array(42))
@Longs(Array(7L, 8L))
@Flags(Array(true, false))
class Target
''')

        expect: '''Array(1, 2, 3) resolves to Array.apply(x: Int, xs: Int*), whose first element is an
                   argument of its own beside the sequence of the rest'''
        element.getAnnotation('probe.Nums').getValues().get('value') == [1, 2, 3] as int[]
        element.getAnnotation('probe.One').getValues().get('value') == [42] as int[]
        element.getAnnotation('probe.Longs').getValues().get('value') == [7L, 8L] as long[]
        element.getAnnotation('probe.Flags').getValues().get('value') == [true, false] as boolean[]

        and: 'the accessors core offers for them work'
        element.getAnnotation('probe.Nums').intValues() == [1, 2, 3] as int[]
    }

    void 'an empty array is empty of its own element type, written either way'() {
        given:
        def element = buildClassElement('probe.Target', '''
package probe

import scala.annotation.StaticAnnotation

class Nums(val value: Array[Int]) extends StaticAnnotation
class Names(val value: Array[String]) extends StaticAnnotation

@Nums(Array.empty[Int])
@Names(Array())
class Target
''')

        expect: 'Array.empty[T] is an array value, not an unsupported expression'
        element.getAnnotation('probe.Nums').getValues().get('value') == new int[0]
        element.getAnnotation('probe.Names').getValues().get('value') == new String[0]
    }

    void 'a class literal of an array type is named as Class.getName names it'() {
        given:
        def element = buildClassElement('probe.Target', '''
package probe

import scala.annotation.StaticAnnotation

class Types(val value: Array[Class[?]]) extends StaticAnnotation

@Types(Array(classOf[Array[String]], classOf[Array[Int]], classOf[Array[Array[String]]], classOf[String]))
class Target
''')

        when:
        def values = element.getAnnotation('probe.Types').getValues().get('value')

        then: 'as the Java builder records String[].class -- never the unloadable scala.Array'
        values.every { it instanceof AnnotationClassValue }
        values*.name == ['[Ljava.lang.String;', '[I', '[[Ljava.lang.String;', 'java.lang.String']
    }

    void 'a constant declared through an alias of its literal type is a constant'() {
        when:
        def result = ScalaCompiler.buildAndGetDiagnostics('probe.Target', '''
package probe

import io.micronaut.context.annotation.Property
import jakarta.inject.Singleton

object Consts:
  type Lit = "abc"
  final val X: Lit = "abc"

@Singleton
@Property(name = "x", value = Consts.X)
class Target
''')

        then:
        result.errors().isEmpty()

        when:
        def element = buildClassElement('probe.Target', '''
package probe

import io.micronaut.context.annotation.Property

object Consts:
  type Lit = "abc"
  final val X: Lit = "abc"

@Property(name = "x", value = Consts.X)
class Target
''')

        then:
        element.getAnnotation(Property).stringValue().get() == 'abc'
    }

    void 'the compiler-internal annotations of a Scala annotation type are not its stereotypes'() {
        given:
        def element = buildClassElement('probe.Target', '''
package probe

import scala.annotation.StaticAnnotation

class MarkerAnn extends StaticAnnotation

@MarkerAnn
class Target
''')

        expect: 'dotty puts scala.annotation.internal.SourceFile on every class it compiles'
        element.hasAnnotation('probe.MarkerAnn')
        element.getAnnotationMetadata().getStereotypeAnnotationNames().every { !it.startsWith('scala.annotation.internal.') }
    }

    void 'an annotation declared in the compilation keeps its defaults when a visitor adds it'() {
        given: '''a name no other spec declares: core caches annotation defaults by name
                  (AbstractAnnotationMetadataBuilder.ANNOTATION_DEFAULTS), so a same-named annotation
                  compiled earlier in the JVM could answer instead'''
        def element = ScalaAnnotatingVisitor.withClassAnnotation('probe.VisitorAddedDefaultAnn', {
            buildClassElement('probe.Target', '''
package probe

import jakarta.inject.Singleton
import scala.annotation.StaticAnnotation

class VisitorAddedDefaultAnn(val value: String = "declared-default") extends StaticAnnotation

@Singleton
class Target
''')
        } as Supplier)

        expect: '''the annotation is resolved by name, which used to happen with no defaults at all;
                   an added annotation carries its defaults as defaults, as a classpath one does'''
        element.getAnnotation('probe.VisitorAddedDefaultAnn').getDefaultValues().get('value') == 'declared-default'
        element.getAnnotationMetadata().getDefaultValues('probe.VisitorAddedDefaultAnn').get('value') == 'declared-default'
    }
}
