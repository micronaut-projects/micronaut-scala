package io.micronaut.scala.processing

import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec

/**
 * A primitive which may be {@code null}. Scala compiles {@code Long | Null} to an {@code Object}
 * holding a {@code java.lang.Long}, so what is generated has to call a method taking an
 * {@code Object}, and what is read from the model is the {@code java.lang.Long}.
 */
class ScalaNullablePrimitiveSpec extends AbstractScalaTypeElementSpec {

    void 'a nullable primitive is modelled as the class it is boxed to, and compiled as an Object'() {
        when:
        def element = buildClassElement('test.Holder', '''
package test

type MaybeInt = Int | Null

class Holder(var id: Long | Null):
  def twice(value: Null | Double): Boolean | Null = null
  def alias(value: MaybeInt): MaybeInt = value
  def array(values: Array[Long | Null]): java.util.List[Int | Null] = null
  def reference(value: String | Null): String | Null = value
  def primitive(value: Long): Long = value
''')
        def types = { String name ->
            def method = element.getEnclosedElements(ElementQuery.ALL_METHODS).find { it.name == name }
            def parameter = method.parameters[0]
            [parameter.type.name, parameter.genericType.name, parameter.nullable, method.returnType.name, method.genericReturnType.name, method.nullable]
        }

        then:
        types('twice') == ['java.lang.Object', 'java.lang.Double', true, 'java.lang.Object', 'java.lang.Boolean', true]
        types('alias') == ['java.lang.Object', 'java.lang.Integer', true, 'java.lang.Object', 'java.lang.Integer', true]
        types('reference') == ['java.lang.String', 'java.lang.String', true, 'java.lang.String', 'java.lang.String', true]
        types('primitive') == ['long', 'long', false, 'long', 'long', false]

        and: 'an array of them is an array of objects'
        def array = element.findMethod('array').get()
        array.parameters[0].type.name == 'java.lang.Object'
        array.parameters[0].type.arrayDimensions == 1
        array.parameters[0].genericType.name == 'java.lang.Object'
        array.parameters[0].genericType.arrayDimensions == 1
        array.returnType.firstTypeArgument.get().name == 'java.lang.Integer'

        and:
        def property = element.beanProperties.find { it.name == 'id' }
        property.type.name == 'java.lang.Long'
        property.nullable
        element.primaryConstructor.get().parameters[0].type.name == 'java.lang.Object'
    }

    void 'a nullable opaque type or value class is not unboxed either'() {
        when:
        def element = buildClassElement('test.Holder', '''
package test

object Ids:
  opaque type Id = Long
  opaque type Name = String

import Ids.*

class Isbn(val value: Long) extends AnyVal
class Title(val value: String) extends AnyVal

class Holder:
  def id(value: Id | Null): Id | Null = value
  def name(value: Name | Null): Name | Null = value
  def isbn(value: Isbn | Null): Isbn | Null = value
  def title(value: Title | Null): Title | Null = value
  def unboxed(value: Isbn): Isbn = value
  def boxed(value: java.lang.Long | Null): java.lang.Long | Null = value
  def byName(value: => Long | Null): Unit = ()
''')
        def types = { String name ->
            def method = element.findMethod(name).get()
            [method.parameters[0].type.name, method.parameters[0].genericType.name, method.returnType.name, method.genericReturnType.name]
        }

        then:
        types('id') == ['java.lang.Object', 'java.lang.Long'] * 2
        types('name') == ['java.lang.String', 'java.lang.String'] * 2
        types('isbn') == ['java.lang.Object', 'test.Isbn'] * 2
        types('title') == ['java.lang.Object', 'test.Title'] * 2
        types('unboxed') == ['long', 'long'] * 2
        types('boxed') == ['java.lang.Long', 'java.lang.Long'] * 2
        types('byName') == ['scala.Function0', 'scala.Function0', 'void', 'void']
    }

    void 'the introspection of a class with nullable primitives creates, reads and writes it'() {
        given:
        def introspection = buildBeanIntrospection('test.Book', '''
package test

import io.micronaut.core.annotation.Introspected

@Introspected
case class Book(id: Long | Null, title: String, var pages: Int | Null):
  def this() = this(null, "", null)
''') as BeanIntrospection<Object>

        when:
        def saved = introspection.constructor.instantiate(1L, 'Dune', 412)
        def fresh = introspection.constructor.instantiate(null, 'Emma', null)
        introspection.getRequiredProperty('pages', Integer).set(fresh, 100)

        then:
        introspection.constructorArguments*.type == [Long, String, Integer]
        introspection.getRequiredProperty('id', Long).get(saved) == 1L
        introspection.getRequiredProperty('id', Long).get(fresh) == null
        introspection.getRequiredProperty('pages', Integer).get(saved) == 412
        introspection.getRequiredProperty('pages', Integer).get(fresh) == 100
        introspection.getRequiredProperty('id', Long).withValue(fresh, 7L).id() == 7L
    }

    void 'an introspected class takes the array of objects Scala makes for nullable values'() {
        given:
        def loader = buildClassLoader('test.Scores', '''
package test

import io.micronaut.core.annotation.Introspected

class Isbn(val value: Long) extends AnyVal

@Introspected
class Scores(val values: Array[Long | Null], val grid: Array[Array[Int | Null]], val books: Array[Isbn | Null], val names: Array[String | Null], val units: Array[Unit | Null])

object Samples:
  def values: Array[Long | Null] = new Array[Long | Null](1)
  def grid: Array[Array[Int | Null]] = Array(Array[Int | Null](1, null))
  def books: Array[Isbn | Null] = Array[Isbn | Null](Isbn(3), null)
  def names: Array[String | Null] = Array[String | Null]("a", null)
''')
        def scores = loader.loadClass('test.Scores')
        def introspection = BeanIntrospection.getIntrospection(scores)
        def compiled = scores.constructors[0].parameterTypes.toList()
        def names = ['values', 'grid', 'books', 'names']
        def arguments = names.collect { loader.loadClass('test.Samples').getMethod(it).invoke(null) } + [java.lang.reflect.Array.newInstance(compiled[4].componentType, 1)]
        names << 'units'

        when:
        def created = introspection.instantiate(arguments as Object[])

        then:
        introspection.constructorArguments*.type == compiled
        arguments*.getClass() == compiled
        names.collect { introspection.getRequiredProperty(it, Object).get(created) }
            .withIndex().every { value, index -> value.is(arguments[index]) }
    }

    void 'a bean takes nullable primitives, and its methods are called and intercepted'() {
        given:
        def context = buildContext('''
package test

import io.micronaut.aop.{Around, InterceptorBean, MethodInterceptor, MethodInvocationContext}
import io.micronaut.context.annotation.{ConfigurationProperties, Executable, Property, Value}
import jakarta.inject.{Inject, Singleton}
import java.lang.annotation.{Retention, RetentionPolicy}
import scala.annotation.StaticAnnotation

@Around
@Retention(RetentionPolicy.RUNTIME)
class Doubled extends StaticAnnotation, java.lang.annotation.Annotation:
  def annotationType(): Class[? <: java.lang.annotation.Annotation] = classOf[Doubled]

@Singleton
@InterceptorBean(Array(classOf[Doubled]))
class DoubledInterceptor extends MethodInterceptor[Object, Object]:
  override def intercept(context: MethodInvocationContext[Object, Object]): Object =
    context.proceed() match
      case value: java.lang.Long => java.lang.Long.valueOf(value * 2)
      case other => other

@Singleton
class Limits(@Property(name = "limit.max") val max: Int | Null, @Property(name = "limit.min") val min: Int | Null):
  @Inject
  @Property(name = "limit.max")
  var injected: Long | Null = null

  @Executable
  def next(value: Long | Null): Long | Null = if value == null then null else value.asInstanceOf[Long] + 1

  @Doubled
  def doubled(value: Long | Null): Long | Null = value

  @Doubled
  def same(value: Isbn | Null): Isbn | Null = value

class Isbn(val value: Long) extends AnyVal

@ConfigurationProperties("limit")
class LimitConfiguration:
  var max: Int | Null = null
  var min: Int | Null = null
''', ['limit.max': '5'])
        def limits = getBean(context, 'test.Limits')
        def configuration = getBean(context, 'test.LimitConfiguration')
        def isbn = limits.class.classLoader.loadClass('test.Isbn').getConstructor(long).newInstance(3L)
        def method = context.getBeanDefinition(limits.class.superclass).findPossibleMethods('next').findFirst().get()

        expect:
        limits.max() == 5
        limits.min() == null
        limits.injected() == 5L
        limits.doubled(4L) == 8L
        limits.doubled(null) == null
        limits.same(isbn).is(isbn)
        limits.same(null) == null
        configuration.max() == 5
        configuration.min() == null
        method.arguments[0].type == Long
        method.invoke(limits, 1L) == 2L
        method.invoke(limits, [null] as Object[]) == null

        cleanup:
        context?.close()
    }
}
