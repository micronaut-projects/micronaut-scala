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
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import spock.lang.Timeout

import java.util.concurrent.TimeUnit

/**
 * Substituting a parameterised type's arguments into its members when an argument is itself
 * an array. {@code JavaClassElement} resolves {@code Box<String[]>.first()} to
 * {@code String[]} and {@code Box<String[]>.all()} -- declared {@code T[]} -- to
 * {@code String[][]}: the dimensions of the use site and of the declaration add up.
 */
class ScalaPipelineAuditSubstitutionSpec extends AbstractScalaTypeElementSpec {

    private ClassElement boxMemberType(String member) {
        def holder = buildClassElement('test.Holder', '''
package test

class Box[T](val value: T, val items: Array[T]):
  def first(): T = value
  def all(): Array[T] = items

class Holder:
  def box(): Box[Array[String]] = null
''')
        def box = holder.getEnclosedElement(ElementQuery.ALL_METHODS.named('box')).get().getGenericReturnType()
        box.getEnclosedElement(ElementQuery.ALL_METHODS.named(member)).get().getGenericReturnType()
    }

    void 'a type variable substituted by an array keeps the array'() {
        when:
        def type = boxMemberType('first')

        then:
        type.name == 'java.lang.String'
        type.array
        type.arrayDimensions == 1
    }

    void 'an array of a type variable substituted by an array adds the dimensions'() {
        when:
        def type = boxMemberType('all')

        then:
        type.name == 'java.lang.String'
        type.arrayDimensions == 2
    }

    @Timeout(value = 120, unit = TimeUnit.SECONDS)
    void 'a self-bounded method type variable of a parameterised type substitutes without recursing forever'() {
        when:
        def holder = buildClassElement('test.Holder', '''
package test

abstract class Node[T <: Node[T]]

class Repo[E]:
  def save[S <: Node[S]](entity: S, owner: E): S = entity

class Holder:
  def repo(): Repo[String] = null
''')
        def repo = holder.getEnclosedElement(ElementQuery.ALL_METHODS.named('repo')).get().getGenericReturnType()
        def save = repo.getEnclosedElement(ElementQuery.ALL_METHODS.named('save')).get()

        then:
        save.parameters[1].genericType.name == 'java.lang.String'
        save.genericReturnType.name == 'test.Node'
    }
}
