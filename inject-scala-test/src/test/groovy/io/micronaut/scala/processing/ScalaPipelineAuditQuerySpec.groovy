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

import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.GenericPlaceholderElement
import io.micronaut.inject.ast.WildcardElement
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import io.micronaut.scala.processing.test.ScalaPipelineProbeVisitor

/**
 * {@code ClassElement} queries held against core's defaults and {@code JavaClassElement}.
 */
class ScalaPipelineAuditQuerySpec extends AbstractScalaTypeElementSpec {

    void 'a nested source class is listed once'() {
        when:
        def element = buildClassElement('query.Outer', '''
package query

class Outer:
  class Inner
''')

        then:
        element.getEnclosedElements(ElementQuery.ALL_INNER_CLASSES)*.name == ['query.Outer$Inner']
    }

    void 'the enclosing type of a classpath inner class is its outer class'() {
        given:
        def library = precompile(ScalaCompiler.SourceFile.scala('lib.Outer', '''
package lib

class Outer:
  class Inner
'''))
        Map<String, Object> found = [:]

        when:
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name == 'app.Anchor') {
                def inner = context.getClassElement('lib.Outer$Inner').get()
                found.inner = inner.inner
                found.enclosing = inner.enclosingType.map { it.name }.orElse(null)
            }
        }, {
            buildClassElementAgainst([library], 'app.Anchor', 'package app\n\nclass Anchor\n')
        })

        then: 'javac answers with the enclosing TypeElement wherever the inner class came from'
        found.inner == true
        found.enclosing == 'lib.Outer'
    }

    void 'a parameterised reference to a nested class has the canonical name of its declaration'() {
        when:
        def element = buildClassElement('query.Holder', '''
package query

class Outer:
  class Box[T]
  def box(): Outer.this.Box[String] = null

class Holder:
  def outer(): Outer = null
''')
        def outer = element.getEnclosedElement(ElementQuery.ALL_METHODS.named('outer')).get().returnType
        def reference = outer.getEnclosedElement(ElementQuery.ALL_METHODS.named('box')).get().genericReturnType
        def declaration = outer.getEnclosedElements(ElementQuery.ALL_INNER_CLASSES).find { it.name == 'query.Outer$Box' }

        then:
        declaration.canonicalName == 'query.Outer.Box'
        reference.name == 'query.Outer$Box'
        reference.canonicalName == 'query.Outer.Box'
    }

    void 'a static creator is the primary constructor of a type that declares no constructor'() {
        when: 'ClassElement.getPrimaryConstructor asks for a static @Creator before anything else'
        def element = buildClassElement('query.Shape', '''
package query

import io.micronaut.core.annotation.Creator

trait Shape:
  def name: String

object Shape:
  @Creator
  def of(name: String): Shape = new Square(name)

class Square(val name: String) extends Shape
''')

        then:
        element.primaryConstructor.isPresent()
        element.primaryConstructor.get().name == 'of'
        element.primaryConstructor.get().static
    }

    void 'an accessible constructor is preferred to a private primary constructor'() {
        when: 'core only considers accessible constructors'
        def element = buildClassElement('query.Guarded', '''
package query

class Guarded private (val value: String):
  def this() = this("default")
''')

        then:
        element.primaryConstructor.get().parameters.length == 0
    }

    void 'an inherited field is owned by the type it is read through'() {
        when:
        def element = buildClassElement('query.Child', '''
package query

class Parent:
  var parentField: String = null

class Child extends Parent:
  var childField: String = null
''')
        def fields = element.getEnclosedElements(ElementQuery.ALL_FIELDS).collectEntries { [(it.name): it] }

        then: 'JavaClassElement creates every member it lists with itself as the owning type'
        fields.parentField.declaringType.name == 'query.Parent'
        fields.parentField.owningType.name == 'query.Child'
        fields.childField.owningType.name == 'query.Child'
    }

    void 'only injected members are listed by an onlyInjected query'() {
        when:
        def element = buildClassElement('query.Injected', '''
package query

import jakarta.inject.Inject
import jakarta.annotation.PostConstruct

class Injected:
  @Inject
  def setService(value: String): Unit = ()

  @PostConstruct
  def init(): Unit = ()

  def plain(): Unit = ()
''')

        then:
        element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared().onlyInjected())*.name as Set == ['setService', 'init'] as Set
    }

    void 'an annotation in a code example does not end the description'() {
        when:
        def element = buildClassElement('query.Documented', '''
package query

/** Registers a bean.
  *
  * {{{
  * @Singleton
  * class Example
  * }}}
  *
  * Then inject it.
  *
  * @param name not a parameter here
  */
class Documented
''')
        def description = element.getDocumentation(true).get()

        then: 'Scaladoc reads a line inside {{{ }}} as code, not as a block tag'
        description.contains('@Singleton')
        description.contains('Then inject it.')
        !description.contains('not a parameter here')
    }

    void 'a wildcard or a placeholder given type arguments stays a wildcard or a placeholder'() {
        when:
        def element = buildClassElement('query.Generic', '''
package query

class Lst[E]

class Generic[T]:
  def wild(): Lst[?] = null
  def held(): Lst[T] = null
''')
        def methods = element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared()).collectEntries { [(it.name): it] }
        ClassElement wildcard = methods.wild.genericReturnType.typeArguments.E
        ClassElement placeholder = methods.held.genericReturnType.typeArguments.E
        ClassElement string = ClassElement.of(String)

        then:
        wildcard instanceof WildcardElement
        placeholder instanceof GenericPlaceholderElement

        and: 'JavaWildcardElement and JavaGenericPlaceholderElement copy themselves as their own kind'
        wildcard.withTypeArguments([X: string]) instanceof WildcardElement
        placeholder.withTypeArguments([X: string]) instanceof GenericPlaceholderElement
    }
}
