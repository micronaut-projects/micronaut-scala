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

import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.inject.ValidatedBeanDefinition
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaVisitorContextCaptureVisitor
import jakarta.validation.ConstraintViolationException

/**
 * P1 parity, ported from {@code inject-java}'s {@code ValidatedConfigurationSpec},
 * {@code ValidatedNonBeanSpec} and {@code ValidatedParseSpec}.
 *
 * <p>A constraint on a member makes the definition validated, and that decision is made when the
 * definition is written: {@code ValidatedBeanDefinition} is an interface the generated class
 * either implements or does not. Constraint coverage here asserts that an annotation is present
 * on an element; this asserts what the writer did with it.</p>
 *
 * <p>The negative half matters as much. A class with no constraints must <em>not</em> be
 * validated, or every bean pays for validation it never asked for, and nothing about its
 * behaviour would reveal it.</p>
 *
 * <p>Which mechanism applies depends on where the constraint is. A constrained property or a
 * constrained value-bound parameter is validated at the injection point, so the definition
 * implements {@code ValidatedBeanDefinition}; a constrained <em>executable</em> parameter is
 * validated by {@code @Validated} advice instead, so the method carries the stereotype and the
 * bean is proxied. Asserting the first for the second is the mistake a draft of this spec made,
 * and it read as a missing feature rather than a wrong assertion.</p>
 */
class ScalaValidationParitySpec extends AbstractScalaTypeElementSpec {

    private static final String CONSTRAINED = '@NotBlank name: String, @Min(value = 1L) age: Int'

    void "marks a configuration class with a constrained property as validated"() {
        when:
        def definition = buildBeanDefinition('validation.AppConfig', '''
package validation

import io.micronaut.context.annotation.ConfigurationProperties
import jakarta.validation.constraints.NotBlank

@ConfigurationProperties("app")
class AppConfig:
  @NotBlank
  var name: String = null
''')

        then:
        definition instanceof ValidatedBeanDefinition
    }

    void "validates a constrained @Value parameter through the injection point"() {
        when: '''a constrained parameter bound from a property rather than from a bean. Core
                 validates these at the injection point, which is what lets them work without
                 @Introspected'''
        def definition = buildBeanDefinition('validation.Service', '''
package validation

import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton
import jakarta.validation.constraints.NotBlank

@Singleton
class Service(@Value("${app.name}") @NotBlank val name: String)
''')

        then:
        definition instanceof ValidatedBeanDefinition
    }

    void "applies validation advice to a constrained executable method"() {
        when: '''a constraint on an executable parameter, which core validates through @Validated
                 advice rather than through the definition -- the bean is proxied and the method
                 carries the stereotype'''
        def context = buildContext('''
package validation

import io.micronaut.context.annotation.Executable
import jakarta.inject.Singleton
import jakarta.validation.constraints.NotBlank

@Singleton
class Service:
  @Executable
  def setName(@NotBlank name: String): Unit = ()
''', [:], true)
        def definition = getBeanDefinition(context, 'validation.Service')

        then: 'the method is advised for validation'
        definition.findMethod('setName', String).get()
            .hasStereotype('io.micronaut.validation.Validated')

        cleanup:
        context?.close()
    }

    void "marks the constrained elements of a container on the property as on its field"() {
        when:
        def element = buildClassElement('validation.Box', '''
package validation

import jakarta.validation.constraints.NotBlank

@io.micronaut.core.annotation.Introspected
class Box(val names: List[String @NotBlank], val nested: Map[String, List[String @NotBlank]]):
  val body: Option[String @NotBlank] = None
  val plain: List[String] = Nil
''')
        def types = element.beanProperties.collectEntries { [it.name, it.type] }
        def marked = { it.typeAnnotationMetadata.hasAnnotation('io.micronaut.validation.annotation.ValidatedElement') }
        def (key, value) = types.nested.typeArguments.values().toList()

        then:
        marked(types.names.typeArguments.values()[0])
        marked(types.body.typeArguments.values()[0])
        !marked(key)
        marked(value)
        marked(value.typeArguments.values()[0])

        and: 'a type without a constraint is not marked'
        !marked(types.plain)
        !marked(types.plain.typeArguments.values()[0])
    }

    void "keeps what is added to a use of a type apart for each binding and on a copy"() {
        given:
        def result = [:]

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            def property = { String name -> ctx.getClassElement('bound.Holder').orElseThrow().beanProperties.find { it.name == name }.type }
            def field = { ClassElement type, String name -> type.fields.find { it.name == name }.genericType }
            def marked = { it.typeAnnotationMetadata.hasAnnotation('bound.Marker') }

            result.int = field(property('ints'), 'entries').typeArguments.values()[1].name
            result.long = field(property('longs'), 'entries').typeArguments.values()[1].name

            def lower = { field(property(it), 'entries').typeArguments.values()[1].typeArguments.values()[0].lowerBounds*.name }
            result.lowerInteger = lower('lowerInteger')
            result.lowerString = lower('lowerString')

            def variable = { String owner ->
                def box = ctx.getClassElement(owner).orElseThrow().beanProperties.find { it.name == 'box' }.type
                field(box, 'entries').typeArguments.values()[1].declaringElement.orElseThrow().name
            }
            result.variables = [variable('bound.First'), variable('bound.Second')]

            def nested = field(property('ints'), 'nested')
            def inner = nested.typeArguments.values()[1]
            inner.annotate('bound.Marker')
            def innerCopy = inner.withTypeArguments(inner.typeArguments)
            result.copy = marked(innerCopy)
            result.nestedCopy = marked(nested.withTypeArguments(nested.typeArguments + [(nested.typeArguments.keySet()[1]): innerCopy]).typeArguments.values()[1])
            result.preset = marked(inner.withAnnotationMetadata(AnnotationMetadata.EMPTY_METADATA))
            innerCopy.annotate('bound.Other')
            result.original = inner.typeAnnotationMetadata.hasAnnotation('bound.Other')

            result.bound = field(property('ints'), 'values').typeArguments.values()[0].typeAnnotationMetadata.annotationNames*.toString()
                .any { it.startsWith('jakarta.validation.constraints.NotNull') }
        }) {
            buildClassElement('bound.Holder', '''
package bound

import jakarta.validation.constraints.{NotBlank, NotNull}

class Box[T](val entries: Map[String @NotBlank, T], val nested: Map[String, List[String @NotBlank]], val values: List[T @NotNull])
class First[A](val box: Box[A])
class Second[A](val box: Box[A])
class Holder(
  val ints: Box[Integer],
  val longs: Box[java.lang.Long],
  val lowerInteger: Box[List[? >: Integer]],
  val lowerString: Box[List[? >: String]]
)
''')
        }

        then:
        result == [
            int: 'java.lang.Integer', long: 'java.lang.Long',
            lowerInteger: ['java.lang.Integer'], lowerString: ['java.lang.String'],
            variables: ['bound.First', 'bound.Second'],
            copy: true, nestedCopy: true, preset: true, original: false, bound: true
        ]
    }

    void "a bound type variable has the current annotations of the variable and those of its binding"() {
        given:
        def result = [:]

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            def argument = { ClassElement type -> type.fields.find { it.name == 'values' }.genericType.typeArguments.values()[0] }
            def names = { ClassElement type ->
                def metadata = argument(type).typeAnnotationMetadata
                [
                    marker: metadata.hasAnnotation('current.Marker'),
                    own: metadata.hasAnnotation('current.Own'),
                    sizes: metadata.getAnnotationValuesByName('jakarta.validation.constraints.Size').collect { it.values.toString() } as Set
                ]
            }
            def bound = { String name -> ctx.getClassElement('current.Holder').orElseThrow().beanProperties.find { it.name == name }.type }
            result.before = names(bound('box'))
            result.markedBefore = names(bound('marked'))
            argument(ctx.getClassElement('current.Box').orElseThrow()).removeAnnotation('current.Marker')
            result.after = names(bound('box'))
            result.markedAfter = names(bound('marked'))
        }) {
            buildClassElement('current.Holder', '''
package current

import jakarta.validation.constraints.Size

class Marker extends scala.annotation.StaticAnnotation
class Own extends scala.annotation.StaticAnnotation

class Box[T](val values: List[T @Marker @Size(min = 2)])
class Holder(val box: Box[String @Own @Size(max = 5)], val marked: Box[String @Marker])
''')
        }

        then:
        result.before == [marker: true, own: true, sizes: ['[min:2]', '[max:5]'] as Set]
        result.after == [marker: false, own: true, sizes: ['[min:2]', '[max:5]'] as Set]

        and: 'one written on both is still there for the type'
        result.markedBefore == [marker: true, own: false, sizes: ['[min:2]'] as Set]
        result.markedAfter == [marker: true, own: false, sizes: ['[min:2]'] as Set]
    }

    void "keeps an annotation of a type argument to the declaration and the owner it was added through"() {
        given:
        Map<String, Boolean> marked = [:]

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            def argument = { ClassElement owner, String name ->
                owner.beanProperties.find { it.name == name }.type.typeArguments.values()[0]
            }
            def has = { it.typeAnnotationMetadata.hasAnnotation('uses.Marker') }
            def lookup = { ctx.getClassElement("uses.$it").orElseThrow() }

            def readOnly = ctx.getClassElement('uses.Base', ctx.elementAnnotationMetadataFactory.readOnly()).orElseThrow()
            readOnly.fields.find { it.name == 'names' }.type.typeArguments.values()[0].annotate('uses.Marker')
            marked.readOnly = has(argument(lookup('Base'), 'names'))

            argument(lookup('First'), 'names').annotate('uses.Marker')
            marked.same = has(argument(lookup('First'), 'names'))
            marked.parent = has(argument(lookup('Base'), 'names'))
            marked.sibling = has(argument(lookup('Second'), 'names'))

            argument(lookup('Base'), 'names').annotate('uses.Marker')
            marked.fromParent = has(argument(lookup('Second'), 'names'))

            argument(lookup('Aliased'), 'one').annotate('uses.Marker')
            marked.aliased = has(argument(lookup('Aliased'), 'one'))
            marked.otherAliased = has(argument(lookup('Aliased'), 'two'))
        }) {
            buildClassElement('uses.Base', '''
package uses

import jakarta.validation.constraints.NotBlank

class Marker extends scala.annotation.StaticAnnotation

type Names = List[String @NotBlank]

class Base(val names: List[String @NotBlank])
class First extends Base(Nil)
class Second extends Base(Nil)
class Aliased(val one: Names, val two: Names)
''')
        }

        then:
        marked == [readOnly: false, same: true, parent: false, sibling: false, fromParent: true, aliased: true, otherAliased: false]
    }

    void "applies validation advice to the inherited methods of a client whose #trait"() {
        when: 'the operations of a declarative client are declared in a trait of their own'
        def context = buildContext("""
package validation

import io.micronaut.http.annotation.Post
import io.micronaut.http.client.annotation.Client
import io.micronaut.validation.Validated
import jakarta.validation.constraints.{Min, NotBlank}

$annotation
trait PetOperations:
  @Post("/")
  def save($parameters): String

@Client("/pets")
trait PetClient extends PetOperations$members
""", [:], true)
        def definition = getBeanDefinition(context, 'validation.PetClient' + '$Intercepted')

        then:
        definition.findMethod('save', String, int).get()
            .hasStereotype('io.micronaut.validation.Validated')

        when: 'an argument is invalid'
        context.getBean(definition.beanType).save('Fred', -1)

        then: 'the request is not sent'
        def e = thrown(ConstraintViolationException)
        e.message == 'save.age: must be greater than or equal to 1'

        cleanup:
        context?.close()

        where:
        trait                                | annotation   | parameters               | members
        'operations are validated'           | '@Validated' | CONSTRAINED              | ''
        'operations are not annotated'       | ''           | CONSTRAINED              | ''
        'methods are overridden'             | '@Validated' | CONSTRAINED              | ":\n  override def save($CONSTRAINED): String"
        'overriding methods add constraints' | ''           | 'name: String, age: Int' | ":\n  @Post(\"/\")\n  override def save($CONSTRAINED): String"
    }

    void "validates a client with the constraints of a parent which overrides another direct parent"() {
        given: 'the walk of the hierarchy meets the direct parent without constraints first'
        def context = buildContext("""
package validation

import io.micronaut.http.annotation.Post
import io.micronaut.http.client.annotation.Client
import jakarta.validation.constraints.{Min, NotBlank}

trait PetOperations:
  @Post("/")
  def save(name: String, age: Int): String

trait ConstrainedOperations extends PetOperations:
  @Post("/")
  override def save($CONSTRAINED): String

@Client("/pets")
trait PetClient extends PetOperations with ConstrainedOperations
""", [:], true)
        def definition = getBeanDefinition(context, 'validation.PetClient' + '$Intercepted')

        when:
        context.getBean(definition.beanType).save('Fred', -1)

        then:
        def e = thrown(ConstraintViolationException)
        e.message == 'save.age: must be greater than or equal to 1'

        cleanup:
        context?.close()
    }

    void "does not mark an unconstrained bean as validated"() {
        when: 'the same shape with the constraint removed'
        def definition = buildBeanDefinition('validation.Service', '''
package validation

import io.micronaut.context.annotation.Executable
import jakarta.inject.Singleton

@Singleton
class Service(val name: String = "x"):
  @Executable
  def check(size: Int): Int = size
''')

        then: 'validation is opted into by a constraint, not applied to everything'
        !(definition instanceof ValidatedBeanDefinition)
    }
}
