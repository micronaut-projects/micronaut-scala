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
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec

/**
 * {@code withTypeArguments} and {@code overrides}/{@code hides} were stubs -- the first
 * returned the receiver unchanged, the other two returned false unconditionally. Both are
 * consulted by Micronaut wherever generics are resolved and wherever an inherited
 * injection point has to be recognised as the same member.
 */
class ScalaGenericsAndOverridesSpec extends AbstractScalaTypeElementSpec {

    void 'withTypeArguments resolves the type arguments'() {
        given:
        def element = buildClassElement('test.Repo', '''
package test

import jakarta.inject.Singleton

@Singleton
class Repo[T] {
  def find(): T = null.asInstanceOf[T]
}
''')
        def stringElement = buildClassElement('test.Holder', '''
package test

import jakarta.inject.Singleton

@Singleton
class Holder
''')

        when:
        def resolved = element.withTypeArguments(['T': stringElement])

        then: 'the copy reports the substitution, and is not the original'
        !resolved.is(element)
        resolved.getTypeArguments()['T'].name == 'test.Holder'

        and: 'the original is untouched'
        element.getTypeArguments()['T'].name != 'test.Holder'

        and: 'members survive the copy'
        resolved.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())
                .any { it.name == 'find' }
    }

    void 'withArrayDimensions keeps the declared members'() {
        given:
        def element = buildClassElement('test.Target', '''
package test

import jakarta.inject.Singleton

@Singleton
class Target {
  def compute(): Int = 1
}
''')

        when:
        def array = element.withArrayDimensions(1)

        then:
        array.getArrayDimensions() == 1
        array.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())
                .any { it.name == 'compute' }
    }

    private static final String INHERITANCE_SOURCE = '''
package test

import jakarta.inject.Singleton

class Parent {
  def compute(value: Int): Int = value
  def other(): Int = 0
}

@Singleton
class Child extends Parent {
  override def compute(value: Int): Int = value + 1
}
'''

    void 'an overriding method reports that it overrides the parent'() {
        given: 'the parent is read from its own element -- an overridden method is de-duplicated out of the child\'s inherited members'
        def child = buildClassElement('test.Child', INHERITANCE_SOURCE)
        def parent = buildClassElement('test.Parent', INHERITANCE_SOURCE)
        def declared = { it, name -> it.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared()).find { m -> m.name == name } }
        def childCompute = declared(child, 'compute')
        def parentCompute = declared(parent, 'compute')
        def parentOther = declared(parent, 'other')

        expect: 'the override is recognised'
        childCompute != null
        parentCompute != null
        childCompute.overrides(parentCompute)

        and: 'a method is not an override of itself'
        !childCompute.overrides(childCompute)

        and: 'a method with a different name is not overridden'
        parentOther != null
        !childCompute.overrides(parentOther)

        and: 'overriding is directional -- the parent does not override the child'
        !parentCompute.overrides(childCompute)
    }

    void 'a method overrides an inherited one whose parameter is a type variable'() {
        given:
        def element = buildClassElement('test.Books', '''
package test

class Book

trait Repo[E, ID]:
  def findById(id: ID): E
  def save[S <: E](entity: S): S
  def saveAll(entities: Array[E]): Unit
  def count(id: ID): Int
  def find(id: ID): E

trait Bounded[T <: Number, B] extends Repo[B, T]:
  override def count(id: T): Int

trait Books extends Bounded[java.lang.Long, Book]:
  override def findById(id: java.lang.Long): Book
  override def save[S <: Book](entity: S): S
  override def saveAll(entities: Array[Book]): Unit
  def find(id: String): Book
''')
        def all = element.getEnclosedElements(ElementQuery.ALL_METHODS.includeOverriddenMethods())
        def method = { String type, String name -> all.find { it.name == name && it.declaringType.name == "test.$type" } }

        expect:
        method('Books', 'findById').overrides(method('Repo', 'findById'))
        method('Books', 'save').overrides(method('Repo', 'save'))
        method('Books', 'saveAll').overrides(method('Repo', 'saveAll'))
        method('Bounded', 'count').overrides(method('Repo', 'count'))

        and: 'the types are what the methods compile to, and the generic ones what they mean'
        !method('Repo', 'saveAll').parameters[0].type.array
        method('Repo', 'saveAll').parameters[0].type.name == 'java.lang.Object'
        method('Repo', 'saveAll').parameters[0].genericType.array
        method('Repo', 'saveAll').parameters[0].genericType.name == 'test.Book'

        and: 'not the other way round, and an overload is not an override'
        !method('Repo', 'findById').overrides(method('Books', 'findById'))
        !method('Books', 'find').overrides(method('Repo', 'find'))
    }

    void 'an override of a generic method is called through the type it is inherited from'() {
        given: 'advice which answers with the annotation of the method it is called for'
        def context = buildContext('''
package test

import io.micronaut.aop.Introduction
import io.micronaut.aop.MethodInterceptor
import io.micronaut.aop.MethodInvocationContext
import io.micronaut.context.annotation.Type
import jakarta.inject.Named
import jakarta.inject.Singleton
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import scala.annotation.StaticAnnotation

class Item(val name: String)

@Singleton
class RepoAdvice extends MethodInterceptor[AnyRef, Object]:
  override def intercept(context: MethodInvocationContext[AnyRef, Object]): Object =
    val name = context.stringValue(classOf[Named]).orElse("missing")
    if context.getMethodName == "next" then java.lang.Long.valueOf(context.getParameterValues()(0).asInstanceOf[java.lang.Long] + 1)
    else if context.getMethodName == "saveAll" then Array(Item(name))
    else Item(name)

@Introduction
@Type(Array(classOf[RepoAdvice]))
@Retention(RetentionPolicy.RUNTIME)
class RepoDef extends StaticAnnotation

trait Repo[E, ID]:
  def findById(id: ID): E
  def save[S <: E](entity: S): S
  def next(id: ID): ID
  def saveAll(entities: Array[E]): Array[E]
  def nested(entities: Array[Array[E]]): E
  def bounded[S <: Item](entities: Array[S]): E

@RepoDef
trait Items extends Repo[Item, Long]:
  @Named("by id")
  override def findById(id: Long): Item
  @Named("saved")
  override def save[S <: Item](entity: S): S
  override def next(id: Long): Long
  @Named("saved all")
  override def saveAll(entities: Array[Item]): Array[Item]
  @Named("nested")
  override def nested(entities: Array[Array[Item]]): Item

@RepoDef
trait Overloaded extends Repo[Item, java.lang.Long]:
  @Named("overload")
  def findById(id: Long): Item
  @Named("by id")
  override def findById(id: java.lang.Long): Item
  @Named("overload")
  def save(entity: Item): Item

@RepoDef
trait Implemented extends Repo[Item, java.lang.Long]:
  override def findById(id: java.lang.Long): Item = Item("implemented")

@Singleton
class Caller(items: Items, overloaded: Overloaded, implemented: Implemented):
  private val repo: Repo[Item, Long] = items
  def direct(): String = items.findById(1L).name + ", " + items.save(Item("a")).name + ", " + items.next(1L)
  def inherited(): String = repo.findById(1L).name + ", " + repo.save(Item("a")).name + ", " + repo.next(1L)
  def arrays(): String =
    val item = Item("a")
    List(items.saveAll(Array(item)).head, repo.saveAll(Array(item)).head,
      items.nested(Array(Array(item))), repo.nested(Array(Array(item))), repo.bounded(Array(item))).map(_.name).mkString(", ")
  def arraysNotOverridden(): String = implemented.saveAll(Array(Item("a"))).head.name
  def besideOverloads(): String =
    val repo: Repo[Item, java.lang.Long] = overloaded
    repo.findById(1L).name + ", " + repo.save(Item("a")).name
  def implementedByTrait(): String =
    val repo: Repo[Item, java.lang.Long] = implemented
    implemented.findById(1L).name + ", " + repo.findById(1L).name
''')
        def caller = getBean(context, 'test.Caller')

        expect:
        caller.direct() == 'by id, saved, 2'
        caller.inherited() == 'by id, saved, 2'

        and: 'an array of a type variable, which Scala compiles to an Object, reaches the override as well'
        caller.arrays() == 'saved all, saved all, nested, nested, missing'
        caller.arraysNotOverridden() == 'missing'

        and: 'an overload is not taken for the override'
        caller.besideOverloads() == 'by id, missing'

        and: 'the advice answers for a method the trait implements, which has no bridge in the trait'
        caller.implementedByTrait() == 'implemented, missing'

        cleanup:
        context?.close()
    }

    void 'a different parameter signature is not an override'() {
        given:
        def element = buildClassElement('test.Child', '''
package test

import jakarta.inject.Singleton

class Parent {
  def compute(value: Int): Int = value
}

@Singleton
class Child extends Parent {
  def compute(value: String): Int = value.length
}
''')
        def all = element.getEnclosedElements(ElementQuery.ALL_METHODS)
        def childCompute = all.find {
            it.name == 'compute' && it.declaringType.name == 'test.Child'
        }
        def parentCompute = all.find {
            it.name == 'compute' && it.declaringType.name == 'test.Parent'
        }

        expect:
        childCompute != null
        parentCompute != null
        !childCompute.overrides(parentCompute)
    }
}
