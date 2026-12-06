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

import io.micronaut.core.annotation.Introspected
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler

/**
 * Element API answers held against {@code inject-java} for the same shapes.
 */
class ScalaPipelineAuditElementSpec extends AbstractScalaTypeElementSpec {

    private Map<String, ClassElement> returnTypes(String body) {
        def element = buildClassElement('test.Types', """
package test

class Types:
$body
""")
        element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())
            .collectEntries { [(it.name): it.genericReturnType] }
    }

    void 'only the iterable Scala collections are container types'() {
        when:
        def types = returnTypes('''
  def list(): List[String] = null
  def seq(): Seq[String] = null
  def set(): Set[String] = null
  def vector(): Vector[String] = null
  def buffer(): scala.collection.mutable.ListBuffer[String] = null
  def map(): Map[String, String] = null
  def mutableMap(): scala.collection.mutable.Map[String, String] = null
  def iterator(): Iterator[String] = null
  def view(): scala.collection.View[String] = null
''')

        then: '''what DefaultArgument.CONTAINER_TYPES is to java.util: the Iterables of elements,
                 a View among them, since it is one and converts like one; not a Map --
                 java.util.Map is not a container -- and not an Iterator, which is not an
                 Iterable at all'''
        types.findAll { it.value.containerType }.keySet() == ['list', 'seq', 'set', 'vector', 'buffer', 'view'] as Set

        and: 'and the same set stands in for java.lang.Iterable'
        types.findAll { it.value.isAssignable(Iterable) }.keySet() == ['list', 'seq', 'set', 'vector', 'buffer', 'view'] as Set
    }

    void 'a parameterised reference to a source class carries the declaration annotations'() {
        when: '''javac reads a ClassElement's metadata from its TypeElement, whatever the
                 type arguments of the reference'''
        def types = returnTypes('''
  def repo(): Repo[String] = null
  def plain(): Plain = null

@io.micronaut.core.annotation.Introspected
class Repo[T]

@io.micronaut.core.annotation.Introspected
class Plain
''')

        then:
        types.plain.hasAnnotation(Introspected)
        types.repo.hasAnnotation(Introspected)
        types.repo.typeArguments.T.name == 'java.lang.String'
    }

    void 'an annotation validation error is reported at the element that carries the annotation'() {
        when: 'Retryable.attempts is constrained by @Digits, which micronaut-validation checks'
        def result = ScalaCompiler.buildAndGetDiagnostics('test.Svc', '''
package test

import io.micronaut.retry.annotation.Retryable

@jakarta.inject.Singleton
class Svc:
  @Retryable(attempts = "many")
  def call(): Unit = ()
''')
        def error = result.errors().find { it.contains('@Retryable.attempts') }

        then: 'reported once, with the position javac would give it'
        error != null
        result.errors().count { it.contains('@Retryable.attempts') } == 1
        error.startsWith('Svc.scala:')
    }
}
