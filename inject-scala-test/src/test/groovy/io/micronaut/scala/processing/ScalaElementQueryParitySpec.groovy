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

import io.micronaut.inject.ast.ConstructorElement
import io.micronaut.inject.ast.ElementModifier
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.PropertyElement
import io.micronaut.inject.ast.PropertyElementQuery
import io.micronaut.scala.processing.fixtures.ExternalTagged
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler

/**
 * {@code ElementQuery} parity, ported from the Java module's
 * {@code io.micronaut.visitors.ClassElementSpec} -- "find matching methods", "find matching
 * constructors" and "find enum fields" -- asking the same questions of the equivalent Scala
 * shapes.
 *
 * <p>Where Scala answers differently the difference is stated in the feature, because it is
 * the language and not the adapter: Scala has no package-private members and no statics on a
 * class, {@code protected} compiles to public, and a {@code val}/{@code var} is a private
 * field behind accessors rather than an accessible field.</p>
 */
class ScalaElementQueryParitySpec extends AbstractScalaTypeElementSpec {

    private static final String HIERARCHY = '''
package elementquery

trait SomeInt {
  def itfeMethod(): Boolean = true
  def publicMethod(): Boolean
}

trait AnotherInterface {
  def publicMethod(): Boolean
}

class SuperType {
  var s1: Boolean = false
  private var s2: Boolean = false
  private def privateMethod(): Boolean = true
  def publicMethod(): Boolean = true
  def otherSuper(): Boolean = true
}

class Test extends SuperType with AnotherInterface with SomeInt {
  var t1: Boolean = false
  private var t2: Boolean = false
  private def privateMethod2(): Boolean = true
  override def publicMethod(): Boolean = true
}
'''

    void 'ALL_METHODS returns inherited and inaccessible methods but not overridden ones'() {
        given:
        def element = buildClassElement('elementquery.Test', HIERARCHY)

        when:
        def all = element.getEnclosedElements(ElementQuery.ALL_METHODS)

        then: 'a private method of the supertype is still reported, as in Java'
        all*.name.sort() == ['itfeMethod', 'otherSuper', 'privateMethod', 'privateMethod2', 'publicMethod']

        and: 'the overriding declaration is the one that wins'
        all.find { it.name == 'publicMethod' }.declaringType.simpleName == 'Test'
        all.find { it.name == 'otherSuper' }.declaringType.simpleName == 'SuperType'
        all.find { it.name == 'itfeMethod' }.declaringType.simpleName == 'SomeInt'

        and: 'property accessors are properties, not methods'
        !all*.name.contains('s1')
        !all*.name.contains('t1')
    }

    void 'onlyDeclared stops at the class itself'() {
        given:
        def element = buildClassElement('elementquery.Test', HIERARCHY)

        expect:
        element.getEnclosedElements(ElementQuery.of(MethodElement).onlyDeclared())*.name.sort() ==
                ['privateMethod2', 'publicMethod']
    }

    void 'onlyAccessible excludes what would need reflection'() {
        given:
        def element = buildClassElement('elementquery.Test', HIERARCHY)

        expect: 'Java also reports packagePrivateMethod and staticMethod here; Scala has neither'
        element.getEnclosedElements(ElementQuery.of(MethodElement).onlyAccessible())*.name.sort() ==
                ['itfeMethod', 'otherSuper', 'publicMethod']
    }

    void 'includeOverriddenMethods reports every declaration'() {
        given:
        def element = buildClassElement('elementquery.Child', '''
package elementquery

class Parent {
  def shared(): String = "p"
}

class Child extends Parent {
  override def shared(): String = "c"
}
''')

        when:
        def overriding = element.getEnclosedElements(ElementQuery.ALL_METHODS)
        def all = element.getEnclosedElements(ElementQuery.ALL_METHODS.includeOverriddenMethods())

        then: 'without the flag the overridden declaration is hidden'
        overriding*.declaringType*.simpleName == ['Child']

        and: 'with it, both declarations are returned, the overridden one first as in Java'
        all*.declaringType*.simpleName == ['Parent', 'Child']
    }

    void 'a property whose getter alone is overridden keeps the setter it inherits, precompiled: #precompiled'() {
        given:
        def sources = '''
package test

import io.micronaut.core.annotation.Introspected

trait Named:
  private var stored: String = "base"
  def label: String = stored
  def label_=(value: String): Unit = stored = value
  def size: CharSequence = "1"
  def size_=(value: CharSequence): Unit = ()

trait Fixed extends Named:
  override val label: String = "fixed"
  override val size: String = "2"
'''
        def child = '''
@Introspected
class Child extends Fixed

@Introspected
class Own extends Named:
  override val label: String = "own"
'''
        def element = precompiled
            ? buildClassElementAgainst([precompile(ScalaCompiler.SourceFile.scala('test.Named', sources))], "app.$name", "package app\n\nimport test.*\nimport io.micronaut.core.annotation.Introspected\n$child")
            : buildClassElement("test.$name", "$sources\n$child")

        when:
        def property = element.beanProperties.find { it.name == 'label' }
        def queried = element.getEnclosedElements(ElementQuery.of(PropertyElement).named('label')).first()

        then:
        [property, queried]*.readMethod*.get()*.declaringType*.simpleName == [reader] * 2
        [property, queried]*.writeMethod*.get()*.declaringType*.simpleName == ['Named'] * 2
        [property, queried]*.writeMember*.present == [true] * 2

        and: 'a setter of another type is not the one of the property'
        name == 'Own' || element.beanProperties.find { it.name == 'size' }.writeMethod.empty

        when:
        property.annotate('test.Mark')

        then:
        element.getBeanProperties(PropertyElementQuery.of(element)).find { it.name == 'label' }.hasAnnotation('test.Mark')

        where:
        [[name, reader], precompiled] << [[['Child', 'Fixed'], ['Own', 'Own']], [true, false]].combinations()
    }

    void 'the setter of a generic supertype is that of the overridden property when it takes its type'() {
        given:
        def element = buildClassElement('test.Child', '''
package test

trait Named[T]:
  def label: T
  def label_=(value: T): Unit = ()
  def other: T
  def other_=(value: T): Unit = ()
  def items: List[CharSequence] = Nil
  def items_=(value: List[CharSequence]): Unit = ()
  def number: String = ""
  def number_=(value: Int): Unit = ()
  val counted: String = ""
  def counted_=(value: Int): Unit = ()
  val hidden: String = ""
  private def hidden_=(value: String): Unit = ()
  def lower: java.util.List[? >: String] = null
  def lower_=(value: java.util.List[? >: String]): Unit = ()
  def narrowed: CharSequence = ""
  def narrowed_=(value: CharSequence): Unit = ()
  def overloaded: String = ""
  def overloaded_=(value: String): Unit = ()
  def written: String = ""
  def written_=(value: String): Unit = ()

class Child extends Named[String]:
  override val lower: java.util.List[? >: CharSequence] = null
  def written_=(value: Int): Unit = ()
  override val overloaded: String = "own"
  override val narrowed: String = "own"
  def narrowed_=(value: Int): Unit = ()
  def overloaded_=(value: Int): Unit = ()
  @Deprecated override def written_=(value: String): Unit = ()
  override val number: String = "child"
  override val counted: String = "child"
  override val hidden: String = "child"
  override val label: String = "child"
  override def other: String = "child"
  override val items: List[String] = Nil
''')
        def properties = element.beanProperties.collectEntries { [it.name, it] }

        expect: 'the setter takes the type the class gives the type variable, and is still called as the JVM has it'
        with(properties.label.writeMethod.get().parameters[0]) {
            genericType.name == 'java.lang.String'
            type.name == 'java.lang.Object'
        }
        with(properties.other.writeMethod.get().parameters[0]) {
            genericType.name == 'java.lang.String'
            type.name == 'java.lang.Object'
        }

        and: 'a getter or setter which is overridden on its own is the one of the class'
        properties.other.readMethod.get().declaringType.simpleName == 'Child'
        !properties.other.readMethod.get().abstract
        properties.written.readMethod.get().declaringType.simpleName == 'Named'
        with(properties.written.writeMethod.get()) {
            declaringType.simpleName == 'Child'
            parameters[0].type.name == 'java.lang.String'
            hasAnnotation(Deprecated)
        }

        and: 'an overload of the setter is not taken for it'
        properties.overloaded.readMethod.get().declaringType.simpleName == 'Child'
        properties.overloaded.writeMethod.get().parameters[0].type.name == 'java.lang.String'

        properties.narrowed.readMethod.get().declaringType.simpleName == 'Child'
        properties.narrowed.writeMethod.empty

        and: 'the view of an object with its executable methods only has the same accessors'
        element.withExecutableMethodsOnly().getBeanProperties(PropertyElementQuery.of(element))
            .every { it.readMethod.get().declaringType.name == properties[it.name].readMethod.get().declaringType.name }

        and: 'reading them again gives the same elements'
        element.getBeanProperties(PropertyElementQuery.of(element)).every { it.is(properties[it.name]) }

        and: 'one of other type arguments is not the setter of the property'
        properties.lower.writeMethod.empty
        properties.items.writeMethod.empty
        properties.number.writeMethod.empty
        properties.counted.writeMethod.empty

        and: 'nor one the class does not inherit'
        properties.hidden.writeMethod.empty
    }

    void 'a property that is written with an inherited setter can be introspected'() {
        given:
        def introspection = buildBeanIntrospection('test.Child', '''
package test

import io.micronaut.core.annotation.Introspected

trait Named:
  var written: String = ""
  def label: String = "base"
  def label_=(value: String): Unit = written = value

trait Fixed extends Named:
  override val label: String = "fixed"

@Introspected
class Child extends Fixed
''')
        def instance = introspection.instantiate()

        when:
        introspection.getRequiredProperty('label', String).set(instance, 'changed')

        then:
        introspection.getRequiredProperty('label', String).get(instance) == 'fixed'
        introspection.getRequiredProperty('written', String).get(instance) == 'changed'
    }

    void 'a property that a query excludes does not uncover the one it overrides in #type'() {
        given:
        def element = buildClassElement("test.$type", '''
package test

import io.micronaut.scala.processing.fixtures.ExternalTagged

trait Base:
  def label: String

trait Left extends Base:
  val label: String = "left"

trait Right extends Base:
  @ExternalTagged(weight = 1) override val label: String = "right"

class Child extends Left with Right

class Own extends Left:
  @ExternalTagged(weight = 1) override val label: String = "own"
''')
        def query = PropertyElementQuery.of(element).excludedAnnotations([ExternalTagged.name] as Set)

        expect:
        element.beanProperties*.name == ['label']
        element.getBeanProperties(query).empty

        where:
        type << ['Child', 'Own']
    }

    void 'of two traits, the method and property Scala uses are reported'() {
        given:
        def sources = '''
package test

trait Base:
  def run(): CharSequence = "base"
  def size(value: String): Int
  def label: String = "base"

trait Left extends Base:
  override def run(): CharSequence = "left"
  def size(value: String): Int = 1
  override val label: String = "left"

trait Right extends Base:
  override def run(): CharSequence = "right"
  override def size(value: String): Int
  override val label: String = "right"

class Parent extends Base:
  override def run(): CharSequence = "parent"
  def size(value: String): Int = 2
'''
        def element = precompiled
            ? buildClassElementAgainst([precompile(ScalaCompiler.SourceFile.scala('test.Base', sources))], 'app.Child', "package app\n\nimport test.*\n\n$declaration\n")
            : buildClassElement('test.Child', "$sources\n$declaration\n")

        when:
        def methods = element.getEnclosedElements(ElementQuery.ALL_METHODS).collectEntries { [it.name, it.declaringType.simpleName] }
        def labels = element.getEnclosedElements(ElementQuery.of(PropertyElement).named('label'))
        def beanLabels = element.beanProperties.findAll { it.name == 'label' }

        then:
        methods.run == run
        methods.size == size
        element.getEnclosedElements(ElementQuery.ALL_METHODS.named('run')).size() == 1
        labels*.readMethod*.get()*.declaringType*.simpleName == [label]
        beanLabels*.readMethod*.get()*.declaringType*.simpleName == [label]

        and: 'with every declaration, it is the last, which advice reading the list backwards meets first'
        element.getEnclosedElements(ElementQuery.ALL_METHODS.includeOverriddenMethods().named('run')).last().declaringType.simpleName == run
        element.getEnclosedElements(ElementQuery.ALL_METHODS.includeOverriddenMethods().named('size')).last().declaringType.simpleName == size

        where:
        [declaration, run, size, label, precompiled] << [
            ['class Child extends Left with Right', 'Right', 'Left', 'Right'],
            ['class Child extends Right with Left', 'Left', 'Left', 'Left'],
            ['class Child extends Parent with Right', 'Right', 'Parent', 'Right'],
            ['trait Child extends Left with Right', 'Right', 'Left', 'Right']
        ].collectMany { [it + [true], it + [false]] }
    }

    void 'includeOverriddenMethods reports a direct parent before the other parent which extends it'() {
        given:
        def element = buildClassElement('elementquery.Child', '''
package elementquery

trait Base {
  def shared(): String
}

trait Narrower extends Base {
  override def shared(): String
}

trait Child extends Base with Narrower
''')

        expect:
        element.getEnclosedElements(ElementQuery.ALL_METHODS.includeOverriddenMethods())*.declaringType*.simpleName == ['Base', 'Narrower']

        and: 'without the flag the override hides the declaration of the direct parent'
        element.getEnclosedElements(ElementQuery.ALL_METHODS)*.declaringType*.simpleName == ['Narrower']
    }

    void 'a modifier filter selects on the modifiers'() {
        given:
        def element = buildClassElement('elementquery.Test', HIERARCHY)

        expect: 'Scala has no static members on a class -- they live on the companion object'
        element.getEnclosedElements(ElementQuery.ALL_METHODS.modifiers { it.contains(ElementModifier.STATIC) }).isEmpty()

        and:
        element.getEnclosedElements(ElementQuery.ALL_METHODS.modifiers { it.contains(ElementModifier.PRIVATE) })*.name.sort() ==
                ['privateMethod', 'privateMethod2']
    }

    void 'ALL_FIELDS returns the backing fields of the hierarchy'() {
        given:
        def element = buildClassElement('elementquery.Test', HIERARCHY)

        expect:
        element.getEnclosedElements(ElementQuery.ALL_FIELDS)*.name.sort() == ['s1', 's2', 't1', 't2']
    }

    void 'no Scala field is accessible'() {
        given:
        def element = buildClassElement('elementquery.Test', HIERARCHY)

        expect: 'Java reports its public fields here; a Scala val or var is a private field'
        element.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyAccessible()).isEmpty()
    }

    void 'CONSTRUCTORS is declared-only and the plain query is not'() {
        given:
        def element = buildClassElement('elementquery.Test', '''
package elementquery

class SuperType(s: String) {
  def this() = this("")
}

class Test(i: Int) extends SuperType("x") {
  def this() = this(0)
}
''')

        when:
        def declared = element.getEnclosedElements(ElementQuery.CONSTRUCTORS)

        then: 'ElementQuery.CONSTRUCTORS is of(ConstructorElement).onlyDeclared()'
        declared.size() == 2
        declared*.declaringType*.simpleName.toUnique() == ['Test']

        when:
        def all = element.getEnclosedElements(ElementQuery.of(ConstructorElement))

        then: 'so the query without that flag asks for the superclass constructors too'
        all.size() == 4
        all*.declaringType*.simpleName.toSet() == ['Test', 'SuperType'] as Set
    }

    void 'enum constants are fields only when asked for'() {
        given:
        def element = buildClassElement('elementquery.Suit', '''
package elementquery

enum Suit(val label: String):
  case Hearts extends Suit("h")
  case Spades extends Suit("s")
''')

        expect:
        element.getEnclosedElements(ElementQuery.ALL_FIELDS)*.name == ['label']
        element.getEnclosedElements(ElementQuery.ALL_FIELDS.includeEnumConstants())*.name.sort() ==
                ['Hearts', 'Spades', 'label']
    }
}
