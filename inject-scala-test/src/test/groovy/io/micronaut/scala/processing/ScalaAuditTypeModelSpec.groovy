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

import io.micronaut.inject.ast.GenericPlaceholderElement
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec

/**
 * Members and types as the class file has them: what javac's model would report for the same
 * bytecode, for the Scala shapes that have no Java spelling.
 */
class ScalaAuditTypeModelSpec extends AbstractScalaTypeElementSpec {

    void 'an opaque type is modelled as the type it stands for'() {
        given:
        def element = buildClassElement('probe.Target', '''
package probe

object Ids:
  opaque type Id = String
  def of(s: String): Id = s

class Target:
  def id(x: Ids.Id): Ids.Id = x
  def ids(): java.util.List[Ids.Id] = null
''')

        when:
        def id = element.findMethod('id').get()

        then: 'def id(x: Id): Id compiles to String id(String); outside its scope the type read as scala.Any'
        id.parameters[0].type.name == 'java.lang.String'
        id.returnType.name == 'java.lang.String'
        element.findMethod('ids').get().genericReturnType.typeArguments['E'].name == 'java.lang.String'
    }

    void 'a nullable array is nullable'() {
        given:
        def element = buildClassElement('probe.Target', '''
package probe

class Target:
  def maybe(): Array[String] | Null = null
  def plain(): Array[String] = Array()
''')

        when:
        def maybe = element.findMethod('maybe').get()

        then:
        maybe.returnType.name == 'java.lang.String'
        maybe.returnType.isArray()
        maybe.isNullable()
        !element.findMethod('plain').get().isNullable()
    }

    void 'an array intersection is the array it erases to'() {
        given:
        def element = buildClassElement('probe.Target', '''
package probe

class Target:
  def m(): Array[String] & java.io.Serializable = null
''')

        when:
        def returnType = element.findMethod('m').get().returnType

        then: 'the erasure is the JVM array type itself, which was read as scala.Array with no dimensions'
        returnType.name == 'java.lang.String'
        returnType.isArray()
        returnType.arrayDimensions == 1
    }

    void 'a trait is abstract'() {
        given:
        def element = buildClassElement('probe.Api', '''
package probe

trait Api:
  def hello(): String
''')

        expect: 'as javac reports an interface'
        element.isAbstract()
        element.isInterface()
    }

    void 'only a field the class file has is a field, and a val field is final'() {
        given:
        def element = buildClassElement('probe.Target', '''
package probe

abstract class Target:
  object Nested
  val abstractVal: Int
  lazy val lazyVal: String = "x"
  val plain: String = "p"
  var mutable: String = "m"
''')

        expect: 'a nested object, an abstract val and a lazy val have no field named for them'
        element.getFields()*.name.sort() == ['mutable', 'plain']

        and: 'val plain compiles to private final String plain'
        element.findField('plain').get().isFinal()
        !element.findField('mutable').get().isFinal()
    }

    void 'every bound of a type parameter is reported'() {
        given:
        def element = buildClassElement('probe.Target', '''
package probe

class Target[T <: Number & Comparable[T]]
''')

        when:
        def bounds = ((GenericPlaceholderElement) element.getDeclaredGenericPlaceholders()[0]).getBounds()

        then: 'as <T extends Number & Comparable<T>> is; only the first was kept'
        bounds*.name == ['java.lang.Number', 'java.lang.Comparable']
        element.getDeclaredGenericPlaceholders()[0].name == 'java.lang.Number'
    }

    void 'an operator method is named as the class file names it'() {
        given:
        def context = buildContext('''
package test

import io.micronaut.context.annotation.Executable
import jakarta.inject.Singleton

@Singleton
@Executable
class Calc:
  def +(x: Int): Int = x + 1
  def `my-name`(): String = "n"
''', false)
        def type = context.classLoader.loadClass('test.Calc')
        def definition = context.getBeanDefinition(type)
        def bean = context.getBean(type)

        expect: 'invoking the method modelled as + failed with a NoSuchMethodError'
        definition.executableMethods*.methodName.containsAll(['$plus', 'my$minusname'])
        definition.findMethod('$plus', int).get().invoke(bean, 1) == 2
        definition.findMethod('my$minusname').get().invoke(bean) == 'n'

        cleanup:
        context?.close()
    }

    void 'a setter whose parameter is not the getter type does not make a property'() {
        given:
        def introspection = buildBeanIntrospection('probe.Target', '''
package probe

import io.micronaut.core.annotation.Introspected

@Introspected
class Target:
  private var store: Array[Int] = Array()
  def xs: Array[Int] = store
  def xs_=(v: Int): Unit = store = Array(v)
  def name: String = "n"
  def name_=(v: String): Unit = ()
''')

        expect: 'an Array[Int] getter and an Int setter share the name int and nothing else'
        !introspection.getProperty('xs').isPresent()
        introspection.getProperty('name').isPresent()
        !introspection.getProperty('name').get().isReadOnly()
    }
}
