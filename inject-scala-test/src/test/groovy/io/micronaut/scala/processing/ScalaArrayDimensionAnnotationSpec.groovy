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
import io.micronaut.inject.ast.FieldElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.PrimitiveElement
import io.micronaut.scala.processing.fixtures.ExternalTagged
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import spock.lang.Timeout

/**
 * The type annotations of each dimension of an array, ported from the Java module's
 * {@code ArrayDimensionAnnotationSpec}. The annotations are told apart by their weight.
 */
class ScalaArrayDimensionAnnotationSpec extends AbstractScalaTypeElementSpec {

    private static final int NONE = 0
    private static final int MIDDLE = 2
    private static final int INNER = 3
    private static final int LEAF = 4
    private static final int ARGUMENT = 5

    void 'array dimensions keep their own annotations for #leaf, precompiled: #precompiled'() {
        given:
        String type = "Array[Array[Array[$leaf @ExternalTagged(weight = 4)] @ExternalTagged(weight = 3)] @ExternalTagged(weight = 2)]"
        String source = '''
package test

import io.micronaut.scala.processing.fixtures.ExternalTagged

enum Choice:
  case One

class Test[T <: CharSequence](val field: TYPE):
  def method(parameter: TYPE): TYPE = parameter
'''.replace('TYPE', type)
        ClassElement element = precompiled
            ? buildClassElementAgainst([precompile(ScalaCompiler.SourceFile.scala('test.Test', source))], 'app.Child', '''
package app

class Child[T <: CharSequence](field: test.Test[T]) extends test.Test[T](field.field)
''').superType.get()
            : buildClassElement('test.Test', source)
        FieldElement field = element.getEnclosedElements(ElementQuery.ALL_FIELDS).find { it.name == 'field' }
        MethodElement method = element.getEnclosedElements(ElementQuery.ALL_METHODS).find { it.name == 'method' }

        expect:
        [field.type, field.genericType, method.returnType, method.genericReturnType,
         method.parameters[0].type, method.parameters[0].genericType].each { ClassElement it ->
            assert weights(it) == [NONE, MIDDLE, INNER, LEAF]
            assert weights(it.withArrayDimensions(1)) == [INNER, LEAF]
            assert weights(it.withArrayDimensions(0)) == [LEAF]
            assert weights(it.toArray()) == [NONE, NONE, MIDDLE, INNER, LEAF]
            assert weights(it) == [NONE, MIDDLE, INNER, LEAF]
        }
        if (leaf.startsWith('List')) {
            assert field.genericType.withArrayDimensions(0).firstTypeArgument.get()
                .typeAnnotationMetadata.intValue(ExternalTagged, 'weight').asInt == ARGUMENT
            assert weights(field.genericType.withTypeArguments([A: ClassElement.of(String)])) == [NONE, MIDDLE, INNER, LEAF]
        }

        where:
        [leaf, precompiled] << [['String', 'Int', 'T', 'Choice', 'List[String @ExternalTagged(weight = 5)]'], [false, true]].combinations()
    }

    void 'an annotated array keeps the annotations of its #leaf elements'() {
        given:
        def element = buildClassElement('test.Test', '''
package test

import io.micronaut.scala.processing.fixtures.ExternalTagged

class Test[T <: CharSequence](val field: Array[LEAF @ExternalTagged(weight = 4)] @ExternalTagged(weight = 2), val nullable: Array[LEAF @ExternalTagged(weight = 4)] | Null)
'''.replace('LEAF', leaf))
        def fields = element.getEnclosedElements(ElementQuery.ALL_FIELDS).collectEntries { [it.name, it] }

        expect:
        weights(fields.field.genericType) == [MIDDLE, LEAF]
        weights(fields.nullable.genericType) == [NONE, LEAF]
        !fields.field.nullable
        fields.nullable.nullable
        fields.nullable.type.nullable

        where:
        leaf << ['String', 'Int', 'T']
    }

    void 'annotating one dimension does not annotate the others for #leaf'() {
        given:
        def element = buildClassElement('test.Test', '''
package test

enum Choice:
  case One

class Test[T](val field: Array[Array[LEAF]])
'''.replace('LEAF', leaf))
        def array = element.getEnclosedElements(ElementQuery.ALL_FIELDS).find { it.name == 'field' }.genericType
        def component = array.fromArray()

        when:
        array.annotate('test.Outer')
        component.annotate('test.Inner')
        if (leaf != 'Int') {
            component.fromArray().annotate('test.Leaf')
        }

        then:
        array.typeAnnotationMetadata.hasAnnotation('test.Outer')
        array.hasAnnotation('test.Outer') || array.primitive
        !array.typeAnnotationMetadata.hasAnnotation('test.Inner')
        component.typeAnnotationMetadata.hasAnnotation('test.Inner')
        !component.typeAnnotationMetadata.hasAnnotation('test.Outer')
        !component.fromArray().typeAnnotationMetadata.hasAnnotation('test.Outer')
        !component.fromArray().typeAnnotationMetadata.hasAnnotation('test.Inner')
        array.fromArray().typeAnnotationMetadata.hasAnnotation('test.Inner')
        !array.fromArray().typeAnnotationMetadata.hasAnnotation('test.Leaf')
        leaf == 'Int' || component.fromArray().typeAnnotationMetadata.hasAnnotation('test.Leaf')
        leaf == 'Int' || component.fromArray().hasAnnotation('test.Leaf')

        where:
        leaf << ['String', 'Int', 'T', 'Choice', 'List[String]']
    }

    void 'annotating the elements of an array does not annotate their class'() {
        given:
        def element = buildClassElement('test.Test', '''
package test

class Book

class Test(val books: Array[Book], val other: Array[Book], val book: Book)
''')
        def fields = element.getEnclosedElements(ElementQuery.ALL_FIELDS).collectEntries { [it.name, it.type] }

        when:
        fields.books.fromArray().annotate('test.Mark')

        then:
        fields.books.fromArray().hasAnnotation('test.Mark')
        fields.books.fromArray().typeAnnotationMetadata.hasAnnotation('test.Mark')
        !fields.other.fromArray().hasAnnotation('test.Mark')
        !fields.book.hasAnnotation('test.Mark')
    }

    void 'whether #type can be null does not depend on its elements'() {
        given:
        def element = buildClassElement('test.Test', '''
package test

import io.micronaut.scala.processing.fixtures.ExternalTagged as Mark
import org.jspecify.annotations.{NonNull, Nullable}

class Test(val field: TYPE):
  def method(parameter: TYPE): TYPE = parameter
'''.replace('TYPE', type))
        def field = element.getEnclosedElements(ElementQuery.ALL_FIELDS).find { it.name == 'field' }
        def method = element.getEnclosedElements(ElementQuery.ALL_METHODS).find { it.name == 'method' }

        expect:
        [field, method, method.parameters[0], field.type, field.genericType, method.returnType,
         method.genericReturnType, method.parameters[0].type]*.isNullable() == [nullable] * 8
        nullability(field.type) == dimensions
        // Core's element of a primitive array has one answer for all of its dimensions
        field.type.primitive || this.dimensions(field.type)*.isNullable() == dimensions.collect { it == 'Nullable' }
        field.type.primitive || !field.type.toArray().nullable
        field.type.toArray().fromArray().nullable == nullable

        where:
        type                                         | nullable | dimensions
        'Array[String @Nullable]'                    | false    | ['-', 'Nullable']
        'Array[String | Null]'                       | false    | ['-', 'Nullable']
        'Array[String] @Nullable'                    | true     | ['Nullable', '-']
        'Array[String] | Null'                       | true     | ['Nullable', '-']
        'Array[Array[String @Nullable] @NonNull]'    | false    | ['-', 'Nonnull', 'Nullable']
        'Array[Array[Int] | Null]'                   | false    | ['-', 'Nullable', '-']
        'Array[Array[Int]] | Null'                   | true     | ['Nullable', '-', '-']
        'Array[Array[Int @Mark(weight = 4)] | Null]'             | false    | ['-', 'Nullable', '-']
        'Array[Int @Nullable]'                       | false    | ['-', '-']
    }

    void 'an annotated array of primitives equals any other of its type'() {
        given:
        def element = buildClassElement('test.Test', '''
package test

class Test(val annotated: Array[Array[Int] | Null], val plain: Array[Array[Int]])
''')
        def types = element.getEnclosedElements(ElementQuery.ALL_FIELDS).collectEntries { [it.name, it.type] }
        ClassElement core = PrimitiveElement.INT.withArrayDimensions(2)

        expect:
        [[types.annotated, types.plain, core], [types.annotated, types.plain, core]].combinations().every { a, b ->
            a == b && [(a): 'found'][b] == 'found'
        }
    }

    void 'array dimensions supplied by a type argument keep their annotations'() {
        given:
        def element = buildClassElement('test.Test', '''
package test

import io.micronaut.scala.processing.fixtures.ExternalTagged

trait Parent[T]:
  def values: Array[T] @ExternalTagged(weight = 2)
  def find(): Array[T] @ExternalTagged(weight = 2)

trait Test extends Parent[Array[String @ExternalTagged(weight = 4)] @ExternalTagged(weight = 3)]
''')

        expect:
        weights(element.getEnclosedElements(ElementQuery.ALL_METHODS).find { it.name == 'find' }.genericReturnType) == [MIDDLE, INNER, LEAF]
    }

    void 'the elements of an array of a type variable have the annotations of what binds it'() {
        given:
        def element = buildClassElement('test.Test', '''
package test

import io.micronaut.scala.processing.fixtures.ExternalTagged

trait Parent[T <: CharSequence]:
  def find(): Array[T]

trait Test extends Parent[String @ExternalTagged(weight = 4)]
''')
        def parent = element.interfaces.first()
        def find = { ClassElement it -> it.getEnclosedElements(ElementQuery.ALL_METHODS).find { it.name == 'find' } }

        expect:
        weights(find(element).genericReturnType) == [NONE, LEAF]
        find(element).genericReturnType.fromArray().name == 'java.lang.String'
        weights(find(parent).genericReturnType) == [NONE, LEAF]
    }

    void 'the generic annotations of the elements of an array have those which are added'() {
        given:
        def element = buildClassElement('test.Test', '''
package test

@io.micronaut.core.annotation.Introspected
class Book

class Test[T <: Book](val field: Array[T])
''')
        def leaf = element.getEnclosedElements(ElementQuery.ALL_FIELDS).find { it.name == 'field' }.genericType.fromArray()
        def factory = element.visitorContext.elementAnnotationMetadataFactory

        when:
        leaf.annotate('test.Mark')

        then:
        leaf.genericTypeAnnotationMetadata.hasAnnotation('test.Mark')
        leaf.genericTypeAnnotationMetadata.hasAnnotation('io.micronaut.core.annotation.Introspected')
        factory.buildGenericTypeAnnotations(leaf).hasAnnotation('test.Mark')

        when:
        leaf.genericTypeAnnotationMetadata.annotate('test.Other')
        leaf.genericTypeAnnotationMetadata.removeAnnotation('test.Mark')

        then:
        leaf.hasAnnotation('test.Other')
        leaf.typeAnnotationMetadata.hasAnnotation('test.Other')
        !leaf.hasAnnotation('test.Mark')
    }

    void 'an argument is the same through each dimension of an array'() {
        given:
        def element = buildClassElement('test.Test', '''
package test

import io.micronaut.scala.processing.fixtures.ExternalTagged

class Test(val field: Array[Array[List[String @ExternalTagged(weight = 5)]]])
''')
        def array = element.getEnclosedElements(ElementQuery.ALL_FIELDS).find { it.name == 'field' }.genericType

        when:
        array.firstTypeArgument.get().annotate('test.Mark')

        then:
        array.fromArray().firstTypeArgument.get().hasAnnotation('test.Mark')
        array.fromArray().fromArray().firstTypeArgument.get().hasAnnotation('test.Mark')

        when:
        array.fromArray().fromArray().firstTypeArgument.get().annotate('test.Leaf')

        then:
        array.firstTypeArgument.get().hasAnnotation('test.Leaf')
    }

    @Timeout(120)
    void 'the work for arrays within type arguments of arrays does not double with each level'() {
        given:
        int levels = 26
        def element = buildClassElement('test.Test', '''
package test

import io.micronaut.scala.processing.fixtures.ExternalTagged

trait Parent[T]:
  def find(): Array[T]

trait Test extends Parent[TYPE]
'''.replace('TYPE', 'Array[List[' * levels + leaf + ']]' * levels))

        expect:
        element.getEnclosedElements(ElementQuery.ALL_METHODS).find { it.name == 'find' }.genericReturnType.arrayDimensions == 2

        where:
        leaf << ['String', '(String @ExternalTagged(weight = 5))']
    }

    private static List<Integer> weights(ClassElement type) {
        dimensions(type).collect { it.typeAnnotationMetadata.intValue(ExternalTagged, 'weight').orElse(NONE) }
    }

    private static List<String> nullability(ClassElement type) {
        dimensions(type).collect {
            it.typeAnnotationMetadata.hasStereotype('jakarta.annotation.Nullable') ? 'Nullable'
                : it.typeAnnotationMetadata.hasStereotype('jakarta.annotation.Nonnull') ? 'Nonnull' : '-'
        }
    }

    private static List<ClassElement> dimensions(ClassElement type) {
        type.array ? [type] + dimensions(type.fromArray()) : [type]
    }
}
