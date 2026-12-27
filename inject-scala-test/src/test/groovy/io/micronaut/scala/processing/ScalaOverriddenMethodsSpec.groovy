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

import io.micronaut.context.annotation.Executable
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ConstructorElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.MethodElement
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import spock.lang.TempDir
import spock.lang.Unroll

import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path

/**
 * The methods a method overrides, as {@code MethodElement.getOverriddenMethods()} reports them.
 *
 * <p>Answers {@code test overridden methods} of {@code ClassElementSpec} in {@code inject-java}.</p>
 */
class ScalaOverriddenMethodsSpec extends AbstractScalaTypeElementSpec {

    @TempDir
    Path temporaryDirectory

    void 'a method reports the trait method it implements, with its annotations'() {
        given:
        def element = buildClassElement('test.Shelf', '''
package test

import io.micronaut.context.annotation.Executable
import jakarta.inject.Singleton
import jakarta.validation.constraints.{NotBlank, NotNull}

trait Contract:
  @Executable
  def shelf(@NotBlank limit: String, names: java.util.List[String @NotBlank]): String

@Singleton
class Shelf extends Contract:
  override def shelf(@NotNull first: String, all: java.util.List[String]): String = ""
''')
        def overridden = method(element, 'shelf').overriddenMethods

        expect:
        overridden*.declaringType*.name == ['test.Contract']
        overridden[0].declaringType.isInterface()
        overridden[0].owningType.name == 'test.Shelf'
        overridden[0].abstract
        overridden[0].declaredMetadata.hasDeclaredAnnotation(Executable)
        overridden[0].parameters*.name == ['limit', 'names']
        overridden[0].parameters[0].declaredMetadata.annotationNames.any { it.startsWith('jakarta.validation.constraints.NotBlank') }
        !overridden[0].parameters[0].declaredMetadata.annotationNames.any { it.startsWith('jakarta.validation.constraints.NotNull') }

        and: 'a method that overrides nothing more ends the chain'
        overridden[0].overriddenMethods.empty
    }

    void 'every declaration is reported once, least specific first'() {
        given:
        def element = buildClassElement('test.Bottom', '''
package test

trait Top:
  def run(): String
trait Left extends Top:
  override def run(): String = "left"
trait Right extends Top:
  override def run(): String = "right"
abstract class Middle extends Left with Right:
  override def run(): String = "middle"
class Bottom extends Middle with Top:
  override def run(): String = "bottom"
  def run(times: Int): String = ""
  def other(): String = ""
''')
        def overridden = method(element, 'run').overriddenMethods*.declaringType*.name

        expect:
        overridden == ['test.Top', 'test.Left', 'test.Right', 'test.Middle']

        and: 'an overload and a new method override nothing'
        element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared().named('run')).find { it.parameters.length == 1 }.overriddenMethods.empty
        method(element, 'other').overriddenMethods.empty
    }

    @Unroll
    void 'a generic method is reported with the types the class binds, for a #kind'() {
        given:
        def element = buildClassElement('test.Books', """
package test

class Book

trait Repo[E, ID]:
  def findById(id: ID): E
  def find(id: ID): E
  def saveAll(entities: java.util.List[E]): Unit

$kind Books extends Repo[Book, Long]:
  override def findById(id: Long): Book = null
  override def saveAll(entities: java.util.List[Book]): Unit = ()
  def find(id: String): Book = null
""")
        def findById = method(element, 'findById').overriddenMethods

        expect:
        findById*.declaringType*.name == ['test.Repo']
        findById[0].genericReturnType.name == 'test.Book'
        findById[0].returnType.name == 'java.lang.Object'
        method(element, 'saveAll').overriddenMethods[0].parameters[0].genericType.firstTypeArgument.get().name == 'test.Book'

        and: 'an overload is not an override'
        element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared().named('find')).every { it.overriddenMethods.empty }

        where:
        kind << ['abstract class', 'trait']
    }

    void 'an inherited method reports the methods it implements for the class it is inherited by'() {
        given:
        def element = buildClassElement('test.Child', '''
package test

trait Deep:
  def run(): String
trait Contract:
  def run(): String
trait Operation[T]:
  def apply(input: T): T
  def count(input: T): Int
class Parent extends Deep:
  override def run(): String = "parent"
  def apply(input: String): String = input
  def count(input: Int): Int = input
  def alone(): String = ""
class Child extends Parent with Contract with Operation[String]:
  def count(input: String): Int = 0
class Counting
''')
        def run = inherited(element, 'run')

        expect:
        run.declaringType.name == 'test.Parent'
        run.overriddenMethods*.declaringType*.name.toSorted() == ['test.Contract', 'test.Deep']
        inherited(element, 'apply').overriddenMethods*.declaringType*.name == ['test.Operation']
        inherited(element, 'alone').overriddenMethods.empty

        and: 'the overload of the parent does not implement the one the child does'
        element.getEnclosedElements(ElementQuery.ALL_METHODS.named('count')).collectEntries {
            [it.parameters[0].type.name, it.overriddenMethods*.declaringType*.name]
        } == [int: [], 'java.lang.String': ['test.Operation']]

        and: 'the parent itself knows nothing of the other trait'
        method(element.superType.get(), 'run').overriddenMethods*.declaringType*.name == ['test.Deep']
    }

    void 'an inherited method implements one whose type variable is bound to a primitive type'() {
        given:
        def element = buildClassElement('test.Child', '''
package test

trait Operation[T]:
  def apply(input: T): Unit
class Parent:
  def apply(input: Long): Unit = ()
class Child extends Parent with Operation[Long]
''')

        expect:
        inherited(element, 'apply').overriddenMethods*.declaringType*.name == ['test.Operation']
    }

    @Unroll
    void 'an inherited method taking a #parameter implements nothing of a trait bound to #bound'() {
        given: 'Scala keeps the two types apart, so the child has to implement the method itself'
        def element = buildClassElement('test.Child', """
package test

trait Operation[T]:
  def apply(input: T): Unit
class Parent:
  def apply(input: $parameter): Unit = ()
abstract class Child extends Parent with Operation[$bound]
""")
        def parentApply = element.getEnclosedElements(ElementQuery.ALL_METHODS.named('apply')).find { it.declaringType.name == 'test.Parent' }

        expect:
        parentApply.overriddenMethods.empty

        where:
        parameter        | bound
        'Long'           | 'java.lang.Long'
        'java.lang.Long' | 'Long'
        'java.util.List[String]' | 'java.util.List[Integer]'
        'java.util.List[Long]' | 'java.util.List[java.lang.Long]'
        'java.util.List[java.util.List[String]]' | 'java.util.List[java.util.List[Integer]]'
        'Array[java.util.List[String]]' | 'Array[java.util.List[Integer]]'
        'java.util.List[Number]' | 'java.util.List[? <: Number]'
        'java.util.List[? >: Number]' | 'java.util.List[? <: Number]'
        'java.util.List[? <: Integer]' | 'java.util.List[? <: Number]'
    }

    @Unroll
    void 'an inherited method taking a #type implements one of a trait bound to it'() {
        given:
        def element = buildClassElement('test.Child', """
package test

trait Operation[T]:
  def apply(input: T): Unit
class Parent:
  def apply(input: $type): Unit = ()
class Child extends Parent with Operation[$type]
""")

        expect:
        inherited(element, 'apply').overriddenMethods*.declaringType*.name == ['test.Operation']

        where:
        type << [
            'java.util.List[String]', 'java.util.List[Long]', 'java.util.Map[String, java.util.List[Integer]]',
            'java.util.List[?]', 'java.util.List[? <: Number]', 'java.util.List[? >: Integer]', 'Array[java.util.List[String]]', 'Array[Long]', 'Option[Int]'
        ]
    }

    @Unroll
    void 'type variables are told apart, though their bounds are the same, for one bound to #bound'() {
        given:
        def element = buildClassElement('test.Child', """
package test

trait Operation[T]:
  def apply(input: T): Unit
  def save[A, B](first: A, second: java.util.List[B]): Unit
class Parent[A <: Number, B <: Number]:
  def apply(input: A): Unit = ()
  def save[X, Y](first: X, second: java.util.List[Y]): Unit = ()
abstract class Child[C <: Number, D <: Number] extends Parent[C, D] with Operation[$bound]
""")
        def apply = element.getEnclosedElements(ElementQuery.ALL_METHODS.named('apply')).find { it.declaringType.name == 'test.Parent' }

        expect:
        apply.overriddenMethods*.declaringType*.name == overridden

        and: 'those of a method are the same by position'
        inherited(element, 'save').overriddenMethods*.declaringType*.name == ['test.Operation']

        where:
        bound    | overridden
        'C'      | ['test.Operation']
        'D'      | []
        'Number' | []
    }

    void 'a generic method implements one whose type parameters have the same bounds'() {
        given:
        def element = buildClassElement('test.Child', '''
package test

trait Contract[T]:
  def other[B <: CharSequence](value: B): Unit
  def same[B <: Comparable[B]](value: B): Unit
  def bound[B <: T](value: B): Unit
  def wider[B <: T](): Unit
class Parent:
  def other[A <: Number](value: A): Unit = ()
  def same[A <: Comparable[A]](value: A): Unit = ()
  def bound[A <: Number](value: A): Unit = ()
  def wider[A](): Unit = ()
abstract class Child extends Parent with Contract[Number]
''')
        def overridden = { String name ->
            element.getEnclosedElements(ElementQuery.ALL_METHODS.includeOverriddenMethods().named(name))
                .find { it.declaringType.name == 'test.Parent' }.overriddenMethods*.declaringType*.name
        }

        expect:
        overridden('other').empty
        overridden('same') == ['test.Contract']
        overridden('bound') == ['test.Contract']

        and: 'or wider ones, which accept every type the others do'
        overridden('wider') == ['test.Contract']
    }

    void 'an inherited method implements one whose signature uses the type parameter of the trait'() {
        given:
        def element = buildClassElement('test.Child', '''
package test

trait Contract[T]:
  def wildcard(input: java.util.List[? <: T]): Unit
  def nested[B <: T](input: java.util.List[B]): Unit
  var amount: T
class Parent:
  def wildcard(input: java.util.List[? <: Number]): Unit = ()
  def nested[A <: Number](input: java.util.List[A]): Unit = ()
  var amount: Number = 1
abstract class Child extends Parent with Contract[Number]
''')
        def ofParent = { String name ->
            element.getEnclosedElements(ElementQuery.ALL_METHODS.includeOverriddenMethods().named(name))
                .find { it.declaringType.name == 'test.Parent' }.overriddenMethods*.declaringType*.name
        }
        def amount = element.beanProperties.find { it.name == 'amount' }

        expect:
        ofParent('wildcard') == ['test.Contract']
        ofParent('nested') == ['test.Contract']
        amount.readMethod.get().overriddenMethods*.declaringType*.name == ['test.Contract']
        amount.writeMethod.get().overriddenMethods*.declaringType*.name == ['test.Contract']
    }

    void 'the trait mixed in last overrides the implementations of the others'() {
        given:
        def element = buildClassElement('test.Child', '''
package test

trait Base:
  def run(): String = "base"
trait Left extends Base:
  override def run(): String = "left"
trait Right extends Base:
  override def run(): String = "right"
class Child extends Left with Right
''')
        def runs = element.getEnclosedElements(ElementQuery.ALL_METHODS.includeOverriddenMethods().named('run'))
            .collectEntries { [it.declaringType.name, it.overriddenMethods*.declaringType*.name] }

        expect:
        runs == ['test.Base': [], 'test.Left': ['test.Base'], 'test.Right': ['test.Base', 'test.Left']]
    }

    void 'a Java class inherits a default method rather than one its superclass does not inherit'() {
        given:
        def element = buildClassElementAgainst([compileJava([
            'test/Contract.java': 'package test; public interface Contract { default String run() { return "contract"; } }',
            'other/Grandparent.java': 'package other; public class Grandparent { String run() { return "class"; } }',
            'test/Parent.java': 'package test; public class Parent extends other.Grandparent { }',
            'test/Child.java': 'package test; public class Child extends Parent implements Contract { }'
        ])], 'app.Bean', '''
package app

class Bean extends test.Child
''')

        expect:
        element.getEnclosedElements(ElementQuery.ALL_METHODS.named('run'))*.declaringType*.simpleName == ['Contract']
    }

    void 'a Java class inherits the method of its superclass rather than a default method'() {
        given:
        def element = buildClassElementAgainst([compileJava([
            'test/Contract.java': 'package test; public interface Contract { default String run() { return "contract"; } }',
            'test/Grandparent.java': "package test; public class Grandparent { ${declaring == 'Grandparent' ? method : ''} }",
            'test/Parent.java': "package test; public class Parent extends Grandparent { ${declaring == 'Parent' ? method : ''} }",
            'test/Child.java': 'package test; public class Child extends Parent implements Contract { }'
        ])], 'app.Bean', """
package app

class Bean extends test.Child
""")

        expect:
        element.getEnclosedElements(ElementQuery.ALL_METHODS.named('run'))*.declaringType*.simpleName == [declaring]
        element.getEnclosedElements(ElementQuery.ALL_METHODS.includeOverriddenMethods().named('run')).last().declaringType.simpleName == declaring

        where:
        declaring << ['Parent', 'Grandparent']
        method = 'public String run() { return "class"; }'
    }

    void 'a Java class inherits what its Scala superclass chose'() {
        given:
        def scala = precompile(ScalaCompiler.SourceFile.scala('test.Mixed', '''
package test

trait Contract:
  def run(): String = "contract"
class Parent extends Contract:
  override def run(): String = "class"
trait Right extends Contract:
  override def run(): String = "trait"
class Mixed extends Parent with Right
'''))
        def java = compileJava(['test/Child.java': 'package test; public class Child extends Mixed { }'], [scala])
        def element = buildClassElementAgainst([scala, java], 'app.Bean', '''
package app

class Bean extends test.Child
''')

        expect:
        element.getEnclosedElements(ElementQuery.ALL_METHODS.named('run'))*.declaringType*.simpleName == ['Right']
        element.getEnclosedElements(ElementQuery.ALL_METHODS.includeOverriddenMethods().named('run')).last().declaringType.simpleName == 'Right'
    }

    void 'a property has the accessor a Java class overrides, read through #type'() {
        given:
        def scala = precompile(ScalaCompiler.SourceFile.scala('test.Parent', '''
package test

class Parent:
  def label: String = "scala"
  def label_=(value: String): Unit = ()
  def written: String = "scala"
  def written_=(value: String): Unit = ()
'''))
        def java = compileJava(['test/Child.java': '''
package test;

public class Child extends Parent {
    @Deprecated @Override public String label() { return "java"; }
    @Deprecated @Override public void written_\$eq(String value) { }
}
'''], [scala])
        def element = buildClassElementAgainst([scala, java], 'app.Bean', '''
package app

class Bean extends test.Child
''')
        ClassElement owner = type == 'Bean' ? element : element.superType.get()
        def properties = owner.beanProperties.collectEntries { [it.name, it] }

        expect:
        with(properties.label) {
            readMethod.get().declaringType.simpleName == 'Child'
            readMethod.get().hasAnnotation(Deprecated)
            writeMethod.get().declaringType.simpleName == 'Parent'
        }
        with(properties.written) {
            readMethod.get().declaringType.simpleName == 'Parent'
            writeMethod.get().declaringType.simpleName == 'Child'
            writeMethod.get().hasAnnotation(Deprecated)
        }

        where:
        type << ['Bean', 'Child']
    }

    void 'an overload with another name in the class file overrides nothing'() {
        given:
        def element = buildClassElement('test.Child', '''
package test

import scala.annotation.targetName

class Parent:
  def consume(values: List[String]): Unit = ()
abstract class Child extends Parent:
  @targetName("consumeInts") def consume(values: List[Int]): Unit = ()
''')

        expect:
        element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared()).find { it.name.startsWith('consume') }.overriddenMethods.empty
    }

    void 'a class overrides the methods of Equals and Product, and none of Object'() {
        given:
        def element = buildClassElement('test.Item', '''
package test

class Item extends Equals:
  override def canEqual(other: Any): Boolean = true
  override def toString: String = "item"
''')
        def pair = buildClassElement('test.Pair', '''
package test

case class Pair(first: String):
  override def productPrefix: String = "pair"
''')

        expect:
        method(element, 'canEqual').overriddenMethods*.declaringType*.name == ['scala.Equals']
        method(element, 'toString').overriddenMethods.empty
        method(pair, 'productPrefix').overriddenMethods*.declaringType*.name == ['scala.Product']
    }

    void 'the methods a Java class inherits override each other by the rules of Java'() {
        given:
        def classes = compileJava([
            'a/Contract.java': '''package a;
public interface Contract {
    default void run() { }
    <T> void accept(T value);
    void raw(java.util.List<String> values);
    default void other(String value) { }
}''',
            'a/Parent.java': '''package a;
public class Parent {
    public void run() { }
    public void accept(Object value) { }
    public void raw(java.util.List values) { }
    public void other(Integer value) { }
}''',
            'a/Joined.java': 'package a; public class Joined extends Parent implements Contract { }',
            'a/Typed.java': 'package a; public interface Typed<P> { <T extends P> void accept(T value); <T> void take(T value); }',
            'a/Numbers.java': 'package a; public class Numbers { public void accept(Number value) { } public <T> void take(T value) { } }',
            'a/JoinedNumbers.java': 'package a; public class JoinedNumbers extends Numbers implements Typed<Number> { }',
            'a/OwnNumbers.java': 'package a; public class OwnNumbers implements Typed<Number> { public void accept(Number value) { } public <T> void take(T value) { } }',
            'a/Single.java': 'package a; public interface Single<P> { void accept(P value); }',
            'a/Lists.java': 'package a; public class Lists { public void accept(java.util.List<String> value) { } }',
            'a/Wild.java': 'package a; public class Wild { public void accept(java.util.List<?> value) { } }',
            'a/Raw.java': 'package a; public class Raw { public void accept(java.util.List value) { } }',
            'a/Arrays.java': 'package a; public class Arrays { public void accept(java.util.List[] value) { } }',
            'a/Outer.java': 'package a; public class Outer<T> { public class Inner { } public static class Nested { } }',
            'a/Inners.java': 'package a; public class Inners { public void accept(Outer<String>.Inner value) { } }',
            'a/RawInner.java': 'package a; public class RawInner { public void accept(Outer.Inner value) { } }',
            'a/OtherInners.java': 'package a; public abstract class OtherInners extends Inners implements Single<Outer<Integer>.Inner> { }',
            'a/SameInners.java': 'package a; public class SameInners extends Inners implements Single<Outer<String>.Inner> { }',
            'a/RawInners.java': 'package a; public class RawInners extends RawInner implements Single<Outer<Integer>.Inner> { }',
            'a/Bounded.java': 'package a; public interface Bounded<P> { <T extends P> void accept(T value); }',
            'a/Nests.java': 'package a; public class Nests { public void accept(Outer.Nested value) { } }',
            'a/NestedClass.java': 'package a; public class NestedClass extends Nests implements Bounded<Outer.Nested> { }',
            'a/OtherLists.java': 'package a; public abstract class OtherLists extends Lists implements Single<java.util.List<Integer>> { }',
            'a/SameLists.java': 'package a; public class SameLists extends Lists implements Single<java.util.List<String>> { }',
            'a/WildLists.java': 'package a; public abstract class WildLists extends Wild implements Single<java.util.List<Integer>> { }',
            'a/RawLists.java': 'package a; public class RawLists extends Raw implements Single<java.util.List<Integer>> { }',
            'a/RawArrays.java': 'package a; public class RawArrays extends Arrays implements Single<java.util.List<Integer>[]> { }',
            'a/Consumer.java': 'package a; public interface Consumer { void accept(Object value); <T> void take(T value); }'
        ])
        def element = buildClassElementAgainst([classes], 'test.Child', 'package test\nclass Child extends a.Joined')
        def overridden = { ClassElement type, String declaring, String name ->
            type.getEnclosedElements(ElementQuery.ALL_METHODS.named(name)).find { it.declaringType.name == declaring }
                .overriddenMethods*.declaringType*.name
        }

        expect:
        overridden(element, 'a.Parent', 'run') == ['a.Contract']
        overridden(element, 'a.Parent', 'accept') == ['a.Contract']
        overridden(element, 'a.Parent', 'raw') == ['a.Contract']
        overridden(element, 'a.Parent', 'other').empty

        when: 'the class binds the type a bound refers to, for which Scala wants an abstract subclass'
        def numbers = buildClassElementAgainst([classes], 'test.Child', 'package test\nabstract class Child extends a.JoinedNumbers')
        def own = buildClassElementAgainst([classes], 'test.Child', 'package test\nabstract class Child extends a.OwnNumbers')

        then:
        overridden(numbers, 'a.Numbers', 'accept') == ['a.Typed']
        overridden(numbers, 'a.Numbers', 'take') == ['a.Typed']
        overridden(own, 'a.OwnNumbers', 'accept') == ['a.Typed']
        method(own.superType.get(), 'accept').overriddenMethods*.declaringType*.name == ['a.Typed']

        when: 'the parameters are of generic types'
        def lists = ['OtherLists', 'SameLists', 'WildLists', 'RawLists', 'RawArrays',
                     'OtherInners', 'SameInners', 'RawInners', 'NestedClass'].collectEntries { String name ->
            def child = buildClassElementAgainst([classes], 'test.Child', "package test\nabstract class Child extends a.$name")
            def accept = child.getEnclosedElements(ElementQuery.ALL_METHODS.named('accept')).find { !it.declaringType.interface }
            [name, accept.overriddenMethods*.declaringType*.name]
        }

        then: 'a raw one stands for each of them'
        lists == [OtherLists: [], SameLists: ['a.Single'], WildLists: [], RawLists: ['a.Single'], RawArrays: ['a.Single'],
                  OtherInners: [], SameInners: ['a.Single'], RawInners: ['a.Single'], NestedClass: ['a.Bounded']]

        when: 'a Scala class joins the two, one in Scala and one in Java'
        def joined = buildClassElementAgainst([classes], 'test.Child', '''
package test

class Parent:
  def accept(value: AnyRef): Unit = ()
  def take[T](value: T): Unit = ()
class Child extends Parent with a.Consumer
''')

        then:
        overridden(joined, 'test.Parent', 'accept') == ['a.Consumer']
        overridden(joined, 'test.Parent', 'take') == ['a.Consumer']

        when: 'the class is the one in Java'
        def reversed = buildClassElementAgainst([classes], 'test.Child', '''
package test

trait Taking:
  def take[T](value: T): Unit
  def accept(value: Number): Unit
class Child extends a.Numbers with Taking
''')

        then:
        overridden(reversed, 'a.Numbers', 'take') == ['test.Taking']
        overridden(reversed, 'a.Numbers', 'accept') == ['test.Taking']
    }

    void 'a package-private method of another package is not overridden'() {
        given:
        def classes = compileJava([
            'a/Base.java': 'package a; public class Base { void run() { } void same() { } public void open() { } }',
            'b/Parent.java': 'package b; public class Parent extends a.Base { public void run() { } public void open() { } }',
            'a/Middle.java': 'package a; public class Middle extends Base { public void run() { } }',
            'c/Far.java': 'package c; public class Far extends a.Middle { public void run() { } }',
            'a/Near.java': 'package a; public class Near extends Base { public void same() { } }'
        ])
        def element = buildClassElementAgainst([classes], 'test.Child', 'package test\nclass Child extends b.Parent')
        def near = buildClassElementAgainst([classes], 'test.Child', 'package test\nclass Child extends a.Near')

        def far = buildClassElementAgainst([classes], 'test.Child', 'package test\nclass Child extends c.Far:\n  override def run(): Unit = ()')

        expect: 'unless an override of its own package widens it'
        method(far, 'run').overriddenMethods*.declaringType*.name == ['a.Base', 'a.Middle', 'c.Far']
        inherited(element, 'run').declaringType.name == 'b.Parent'
        inherited(element, 'run').overriddenMethods.empty
        inherited(element, 'open').overriddenMethods*.declaringType*.name == ['a.Base']
        inherited(near, 'same').overriddenMethods*.declaringType*.name == ['a.Base']
    }

    void 'the type parameter of a method is its own, though the class has one of the same name'() {
        given:
        def element = buildClassElement('test.Child', '''
package test

trait Repo[T]:
  def echo[T](value: T): T
  def first[T](value: T): T = value
  def item(value: T): T
class Child extends Repo[String]:
  override def echo[A](value: A): A = value
  override def item(value: String): String = value
''')
        def echo = method(element, 'echo').overriddenMethods.first()
        def first = inherited(element, 'first')

        expect:
        [echo, first].every {
            it.genericReturnType.name == 'java.lang.Object' && it.genericReturnType.genericPlaceholder &&
                it.parameters[0].genericType.name == 'java.lang.Object' && it.parameters[0].genericType.genericPlaceholder
        }
        method(element, 'item').overriddenMethods.first().parameters[0].genericType.name == 'java.lang.String'
    }

    void 'an inherited method implements one bound to a wrapper type, and a generic one'() {
        given:
        def element = buildClassElement('test.Child', '''
package test

trait Operation[T]:
  def apply(input: T): Unit
  def save[S](input: S, all: Array[T]): Unit
class Parent:
  def apply(input: java.lang.Long): Unit = ()
  def save[S](input: S, all: Array[java.lang.Long]): Unit = ()
class Child extends Parent with Operation[java.lang.Long]
''')

        expect:
        inherited(element, 'apply').overriddenMethods*.declaringType*.name == ['test.Operation']
        inherited(element, 'save').overriddenMethods*.declaringType*.name == ['test.Operation']
    }

    void 'accessors report the ones they override'() {
        given:
        def element = buildClassElement('test.Item', '''
package test

trait Titled:
  def title: String
  var pages: Int
  val year: Int = 2026
  def size: Int = 0
  def size_=(value: Int): Unit = ()
class Item(val title: String) extends Titled:
  var pages: Int = 0
  override val year: Int = 2027
  override def size: Int = 1
  override def size_=(value: Int): Unit = ()
''')
        def property = { String name -> element.beanProperties.find { it.name == name } }

        expect:
        property('title').readMethod.get().overriddenMethods*.declaringType*.name == ['test.Titled']
        property('pages').readMethod.get().overriddenMethods*.declaringType*.name == ['test.Titled']
        property('pages').writeMethod.get().overriddenMethods*.declaringType*.name == ['test.Titled']
        property('year').readMethod.get().overriddenMethods*.declaringType*.name == ['test.Titled']

        and: 'a pair of methods, which is among both the methods and the properties, once'
        method(element, 'size').overriddenMethods*.declaringType*.name == ['test.Titled']
        property('size').writeMethod.get().overriddenMethods*.declaringType*.name == ['test.Titled']
    }

    void 'the methods of classes read from the classpath report them too'() {
        given:
        def element = buildClassElement('test.Tasks', '''
package test

abstract class Tasks extends java.util.ArrayList[String] with Runnable:
  override def run(): Unit = ()
''')
        def add = element.getEnclosedElements(ElementQuery.ALL_METHODS.named('add')).find { it.parameters.length == 1 }

        expect:
        method(element, 'run').overriddenMethods*.declaringType*.name == ['java.lang.Runnable']
        add.declaringType.name == 'java.util.ArrayList'
        add.overriddenMethods*.declaringType*.name.containsAll(['java.util.AbstractList', 'java.util.List', 'java.util.Collection'])
        add.overriddenMethods.find { it.declaringType.name == 'java.util.List' }.parameters[0].genericType.name == 'java.lang.String'
    }

    void 'constructors, private and static methods override nothing'() {
        given:
        def element = buildClassElement('test.Child', '''
package test

class Parent(name: String):
  private def hidden(): Unit = ()
class Child(name: String) extends Parent(name):
  private def hidden(): Unit = ()
''')

        expect:
        (element.primaryConstructor.get() as ConstructorElement).overriddenMethods.empty
        element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared().named('hidden')).every { it.overriddenMethods.empty }
    }

    private Path compileJava(Map<String, String> sources, List<Path> libraries = []) {
        List<String> files = sources.collect { name, source ->
            Path file = temporaryDirectory.resolve('src').resolve(name)
            Files.createDirectories(file.parent)
            Files.writeString(file, source).toString()
        }
        Path classes = Files.createDirectories(temporaryDirectory.resolve('classes'))
        assert ToolProvider.systemJavaCompiler.run(null, null, null, (['-d', classes.toString(), '-cp', (libraries + [System.getProperty('java.class.path')]).join(File.pathSeparator)] + files) as String[]) == 0
        return classes
    }

    private static MethodElement method(ClassElement element, String name) {
        element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared().named(name)).find { it.parameters.length != 1 || name != 'run' }
    }

    private static MethodElement inherited(ClassElement element, String name) {
        element.getEnclosedElements(ElementQuery.ALL_METHODS.named(name)).first()
    }
}
