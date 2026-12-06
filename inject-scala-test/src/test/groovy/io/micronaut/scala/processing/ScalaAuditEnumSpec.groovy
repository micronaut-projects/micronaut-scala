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

import io.micronaut.inject.ast.EnumElement
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler

/**
 * Only an enumeration -- a Java enum, or a Scala {@code enum} whose cases are all singletons --
 * is an enum in the element model. The compiler flags every class an {@code enum} declares as
 * {@code Enum}, and reading that flag alone made a parameterised case and the parent of an
 * ADT-style {@code enum} enums with a {@code valueOf(String)} neither has.
 */
class ScalaAuditEnumSpec extends AbstractScalaTypeElementSpec {

    private static final String ADT = '''
package probe

enum Op:
  case Add(a: Int, b: Int)
  case Neg
'''

    void 'a parameterised enum case is a case class, not an enum'() {
        given:
        def element = buildClassElement('probe.Op$Add', ADT)

        expect:
        element != null
        !element.isEnum()
        !(element instanceof EnumElement)
        !element.getMethods()*.name.contains('valueOf')
    }

    void 'an enum with class cases is not an enumeration'() {
        given:
        def element = buildClassElement('probe.Op', ADT)

        expect: 'its companion has no values or valueOf'
        !element.isEnum()
        !element.getMethods()*.name.contains('valueOf')
    }

    void 'the same holds for the classpath model'() {
        given:
        def adt = precompile(ScalaCompiler.SourceFile.scala('probe.Op', ADT))
        def element = buildClassElementAgainst([adt], 'probe.Holder', '''
package probe

class Holder:
  def op(): Op = Op.Neg
  def add(): Op.Add = Op.Add(1, 2)
''')

        expect:
        !element.findMethod('op').get().returnType.isEnum()
        !element.findMethod('add').get().returnType.isEnum()
    }

    void 'an enumeration is still an enum, with its constants and valueOf'() {
        given:
        def element = buildClassElement('probe.Color', '''
package probe

enum Color:
  case Red, Blue
''')

        expect:
        element.isEnum()
        element instanceof EnumElement
        ((EnumElement) element).values() == ['Red', 'Blue']
        element.getMethods()*.name.contains('valueOf')
    }
}
