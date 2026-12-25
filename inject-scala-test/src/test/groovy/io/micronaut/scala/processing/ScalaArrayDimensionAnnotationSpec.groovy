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
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec

class ScalaArrayDimensionAnnotationSpec extends AbstractScalaTypeElementSpec {

    // https://github.com/micronaut-projects/micronaut-scala/issues/87
    void "reads array type-use annotations at the dimension where they were written"() {
        given:
        def element = buildClassElement('arraymetadata.Receiver', '''
package arraymetadata

import org.jspecify.annotations.{NonNull, Nullable}

class Receiver:
  def nullableElements(input: Array[String @Nullable]): Unit = ()
  def nullableArray(input: Array[String] @Nullable): Unit = ()
  def nested(input: Array[Array[String @Nullable] @NonNull]): Unit = ()
''')
        def parameterType = { String method ->
            element.findMethod(method).get().parameters[0].genericType
        }

        expect:
        dimensions(parameterType('nullableElements')) == [[] as Set, ['nullable'] as Set]
        dimensions(parameterType('nullableArray')) == [['nullable'] as Set, [] as Set]
        dimensions(parameterType('nested')) == [[] as Set, ['nonnull'] as Set, ['nullable'] as Set]
    }

    private static List<Set<String>> dimensions(ClassElement type) {
        List<Set<String>> annotations = []
        while (type.isArray()) {
            annotations.add(annotationNames(type))
            type = type.fromArray()
        }
        annotations.add(annotationNames(type))
        return annotations
    }

    private static Set<String> annotationNames(ClassElement type) {
        type.typeAnnotationMetadata.annotationNames.collect { String name ->
            name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)
        } as Set<String>
    }
}
