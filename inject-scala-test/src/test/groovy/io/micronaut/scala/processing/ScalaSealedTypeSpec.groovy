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

import io.micronaut.aop.Intercepted
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ProxyRestriction
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import io.micronaut.scala.processing.test.ScalaVisitorContextCaptureVisitor
import spock.lang.Unroll

import java.nio.file.Path

/**
 * What a sealed type reports, and which types refuse a proxy.
 *
 * <p>Answers {@code ProxyRestrictionSpec} of {@code inject-java}. Scala differs from Java in one
 * place: its compiler enforces {@code sealed} itself and does not list the subtypes in the class
 * file, so the JVM accepts a proxy of a sealed Scala type and refuses one of a sealed Java type.</p>
 */
class ScalaSealedTypeSpec extends AbstractScalaTypeElementSpec {

    private static final String MEDIA = '''
package sealedtypes

sealed trait Media:
  def title: String

final case class Book(title: String, pages: Int) extends Media
final case class Film(title: String, minutes: Int) extends Media
case object Silence extends Media:
  def title: String = "4'33"
sealed abstract class Periodical extends Media
final class Paper(val title: String) extends Periodical

object Podcast:
  final case class Episode(title: String) extends Media

trait Open
sealed trait Childless

enum Colour:
  case Red, Green

enum Shape:
  case Circle(radius: Double)
  case Origin

class Holder:
  def media: Media = null
  def all: java.util.List[Media] = null
'''

    private static final List<String> SUBTYPES = [
        'sealedtypes.Book', 'sealedtypes.Film', 'sealedtypes.Silence$', 'sealedtypes.Periodical', 'sealedtypes.Podcast$Episode'
    ]

    @Unroll
    void 'a sealed trait reports its direct subtypes, read from #from'() {
        given:
        ClassElement holder = holder(classpath)
        ClassElement media = holder.findMethod('media').get().returnType

        expect:
        media.isSealed()
        media.permittedSubclasses*.name == SUBTYPES

        and: 'so does a use of the type as a type argument'
        with(holder.findMethod('all').get().returnType.firstTypeArgument.get()) {
            isSealed()
            permittedSubclasses*.name == SUBTYPES
        }

        and: 'each is a subtype whose own subtypes are known: it is final, or sealed itself'
        media.permittedSubclasses.every { it.isAssignable('sealedtypes.Media') }
        media.permittedSubclasses.every { it.isFinal() || it.isSealed() }
        media.permittedSubclasses.find { it.simpleName == 'Periodical' }.permittedSubclasses*.name == ['sealedtypes.Paper']

        and: 'a subtype has its members'
        media.permittedSubclasses.find { it.simpleName == 'Book' }.beanProperties*.name == ['title', 'pages']

        where:
        from             | classpath
        'the source'     | false
        'the classpath'  | true
    }

    @Unroll
    void '#type is sealed: #isSealed, with #permitted'() {
        given:
        ClassElement element = buildClassElement("sealedtypes.$type", MEDIA)

        expect:
        element.isSealed() == isSealed
        element.permittedSubclasses*.name == permitted

        where:
        type        | isSealed | permitted
        'Open'      | false    | []
        'Book'      | false    | []
        'Childless' | true     | []
        // As a Java enum: the constants are values, not subtypes
        'Colour'    | false    | []
        'Shape'     | true     | ['sealedtypes.Shape$Circle']
    }

    void 'a sealed Java interface reports the subtypes it permits'() {
        given:
        ClassElement element = buildClassElement('sealedtypes.Uses', '''
package sealedtypes

class Uses:
  def constant: java.lang.constant.ConstantDesc = null
''').findMethod('constant').get().returnType

        expect:
        element.isSealed()
        element.permittedSubclasses*.name.containsAll(['java.lang.String', 'java.lang.Integer', 'java.lang.constant.ClassDesc'])
        element.proxyRestriction.get() == ProxyRestriction.SEALED
    }

    @Unroll
    void 'the proxy restriction of #description is #restriction'() {
        expect:
        buildClassElement("sealedtypes.$type", source).proxyRestriction.orElse(null) == restriction

        where:
        description               | type      | source                                                                 | restriction
        'a class'                 | 'MyBean'  | 'package sealedtypes; class MyBean'                                    | null
        'a trait'                 | 'MyBean'  | 'package sealedtypes; trait MyBean'                                    | null
        'a final class'           | 'MyBean'  | 'package sealedtypes; final class MyBean'                              | ProxyRestriction.FINAL
        'an enum'                 | 'MyBean'  | 'package sealedtypes; enum MyBean { case A }'                          | ProxyRestriction.ENUM
        'a sealed trait'          | 'MyBean'  | 'package sealedtypes; sealed trait MyBean; class A extends MyBean'     | null
        'a sealed abstract class' | 'MyBean'  | 'package sealedtypes; sealed abstract class MyBean; class A extends MyBean' | null
    }

    void 'an object cannot be proxied, because its class is final'() {
        given:
        ClassElement element = buildClassElement('sealedtypes.Shape', '''
package sealedtypes

sealed trait Shape
case object Point extends Shape
''')

        expect:
        element.permittedSubclasses*.proxyRestriction*.get() == [ProxyRestriction.FINAL]
    }

    void 'an annotated object is listed with its own annotations'() {
        given:
        ClassElement element = buildClassElement('sealedtypes.Shape', '''
package sealedtypes

import io.micronaut.core.annotation.Introspected
import jakarta.inject.Singleton

sealed trait Shape
@Singleton @Introspected case object Point extends Shape
''')

        when:
        ClassElement point = element.permittedSubclasses[0]

        then: 'it is the declared type, not the factory of its bean'
        point.name == 'sealedtypes.Point$'
        point.hasAnnotation('jakarta.inject.Singleton')
        point.hasAnnotation('io.micronaut.core.annotation.Introspected')
        !point.hasAnnotation('io.micronaut.context.annotation.Factory')
        point.final
        point.isAssignable('sealedtypes.Shape')
    }

    @Unroll
    void 'an annotated object from the classpath is a factory and a subtype, whichever is looked up first: #first'() {
        given:
        Path library = precompile(ScalaCompiler.SourceFile.scala('sealedtypes.Shape', '''
package sealedtypes

import jakarta.inject.{Named, Singleton}

sealed trait Shape
@Singleton @Named("point") case object Point extends Shape
'''))
        Map<String, List<Boolean>> annotations = [:]

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            Map<String, Closure<ClassElement>> lookups = [
                factory: { ctx.getClassElement('sealedtypes.Point\$').orElseThrow() },
                subtype: { ctx.getClassElement('sealedtypes.Shape').orElseThrow().permittedSubclasses[0] }
            ]
            (first == 'factory' ? ['factory', 'subtype'] : ['subtype', 'factory']).each { String view ->
                ClassElement element = lookups[view].call()
                annotations[view] = [
                    element.hasAnnotation('io.micronaut.context.annotation.Factory'),
                    element.hasAnnotation('jakarta.inject.Named')
                ]
            }
        }) {
            buildClassElementAgainst([library], 'app.Uses', 'package app; class Uses')
        }

        then:
        annotations == [factory: [true, false], subtype: [false, true]]

        where:
        first << ['factory', 'subtype']
    }

    void 'the subtypes of a read-only type keep annotations to themselves'() {
        given:
        Map<String, List<Boolean>> marked = [:]

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            def readOnly = ctx.elementAnnotationMetadataFactory.readOnly()
            def shared = { ctx.getClassElement('sealedtypes.Media').orElseThrow().permittedSubclasses }
            ctx.getClassElement('sealedtypes.Media', readOnly).orElseThrow().permittedSubclasses.each { ClassElement subtype ->
                subtype.annotate('sealedtypes.Marker')
                marked[subtype.simpleName] = [
                    subtype.hasAnnotation('sealedtypes.Marker'),
                    shared().find { it.name == subtype.name }.hasAnnotation('sealedtypes.Marker')
                ]
            }
        }) {
            buildClassElement('sealedtypes.Holder', MEDIA)
        }

        then: 'an object as well as a class'
        marked.size() == SUBTYPES.size()
        marked.values().every { it == [true, false] }
    }

    void 'an array and a primitive cannot be proxied'() {
        given:
        ClassElement element = buildClassElement('sealedtypes.Uses', '''
package sealedtypes

class Uses:
  def array: Array[Uses] = null
  def ints: Array[Int] = null
  def int: Int = 1
''')

        expect:
        element.findMethod('array').get().returnType.proxyRestriction.get() == ProxyRestriction.ARRAY
        element.findMethod('ints').get().returnType.proxyRestriction.get() == ProxyRestriction.ARRAY
        element.findMethod('int').get().returnType.proxyRestriction.get() == ProxyRestriction.PRIMITIVE
    }

    void 'advice still applies to a sealed Scala class'() {
        given: 'the JVM accepts the proxy, because the class file does not say that the class is sealed'
        def context = buildContext('''
package sealedtypes

import io.micronaut.aop.{Around, InterceptorBean, MethodInterceptor, MethodInvocationContext}
import jakarta.inject.Singleton
import java.lang.annotation.{Retention, RetentionPolicy}
import scala.annotation.StaticAnnotation

@Retention(RetentionPolicy.RUNTIME)
@Around
class Loud extends StaticAnnotation, java.lang.annotation.Annotation:
  override def annotationType(): Class[? <: java.lang.annotation.Annotation] = classOf[Loud]

@Singleton
@InterceptorBean(Array(classOf[Loud]))
class LoudInterceptor extends MethodInterceptor[Object, Object]:
  override def intercept(context: MethodInvocationContext[Object, Object]): Object =
    context.proceed().toString.toUpperCase

@Singleton
@Loud
sealed class Greeter:
  def greet(): String = "hello"
''', [:], true)
        def greeter = getBean(context, 'sealedtypes.Greeter')

        expect:
        greeter instanceof Intercepted
        greeter.greet() == 'HELLO'

        cleanup:
        context?.close()
    }

    private ClassElement holder(boolean classpath) {
        if (!classpath) {
            return buildClassElement('sealedtypes.Holder', MEDIA)
        }
        Path library = precompile(ScalaCompiler.SourceFile.scala('sealedtypes.Media', MEDIA))
        return buildClassElementAgainst([library], 'app.Holder', '''
package app

class Holder:
  def media: sealedtypes.Media = null
  def all: java.util.List[sealedtypes.Media] = null
''')
    }
}
