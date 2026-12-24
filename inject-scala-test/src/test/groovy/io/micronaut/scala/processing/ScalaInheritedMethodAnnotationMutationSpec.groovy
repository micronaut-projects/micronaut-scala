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
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaVisitorContextCaptureVisitor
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

    void 'the parameters of a method given another owning type belong to that method'() {
        given:
        def holder = buildClassElement('test.Holder', SOURCE)
        def right = type(holder, 'right')
        def save = find(type(holder, 'left'), 'save')
        save.annotate(ADDED)
        save.parameters[0].annotate(ADDED)

        when:
        def moved = save.withNewOwningType(right)

        then: 'a visitor reading the method through its parameter gets the one of the new owner'
        moved.parameters[0].methodElement.is(moved)
        moved.parameters[0].methodElement.owningType.name == 'test.Right'
        !moved.parameters[0].methodElement.hasAnnotation(ADDED)

        and: 'what was added to the parameter itself is still shared'
        moved.parameters[0].hasAnnotation(ADDED)
    }

    void 'a method copied for the same owning type shares the annotations of its parameters both ways'() {
        given:
        def save = find(type(buildClassElement('test.Holder', SOURCE), 'left'), 'save')
        def copy = save.withNewOwningType(save.owningType)

        when: 'the copy is changed, and then the original'
        copy.parameters[0].annotate(ADDED)
        save.parameters[0].annotate('test.AddedLater')

        then:
        save.parameters[0].hasAnnotation(ADDED)
        copy.parameters[0].hasAnnotation('test.AddedLater')
        copy.parameters[0].methodElement.is(copy)
        save.parameters[0].methodElement.is(save)
    }

    void 'a method given a read-only owning type, or read through one, keeps its annotations to itself'() {
        given:
        Map<String, Boolean> kept = [:]
        Map<String, Boolean> shared = [:]
        Map<String, Boolean> ownParameters = [:]

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            def readOnly = ctx.elementAnnotationMetadataFactory.readOnly()
            def lookup = { String name -> find(ctx.getClassElement(name).orElseThrow(), 'save') }
            def write = { String key, MethodElement method, String owner ->
                ownParameters[key] = method.parameters[0].methodElement.is(method)
                method.annotate(ADDED)
                method.parameters[0].annotate(ADDED)
                kept[key] = method.hasAnnotation(ADDED) && method.parameters[0].hasAnnotation(ADDED)
                shared[key] = lookup(owner).hasAnnotation(ADDED) || lookup(owner).parameters[0].hasAnnotation(ADDED)
            }
            def readOnlyLeft = ctx.getClassElement('test.Left', readOnly).orElseThrow()
            write('same type', lookup('test.Left').withNewOwningType(readOnlyLeft), 'test.Left')
            write('other type', lookup('test.Right').withNewOwningType(readOnlyLeft), 'test.Left')
            write('from a read-only type', find(readOnlyLeft, 'save')
                .withNewOwningType(ctx.getClassElement('test.Right').orElseThrow()), 'test.Right')
        }) {
            buildClassElement('test.Holder', SOURCE)
        }

        then:
        kept == ['same type': true, 'other type': true, 'from a read-only type': true]
        shared == ['same type': false, 'other type': false, 'from a read-only type': false]
        ownParameters == ['same type': true, 'other type': true, 'from a read-only type': true]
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
