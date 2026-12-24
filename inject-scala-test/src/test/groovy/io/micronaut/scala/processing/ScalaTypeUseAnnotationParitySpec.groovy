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

import io.micronaut.core.annotation.Indexed
import io.micronaut.core.annotation.Introspected
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec

import jakarta.inject.Named
import jakarta.inject.Singleton
import jakarta.validation.Valid
import jakarta.validation.constraints.Min

/**
 * P1 parity, ported from {@code inject-java}'s {@code AnnotationsOnGenericTypesSpec}.
 *
 * <p>An annotation written at a type argument has to reach the written definition attached to
 * that argument, and it has to arrive alone: the annotations on the argument's <em>class</em>
 * are a different thing, and merging them in makes a validated bean out of anything whose
 * element type happens to be a {@code @Singleton}.</p>
 *
 * <p>Type-use annotations have already needed two corrections on this branch -- the order they
 * are peeled in, and where an annotation member is read from. Both were found at the element
 * model. This asserts the other end, on the arguments a running definition hands back, where the
 * separation between the use and the declaration is what validation depends on.</p>
 */
class ScalaTypeUseAnnotationParitySpec extends AbstractScalaTypeElementSpec {

    void "carries a type-use annotation through to an executable method's type argument"() {
        when: '''the annotation is written at the argument, which Scala spells after the type.
                 `value` has to be named: Scala matches a positional argument to a Java
                 annotation member by declaration order, so bare `@Min(10)` binds to `message`'''
        def definition = buildBeanDefinition('typeuse.Test', '''
package typeuse

import io.micronaut.context.annotation.Executable
import jakarta.inject.Singleton
import jakarta.validation.constraints.Min

@Singleton
class Test:
  @Executable
  def test(values: java.util.List[java.lang.Long @Min(value = 10)]): Unit = ()
''')
        def method = definition.getRequiredMethod('test', List)

        then:
        method.arguments[0].typeParameters[0].annotationMetadata.hasAnnotation(Min)
        method.arguments[0].typeParameters[0].annotationMetadata.intValue(Min).asInt == 10
    }

    void "does not merge the argument class's own annotations into the type argument"() {
        when: 'Foo is a @Singleton, and @Valid is written at the use'
        def definition = buildBeanDefinition('typeuse.Test', '''
package typeuse

import io.micronaut.context.annotation.Executable
import jakarta.inject.Singleton
import jakarta.validation.Valid

@Singleton
class Foo

@Singleton
class Test:
  @Executable
  def test(values: java.util.List[Foo @Valid]): Unit = ()
''')
        def metadata = definition.getRequiredMethod('test', List).arguments[0].typeParameters[0].annotationMetadata

        then: 'the annotation written at the use is there'
        metadata.hasAnnotation(Valid)

        and: '''and the one declared on the class is not. `List[Foo]` says nothing about Foo
                beyond naming it, so an annotation Foo happens to carry must not read as though
                it had been written at the use -- @Introspected, @Singleton, or a validation
                annotation that acts by its presence alone'''
        !metadata.hasAnnotation(Singleton)
    }

    void "an annotated type argument is still the class it names"() {
        when: 'as in `CrudRepository[Book @Valid, Long]`, whose entity Micronaut Data looks for'
        def element = buildClassElement('typeuse.BookRepository', '''
package typeuse

import jakarta.inject.Singleton
import jakarta.validation.Valid

@Singleton
class Book

trait Repository[E]:
  def save(entity: E): E

trait BookRepository extends Repository[Book @Valid]:
  def book: Book
''')
        def argument = element.getTypeArguments('typeuse.Repository').get('E')
        def save = element.findMethod('save').get()

        then: 'the element has the annotations of the class and of the use'
        [argument, save.genericReturnType, save.parameters[0].genericType].every {
            it.name == 'typeuse.Book' && it.hasAnnotation(Singleton) && it.hasAnnotation(Valid)
        }

        and: 'what is written at the use is known apart'
        argument.typeAnnotationMetadata.hasAnnotation(Valid)
        !argument.typeAnnotationMetadata.hasAnnotation(Singleton)

        when: 'an annotation of the class is removed from the use'
        argument.removeAnnotation(Singleton)

        then: 'the class keeps it'
        !argument.hasAnnotation(Singleton)
        argument.hasAnnotation(Valid)
        !argument.withArrayDimensions(1).fromArray().hasAnnotation(Singleton)
        element.findMethod('book').get().returnType.hasAnnotation(Singleton)
    }

    void "an annotated use of a class has what the class inherits"() {
        given:
        def element = buildClassElement('typeuse.Shelf', '''
package typeuse

import io.micronaut.core.annotation.Indexed
import io.micronaut.scala.processing.fixtures.ExternalInheritedSingleton
import jakarta.inject.Named
import jakarta.validation.Valid

@ExternalInheritedSingleton @Indexed(classOf[CharSequence])
class Publication
class Book extends Publication
@Named("journal")
class Journal extends Publication

class Shelf:
  def nested: java.util.List[Book @Valid] = null
  def book: Book @Valid = null
  def journal: Journal @Valid = null
  def plain: Book = null
  def plainJournal: Journal = null
''')
        def type = { String name -> element.findMethod(name).get().genericReturnType }
        def nested = type('nested').firstTypeArgument.get()
        def names = { it.annotationNames.findAll { !it.contains('.validation.') } as Set }
        def inherited = 'io.micronaut.scala.processing.fixtures.ExternalInheritedSingleton'

        expect:
        names(type('plain')).contains(inherited)
        type('plain').hasStereotype(Singleton)
        names(nested) == names(type('plain'))
        names(type('book')) == names(type('plain'))
        names(type('journal')) == names(type('plainJournal'))
        [nested, type('book'), type('journal')].every { it.hasStereotype(Singleton) && it.hasAnnotation(Valid) }

        and: 'once'
        [type('plain'), nested, type('book'), type('journal')]*.getAnnotationValuesByType(Indexed)*.size() == [1, 1, 1, 1]

        when:
        type('journal').removeAnnotation(inherited)
        nested.removeStereotype(Singleton)

        then:
        !type('journal').hasAnnotation(inherited)
        type('journal').hasAnnotation(Named)
        !nested.hasStereotype(Singleton)
        type('plain').hasStereotype(Singleton)
    }

    void "an annotation of the class removed from a use of it stays removed"() {
        when:
        def type = buildClassElement('typeuse.Shelf', '''
package typeuse

import jakarta.inject.Singleton
import jakarta.validation.Valid

@Singleton
class Book

class Shelf:
  def add(book: Book @Valid): Unit = ()
''').findMethod('add').get().parameters[0].type

        then:
        type.hasAnnotation(Singleton)

        when:
        type.removeAnnotation(Singleton)

        then:
        !type.hasAnnotation(Singleton)
        type.hasAnnotation(Valid)
    }

    void "an annotation removed from the type of a method is removed from it as a subclass has it"() {
        given: 'the subclass is read first, and no visitor changes a type for the annotation it has'
        def shelf = buildClassElement('typeuse.Shelf', '''
package typeuse

import jakarta.inject.{Named, Singleton}
import org.jspecify.annotations.NonNull

@Singleton @Named("book")
class Book

class Library:
  def books: java.util.List[Book @NonNull] = null

class Shelf extends Library
''')
        def book = { it.findMethod('books').get().genericReturnType.firstTypeArgument.get() }
        def inShelf = book(shelf)
        def inLibrary = book(shelf.superType.get())

        expect:
        inShelf.hasAnnotation(Singleton)
        inLibrary.hasAnnotation(Singleton)

        when:
        inLibrary.removeAnnotation(Singleton)

        then:
        !inLibrary.hasAnnotation(Singleton)
        !inShelf.hasAnnotation(Singleton)
        inShelf.hasAnnotation(Named)

        when: 'the subclass has changed its own'
        inShelf.annotate('typeuse.Changed')
        inLibrary.removeAnnotation(Named)

        then:
        !inLibrary.hasAnnotation(Named)
        inShelf.hasAnnotation(Named)
        !inShelf.hasAnnotation(Singleton)
        !inLibrary.hasAnnotation('typeuse.Changed')
    }

    void "an annotation of a use and that of the class it names are two"() {
        given:
        def element = buildClassElement('typeuse.Shelf', '''
package typeuse

import io.micronaut.core.annotation.Indexed
import jakarta.inject.Named
import org.jspecify.annotations.NonNull

@Named("class")
class Book

@Indexed(classOf[CharSequence])
class Journal

class Shelf:
  def books: java.util.List[Book @Named("use")] = null
  def book: Book @Named("use") = null
  def journal: Journal @NonNull = null
  def journals: java.util.List[Journal @NonNull] = null
''')
        def type = { String name -> element.findMethod(name).get().genericReturnType }
        def uses = [type('books').firstTypeArgument.get(), type('book')]

        expect:
        uses*.stringValue(Named)*.get() == ['use', 'use']

        and: 'what is written at a use is known apart'
        !type('journal').typeAnnotationMetadata.empty
        !type('journal').typeAnnotationMetadata.hasAnnotation(Indexed)

        when: 'that of the use is removed'
        uses*.typeAnnotationMetadata*.removeAnnotation(Named.name)

        then: 'that of the class is there'
        uses*.stringValue(Named)*.get() == ['class', 'class']

        and: 'a repeatable one of the class is there once'
        type('journal').getAnnotationValuesByType(Indexed).size() == 1
        type('journals').firstTypeArgument.get().getAnnotationValuesByType(Indexed).size() == 1
    }

    void "an annotated use of a type parameter or a parent keeps what they declare"() {
        when:
        def element = buildClassElement('typeuse.Shelf', '''
package typeuse

import io.micronaut.scala.processing.fixtures.{ExternalAnnotatedBase, ExternalInheritedSingleton}
import jakarta.inject.Named
import org.jspecify.annotations.NonNull

@ExternalInheritedSingleton
class Library

class FromLibrary extends (ExternalAnnotatedBase @NonNull)

class Shelf[@Named("variable") T] extends (Library @NonNull):
  def plain: T = null.asInstanceOf[T]
  def annotated: T @NonNull = null.asInstanceOf[T]
  def fromLibrary: FromLibrary = null
''')
        def type = { String name -> element.findMethod(name).get().genericReturnType }

        then:
        type('annotated').nonNull
        type('annotated').stringValue(Named) == type('plain').stringValue(Named)
        type('plain').stringValue(Named).get() == 'variable'

        and:
        element.hasStereotype(Singleton)
        element.superType.get().hasStereotype(Singleton)

        and: 'a parent that is not compiled with it'
        element.findMethod('fromLibrary').get().returnType.hasStereotype(Singleton)
    }

    void "a type parameter has the annotations of the class and of the use in its bound"() {
        given:
        def element = buildClassElement('typeuse.Shelf', '''
package typeuse

import io.micronaut.core.annotation.{Indexed, Introspected}
import io.micronaut.scala.processing.fixtures.{ExternalAnnotatedBase, ExternalInheritedSingleton}
import jakarta.inject.Named
import org.jspecify.annotations.NonNull

@ExternalInheritedSingleton
class Publication

@Introspected @Named("class") @Indexed(classOf[CharSequence])
class Book extends Publication

class Shelf:
  def nullable[T <: Book | Null](book: T): Unit = ()
  def annotated[T <: Book @Named("use")](book: T): Unit = ()
  def ofAnother[T <: Book | Null, U <: T](book: U): Unit = ()
  def library[T <: ExternalAnnotatedBase @NonNull](book: T): Unit = ()
  def plain[T <: Book](book: T): Unit = ()
  def ofObject[T <: Object @NonNull](value: T): Unit = ()
  def ofAny[T <: Any @NonNull](value: T): Unit = ()
  def ofAnotherObject[T <: Object @NonNull, U <: T](value: U): Unit = ()
  def unbounded[T](value: T): Unit = ()
  def ofUnbounded[T, U <: T](value: U): Unit = ()
''')
        def type = { String name -> element.findMethod(name).get().parameters[0].genericType }

        expect:
        ['nullable', 'annotated', 'plain', 'ofAnother', 'library'].findAll { type(it).hasAnnotation(Introspected) } == ['nullable', 'annotated', 'plain', 'ofAnother']
        ['nullable', 'annotated', 'plain', 'ofAnother', 'library'].findAll { type(it).hasStereotype(Singleton) } == ['nullable', 'annotated', 'plain', 'ofAnother', 'library']
        ['nullable', 'annotated', 'plain'].every { type(it).getAnnotationValuesByType(Indexed).size() == 1 }
        type('nullable').nullable
        ['library', 'ofObject', 'ofAny', 'ofAnotherObject'].every { type(it).nonNull }
        ['unbounded', 'ofUnbounded'].every { type(it).annotationNames.empty }
        ['ofObject', 'ofAny', 'ofAnotherObject', 'unbounded', 'ofUnbounded'].every { type(it).name == Object.name }
        type('nullable').stringValue(Named).get() == 'class'
        type('annotated').stringValue(Named).get() == 'use'
    }

    void "a predicate decides which annotations are removed from a use of a class when it is given"() {
        given:
        def argument = buildClassElement('typeuse.Shelf', '''
package typeuse

import jakarta.inject.{Named, Singleton}
import jakarta.validation.Valid

@Singleton @Named("book")
class Book

class Shelf:
  def books: java.util.List[Book @Valid] = null
''').findMethod('books').get().genericReturnType.firstTypeArgument.get()
        def names = [Singleton.name] as Set

        when:
        argument.removeAnnotationIf { it.annotationName in names }
        names.clear()
        names.add(Named.name)

        then:
        !argument.hasAnnotation(Singleton)
        argument.hasAnnotation(Named)
        argument.hasAnnotation(Valid)
        !argument.withArrayDimensions(1).fromArray().hasAnnotation(Singleton)
    }

    void "does not merge the parameter class's own annotations into the parameter"() {
        when:
        def definition = buildBeanDefinition('typeuse.Test', '''
package typeuse

import io.micronaut.context.annotation.Executable
import jakarta.inject.Singleton
import jakarta.validation.Valid

@Singleton
class Foo

@Singleton
class Test:
  @Executable
  def test(@Valid value: Foo): Unit = ()
''')
        def fooType = definition.beanType.classLoader.loadClass('typeuse.Foo')
        def metadata = definition.getRequiredMethod('test', fooType).arguments[0].annotationMetadata

        then:
        metadata.hasAnnotation(Valid)
        !metadata.hasAnnotation(Singleton)
    }

    void "carries a type-use annotation on a return type's argument"() {
        when:
        def definition = buildBeanDefinition('typeuse.Test', '''
package typeuse

import io.micronaut.context.annotation.Executable
import jakarta.inject.Singleton
import jakarta.validation.constraints.Min

@Singleton
class Test:
  @Executable
  def test(values: java.util.List[java.lang.Long @Min(value = 10)]): java.util.List[java.lang.Long @Min(value = 10)] =
    values
''')
        def method = definition.getRequiredMethod('test', List)

        then: 'the return type is annotated independently of the parameter'
        method.returnType.asArgument().typeParameters[0].annotationMetadata.hasAnnotation(Min)
    }

    void "carries a type-use annotation on an injected field's type argument"() {
        when:
        def definition = buildBeanDefinition('typeuse.Test', '''
package typeuse

import jakarta.inject.Inject
import jakarta.inject.Singleton
import jakarta.validation.constraints.Min

@Singleton
class Test:
  @Inject
  var values: java.util.List[java.lang.Long @Min(value = 10)] = null
''')

        then: 'an injection point records it the same way an executable argument does'
        definition.injectedMethods.size() + definition.injectedFields.size() > 0
        (definition.injectedFields*.asArgument() + definition.injectedMethods*.arguments.flatten())
            .any { it.typeParameters.length > 0 && it.typeParameters[0].annotationMetadata.hasAnnotation(Min) }
    }
}
