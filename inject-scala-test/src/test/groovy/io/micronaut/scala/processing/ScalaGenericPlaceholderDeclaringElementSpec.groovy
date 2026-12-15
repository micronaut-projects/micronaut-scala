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
import io.micronaut.inject.ast.GenericPlaceholderElement
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec

/**
 * Verifies GenericPlaceholderElement.getDeclaringElement() for class and method type parameters.
 */
class ScalaGenericPlaceholderDeclaringElementSpec extends AbstractScalaTypeElementSpec {

    void 'resolves declaring element for class and method generic placeholders and copies'() {
        given:
        ClassElement box = buildClassElement('probe.Box', '''
package probe

class Box[T <: CharSequence]:
  val value: T = null.asInstanceOf[T]
  def get(): T = value
  def transform[U <: Number](input: U, items: java.util.List[T]): U = input
''')

        when:
        GenericPlaceholderElement classPlaceholder = box.declaredGenericPlaceholders.first()
        GenericPlaceholderElement typeArgumentPlaceholder = (GenericPlaceholderElement) box.typeArguments['T']
        def getMethod = box.findMethod('get').get()
        def transformMethod = box.findMethod('transform').get()
        GenericPlaceholderElement methodPlaceholder = transformMethod.declaredTypeVariables.first()
        GenericPlaceholderElement returnPlaceholder = (GenericPlaceholderElement) getMethod.returnType
        GenericPlaceholderElement paramPlaceholder = (GenericPlaceholderElement) transformMethod.parameters[0].type
        GenericPlaceholderElement nestedPlaceholder = (GenericPlaceholderElement) transformMethod.parameters[1].genericType.typeArguments['E']

        then:
        classPlaceholder.variableName == 'T'
        classPlaceholder.declaringElement.get() == box
        typeArgumentPlaceholder.declaringElement.get() == box
        returnPlaceholder.declaringElement.get() == box
        nestedPlaceholder.declaringElement.get() == box
        methodPlaceholder.variableName == 'U'
        methodPlaceholder.declaringElement.get() == transformMethod
        paramPlaceholder.declaringElement.get() == transformMethod
        classPlaceholder.withArrayDimensions(1).declaringElement.get() == box
        classPlaceholder.withAnnotationMetadata(classPlaceholder.annotationMetadata).declaringElement.get() == box
    }
}
