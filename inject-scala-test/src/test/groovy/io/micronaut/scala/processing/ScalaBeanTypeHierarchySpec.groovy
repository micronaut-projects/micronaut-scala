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

import io.micronaut.core.type.TypeHierarchies
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec

import java.util.function.Supplier

/**
 * The type hierarchy an introspection records with {@code @Introspected(hierarchy = true)}.
 *
 * <p>Answers {@code BeanTypeHierarchySpec} of the Java and Kotlin modules.</p>
 */
class ScalaBeanTypeHierarchySpec extends AbstractScalaTypeElementSpec {

    void 'an introspection describes the hierarchy of its type when asked to'() {
        given:
        def introspection = buildBeanIntrospection('test.Child', '''
package test

import io.micronaut.context.annotation.Executable
import io.micronaut.core.annotation.Introspected

trait Named:
  def name(): String

trait Titled extends Named:
  def title(): String

abstract class Base[T] extends Named with java.io.Serializable:
  @Executable
  def name(): String = "base"
  @Executable
  def value(input: T): T

@Introspected(hierarchy = true)
class Child extends Base[String] with Titled:
  def title(): String = "title"
  @Executable
  def value(input: String): String = input
  @Executable
  def own(ints: Array[Int]): Unit = ()
''')
        def hierarchy = introspection.typeHierarchy.orElseThrow()
        def child = introspection.beanType
        def (base, named, titled) = ['Base', 'Named', 'Titled'].collect { child.classLoader.loadClass("test.$it") }
        def methods = introspection.beanMethods.collectEntries { [it.name, it] }

        expect:
        hierarchy.types == [child, base, named, Serializable, titled]
        hierarchy.getSuperclass(child).get() == base
        hierarchy.getSuperclass(base).get() == Object
        !hierarchy.getSuperclass(named).present
        hierarchy.getInterfaces(child) == [titled]
        hierarchy.getInterfaces(base) == [named, Serializable]
        hierarchy.getInterfaces(titled) == [named]
        hierarchy.isDeclared(methods.value)
        hierarchy.isDeclared(methods.own)
        !hierarchy.isDeclared(methods.name)
        hierarchy.getDeclaringTypes(methods.value) == [child, base]
        hierarchy.getDeclaringTypes(methods.own) == [child]
        hierarchy.getDeclaringTypes(methods.name) == [base, named]
    }

    void 'an inherited method lists a trait the introspected type introduces'() {
        given:
        def introspection = buildBeanIntrospection('test.Child', '''
package test

import io.micronaut.context.annotation.Executable
import io.micronaut.core.annotation.Introspected

trait Deep:
  def run(): String

trait Contract:
  def run(): String

class Parent extends Deep:
  @Executable
  def run(): String = "parent"

@Introspected(hierarchy = true)
class Child extends Parent with Contract
''')
        def hierarchy = introspection.typeHierarchy.orElseThrow()
        def (parent, deep, contract) = ['Parent', 'Deep', 'Contract'].collect { introspection.beanType.classLoader.loadClass("test.$it") }
        def run = introspection.beanMethods.find { it.name == 'run' }

        expect:
        hierarchy.types == [introspection.beanType, parent, deep, contract]
        hierarchy.getDeclaringTypes(run) == [parent, contract, deep]
        !hierarchy.isDeclared(run)
    }

    void 'an introspection does not describe the hierarchy by default'() {
        expect:
        !buildBeanIntrospection('test.Plain', '''
package test

import io.micronaut.core.annotation.Introspected

@Introspected
class Plain extends Runnable:
  def run(): Unit = ()
''').typeHierarchy.present
    }

    void 'the generic hierarchy of the introspected type is recorded beside the introspection'() {
        given:
        def introspection = buildBeanIntrospection('test.Child', '''
package test

import io.micronaut.core.annotation.Introspected
import java.util.function.Supplier

abstract class Base[T] extends Supplier[T]

@Introspected(hierarchy = true)
class Child[T <: Number] extends Base[T] with Comparable[Child[T]]:
  def get(): T = throw UnsupportedOperationException()
  def compareTo(other: Child[T]): Int = 0
''')
        def hierarchy = introspection.typeHierarchy.orElseThrow()
        TypeHierarchies.invalidate()
        def record = hierarchy.genericHierarchy.orElseThrow()
        def base = introspection.beanType.classLoader.loadClass('test.Base')

        expect: 'the record is found through the service entries of the compiled classes'
        record.type == introspection.beanType
        record.typeVariables*.name == ['T']
        record.typeVariables[0].type == Number
        record.genericSuperclass.get().type == base
        record.genericSuperclass.get().typeParameters[0].isUnresolvedTypeVariable()
        record.genericInterfaces*.type == [Comparable]

        and: 'the closure keeps the variables of the type and the arguments of its super types'
        hierarchy.typeClosure*.type == [introspection.beanType, base, Supplier, Comparable, Object]
        hierarchy.typeClosure[1].typeParameters[0].isUnresolvedTypeVariable()
        hierarchy.typeClosure[2].typeParameters[0].isUnresolvedTypeVariable()
        hierarchy.typeClosure[3].typeParameters[0].type == introspection.beanType
    }
}
