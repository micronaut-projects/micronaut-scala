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

import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.WildcardElement
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec

/**
 * Some Scala types are not JVM types. A union other than {@code A | Null}, an intersection,
 * and {@code Any} all compile to something else, and the model reported the source type:
 * {@code scala.Matchable} for a union and {@code scala.Any} for {@code Any}, neither of
 * which is a loadable class, and for an intersection the string
 * {@code "probe.Alpha & probe.Beta"}, which is not a class name at all. A bean definition
 * written from that names types no bytecode carries.
 *
 * <p>The expected values here are what {@code javap} reports for the same declarations
 * compiled by dotty 3.10.0.</p>
 */
class ScalaTypeErasureSpec extends AbstractScalaTypeElementSpec {

    private Map returnTypes(String body) {
        def element = buildClassElement('probe.Holder', """
package probe

import jakarta.inject.Singleton

trait Alpha { def a(): String }
trait Beta extends Alpha { def b(): String }

@Singleton
class Holder {
${body}
}
""")
        element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())
                .collectEntries { [it.name, it.getReturnType()] }
    }

    void 'a union erases to the type the JVM signature names'() {
        when:
        def types = returnTypes('''  def unrelated(): String | Int = "x"
  def related(): String | CharSequence = "x"''')

        then: 'javap: java.lang.Object union(); java.lang.CharSequence unionRelated();'
        types.unrelated.getName() == 'java.lang.Object'
        types.related.getName() == 'java.lang.CharSequence'
    }

    void 'an intersection erases to its dominant parent'() {
        when:
        def types = returnTypes('  def both(): Beta & Alpha = null')

        then: 'javap: probe.Beta both() -- and never a name containing an ampersand'
        types.both.getName() == 'probe.Beta'
        !types.both.getName().contains('&')
    }

    void 'Any and AnyVal are java.lang.Object'() {
        when:
        def types = returnTypes('''  def any(): Any = null
  def anyRef(): AnyRef = null
  def anyVal(): AnyVal = 1''')

        then:
        types.any.getName() == 'java.lang.Object'
        types.anyRef.getName() == 'java.lang.Object'
        types.anyVal.getName() == 'java.lang.Object'
    }

    void 'a union with Null is still a nullable type, not Object'() {
        when: 'this is the one union the model reads rather than erases'
        def types = returnTypes('  def maybe(): String | Null = null')

        then:
        types.maybe.getName() == 'java.lang.String'
    }

    void 'a wildcard is still a wildcard'() {
        when: 'an unbounded wildcard is Nothing .. Any, so it must not be read as Any'
        def element = buildClassElement('probe.Holder', '''
package probe

import jakarta.inject.Singleton

@Singleton
class Holder {
  def values(): java.util.List[?] = null
}
''')
        def argument = element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())
                .find { it.name == 'values' }
                .getReturnType()
                .getFirstTypeArgument()
                .get()

        then:
        argument instanceof WildcardElement
    }

    void 'a type argument says whether it was Unit or java.lang.Void'() {
        given:
        def unit = 'io.micronaut.scala.annotation.ScalaUnit'

        when: 'both are reported as Void, by which Core knows a result without a value'
        def types = returnTypes('''  def unit(): scala.concurrent.Future[Unit] = null
  def void(): scala.concurrent.Future[Void] = null
  def nested(): List[scala.concurrent.Future[Unit]] = null
  def int(): scala.concurrent.Future[Int] = null''')
        def argument = { type -> type.getFirstTypeArgument().get() }

        then:
        argument(types.unit).getName() == 'java.lang.Void'
        argument(types.unit).hasAnnotation(unit)
        argument(types.void).getName() == 'java.lang.Void'
        !argument(types.void).hasAnnotation(unit)
        argument(argument(types.nested)).hasAnnotation(unit)
        !argument(types.int).hasAnnotation(unit)
    }

    void 'Nothing and Null are the classes that stand for them in the bytecode'() {
        when: 'neither has a class file of its own, so a definition that names one cannot be loaded'
        def context = buildContext('''
package probe

import io.micronaut.context.annotation.Executable
import jakarta.inject.Singleton
import scala.concurrent.Future

@Singleton
class Bottoms {
  @Executable def never(): Nothing = throw IllegalStateException("never")
  @Executable def onlyNull(): Null = null
  @Executable def takesNull(value: Null): String = "taken"
  @Executable def future(): Future[Nothing] = Future.never
  @Executable def list(): List[Null] = Nil
  @Executable def array(): Array[Nothing] = null
  @Executable def nested(): Array[Future[Nothing]] = null
  @Executable def either(): Either[String, Nothing] = Left("left")
}
''')
        def definition = getBeanDefinition(context, 'probe.Bottoms')
        def methods = definition.executableMethods.collectEntries { [it.methodName, it] }
        def bean = getBean(context, 'probe.Bottoms')

        then: 'the model agrees with the signatures of the class'
        methods.never.returnType.type.name == 'scala.runtime.Nothing$'
        methods.onlyNull.returnType.type.name == 'scala.runtime.Null$'
        methods.takesNull.argumentTypes*.name == ['scala.runtime.Null$']
        methods.array.returnType.type.componentType.name == 'scala.runtime.Nothing$'
        methods.future.returnType.asArgument().typeParameters*.type*.name == ['scala.runtime.Nothing$']
        methods.list.returnType.asArgument().typeParameters*.type*.name == ['scala.runtime.Null$']
        methods.nested.returnType.type.componentType == scala.concurrent.Future
        methods.either.returnType.asArgument().typeParameters*.type*.name == ['java.lang.String', 'scala.runtime.Nothing$']

        and: 'and the methods can be called'
        methods.either.invoke(bean).left().get() == 'left'
        methods.takesNull.invoke(bean, [null] as Object[]) == 'taken'
        methods.onlyNull.invoke(bean) == null

        when:
        methods.never.invoke(bean)

        then:
        def e = thrown(IllegalStateException)
        e.message == 'never'

        cleanup:
        context?.close()
    }
}
