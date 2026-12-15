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

import io.micronaut.core.beans.BeanIntrospector
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.PropertyElement
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import io.micronaut.scala.processing.test.ScalaVisitorContextCaptureVisitor

import java.nio.file.Path
import java.util.function.Consumer

/**
 * What the lookup caches of the plugin must not change: a cached answer is not shared with the
 * next caller to change, and a lookup that stops at its first match does not read annotations
 * it never needed, which may not be readable at all.
 *
 * <p>Java's answers: {@code JavaClassElement.getBeanProperties()} builds a new list for every
 * call, and javac never reads the annotations of a member it does not ask about.</p>
 */
class ScalaLookupIsolationSpec extends AbstractScalaTypeElementSpec {

    void "a visitor changing the bean properties of a record does not change them for the next"() {
        given:
        ClassElement uses = buildClassElement('isolation.Uses', '''
package isolation

import io.micronaut.scala.processing.fixtures.ExternalPoint

class Uses:
  def point: ExternalPoint = null
''')
        ClassElement point = uses.getEnclosedElements(ElementQuery.ALL_METHODS.named('point'))[0].returnType

        when: 'the first caller removes what it was handed'
        List<PropertyElement> first = point.beanProperties
        int count = first.size()
        first.clear()

        then: 'the next caller gets the record components all the same'
        count == 2
        point.beanProperties*.name.sort() == ['label', 'x']
    }

    void "every caller may change the bean properties of an ordinary class, the first as well"() {
        given: 'a class compiled earlier, so that no visitor has asked for its properties yet'
        Path library = precompile(ScalaCompiler.SourceFile.scala('isolib.Bean', '''
package isolib

class Bean:
  var name: String = ""
  var size: Int = 0
'''))
        ClassElement uses = buildClassElementAgainst([library], 'isolation.UsesBean', '''
package isolation

class UsesBean:
  def bean: isolib.Bean = null
''')
        ClassElement bean = uses.getEnclosedElements(ElementQuery.ALL_METHODS.named('bean'))[0].returnType

        when: 'the first caller, which resolved the properties, removes them'
        bean.beanProperties.clear()

        and: 'a later caller, answered from the cache, does the same'
        List<PropertyElement> second = bean.beanProperties
        List<String> names = second*.name.sort()
        second.clear()

        then:
        noExceptionThrown()
        names == ['name', 'size']
        bean.beanProperties*.name.sort() == ['name', 'size']
    }

    void "a companion method that is no creator is not read for its annotations"() {
        given: '''a library whose companion method carries an annotation the plugin cannot model --
                 a plain val is not a constant in Scala 3 -- and shares its name with the class's'''
        def library = ScalaCompiler.compileToDirectory([ScalaCompiler.SourceFile.scala('xunread.Widget', '''
package xunread

object Limits:
  val order: Int = 3

class Ranked(order: Int) extends scala.annotation.StaticAnnotation

class Widget(val name: String):
  def of(suffix: String): Widget = Widget(name + suffix)

object Widget:
  @Ranked(Limits.order)
  def of(name: String): Widget = Widget(name)
''')], [])

        when: 'another compilation introspects its class'
        def loader = ScalaCompiler.compile([ScalaCompiler.SourceFile.scala('xunreadapp.Holder', '''
package xunreadapp

@io.micronaut.core.annotation.Introspected(classes = Array(classOf[xunread.Widget]))
class Holder
''')], [], [library], { ClassElement element -> } as Consumer<ClassElement>).classLoader()
        def introspection = BeanIntrospector.forClassLoader(loader).getIntrospection(loader.loadClass('xunread.Widget'))

        then: 'the companion method is no creator, so the constructor is used and nothing failed'
        introspection.instantiate('w').name() == 'w'
    }

    void "a supertype looked up again sees what a visitor has since added to its declaration"() {
        given: 'a classpath superclass and trait, compiled earlier'
        Path library = precompile(ScalaCompiler.SourceFile.scala('suplib.Base', '''
package suplib

class Base
trait Api
'''))
        Map<String, Boolean> seen = [:]

        when: 'a visitor reads the supertypes, annotates their declarations, and reads them again'
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            if (seen) {
                return
            }
            ClassElement child = ctx.getClassElement('supapp.Child').orElseThrow()
            seen.superBefore = child.superType.orElseThrow().hasAnnotation('supapp.Marker')
            seen.interfaceBefore = child.interfaces.first().hasAnnotation('supapp.Marker')
            ctx.getClassElement('suplib.Base').orElseThrow().annotate('supapp.Marker')
            ctx.getClassElement('suplib.Api').orElseThrow().annotate('supapp.Marker')
            seen.superAfter = child.superType.orElseThrow().hasAnnotation('supapp.Marker')
            seen.interfaceAfter = child.interfaces.first().hasAnnotation('supapp.Marker')
        }) {
            ScalaCompiler.compile([ScalaCompiler.SourceFile.scala('supapp.Child', '''
package supapp

class Child extends suplib.Base with suplib.Api
''')], [], [library], { ClassElement element -> } as Consumer<ClassElement>)
        }

        then:
        seen == [superBefore: false, interfaceBefore: false, superAfter: true, interfaceAfter: true]
    }
}
