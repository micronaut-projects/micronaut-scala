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
import io.micronaut.inject.ast.MethodElement
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import spock.lang.Unroll

/**
 * Whom an annotation which a visitor adds to an inherited member belongs to. Core keys the
 * metadata of a method by the type it is read through, and that of a field and of a parameter by
 * the type declaring it: {@code AbstractAnnotationMetadataBuilder.lookupOrBuildForMethod},
 * {@code lookupOrBuildForField} and {@code lookupOrBuildForParameter}. Micronaut Data relies on
 * it, as it annotates the methods each repository inherits with the queries for its own entity.
 */
class ScalaInheritedMethodAnnotationMutationSpec extends AbstractScalaTypeElementSpec {

    private static final String ADDED = 'jakarta.inject.Inject'

    private static final String SOURCE = '''
package test

import io.micronaut.scala.processing.fixtures.ExternalConfigBase

trait Repo[E]:
  def save(entity: E): E
  def concrete(entity: E): E = entity

class Base:
  var shared: String = null
  def inherited(value: String): String = value

trait Left extends Repo[String]
trait Right extends Repo[Integer]

class LeftClass extends Base
class RightClass extends Base

class LeftExternal extends ExternalConfigBase
class RightExternal extends ExternalConfigBase

class Holder:
  def repo: Repo[String] = null
  def left: Left = null
  def right: Right = null
  def base: Base = null
  def leftClass: LeftClass = null
  def rightClass: RightClass = null
  def external: ExternalConfigBase = null
  def leftExternal: LeftExternal = null
  def rightExternal: RightExternal = null
'''

    @Unroll
    void 'an annotation added to #method through one type is not added to it for the others'() {
        given:
        def holder = buildClassElement('test.Holder', SOURCE)

        when:
        find(type(holder, left), method).annotate(ADDED)

        then: 'it is there whenever the method is read through that type again'
        find(type(holder, left), method).hasAnnotation(ADDED)

        and:
        !find(type(holder, right), method).hasAnnotation(ADDED)
        !find(type(holder, declaring), method).hasAnnotation(ADDED)

        where:
        declaring  | left           | right           | method
        'repo'     | 'left'         | 'right'         | 'save'
        'repo'     | 'left'         | 'right'         | 'concrete'
        'base'     | 'leftClass'    | 'rightClass'    | 'inherited'
        'external' | 'leftExternal' | 'rightExternal' | 'getHost'
    }

    @Unroll
    void 'an annotation added to #method through the declaring type is not added to it for a subtype'() {
        given:
        def holder = buildClassElement('test.Holder', SOURCE)

        when:
        find(type(holder, declaring), method).annotate(ADDED)

        then:
        find(type(holder, declaring), method).hasAnnotation(ADDED)
        !find(type(holder, subtype), method).hasAnnotation(ADDED)

        where:
        declaring  | subtype        | method
        'repo'     | 'left'         | 'save'
        'repo'     | 'left'         | 'concrete'
        'base'     | 'leftClass'    | 'inherited'
        'external' | 'leftExternal' | 'getHost'
    }

    void 'a method given another owning type has the annotations of that type'() {
        given:
        def holder = buildClassElement('test.Holder', SOURCE)
        def left = type(holder, 'left')
        def right = type(holder, 'right')
        find(left, 'save').annotate(ADDED)

        expect:
        !find(left, 'save').withNewOwningType(right).hasAnnotation(ADDED)
        find(right, 'save').withNewOwningType(left).hasAnnotation(ADDED)
        find(left, 'save').withNewOwningType(left).hasAnnotation(ADDED)
    }

    void 'an annotation added to an inherited field or parameter is there through every type'() {
        given:
        def holder = buildClassElement('test.Holder', SOURCE)

        when:
        field(type(holder, 'leftClass')).annotate(ADDED)
        find(type(holder, 'leftClass'), 'inherited').parameters[0].annotate(ADDED)

        then:
        field(type(holder, 'rightClass')).hasAnnotation(ADDED)
        find(type(holder, 'rightClass'), 'inherited').parameters[0].hasAnnotation(ADDED)
    }

    private static ClassElement type(ClassElement holder, String method) {
        find(holder, method).returnType
    }

    private static MethodElement find(ClassElement type, String name) {
        type.getEnclosedElements(ElementQuery.ALL_METHODS).find { it.name == name }
    }

    private static field(ClassElement type) {
        type.getEnclosedElements(ElementQuery.ALL_FIELDS).find { it.name == 'shared' }
    }
}
