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
package io.micronaut.scala.convert

import io.micronaut.context.ApplicationContext
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.convert.ConversionContext
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.convert.DefaultMutableConversionService
import io.micronaut.core.convert.format.Format
import io.micronaut.core.type.Argument
import io.micronaut.inject.annotation.MutableAnnotationMetadata
import scala.jdk.javaapi.CollectionConverters
import spock.lang.PendingFeature
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The converters registered by {@link ScalaCollectionConverterRegistrar}, driven through the
 * conversion service Core builds from the {@code TypeConverterRegistrar} service file -- the
 * same lookup an application gets, so a converter that loses to one of Core's own for some
 * source or target is caught here rather than in a bean that fails to bind.
 *
 * <p>Core resolves a converter by walking the source type's hierarchy and, for each, the target
 * type's. A converter registered for a supertype of the requested target is therefore asked to
 * produce a subtype it never heard of; most of what is pinned here is that each converter
 * either produces exactly the requested type or declines.</p>
 */
class ScalaCollectionConverterRegistrarSpec extends Specification {

    @Shared
    ConversionService conversionService = new DefaultMutableConversionService()

    static scala.collection.immutable.List<Object> scalaList(Object... values) {
        CollectionConverters.asScala(Arrays.asList(values)).toList()
    }

    static scala.collection.immutable.Set<Object> scalaSet(Object... values) {
        CollectionConverters.asScala(Arrays.asList(values)).toSet()
    }

    // ---- Scala -> Java -------------------------------------------------------------------

    @Unroll
    void "a Scala collection converts to java #target.simpleName"() {
        when: '''the only converters into Java were to Iterable and Collection, which return a
                 view that is neither a List nor a Set -- and Core reaches them for every
                 Collection subtype, so a List target got a value that is not a List'''
        def converted = conversionService.convert(source, target)

        then:
        converted.isPresent()
        target.isInstance(converted.get())
        converted.get().toList() as Set == expected as Set

        where:
        source                  | target          | expected
        scalaList('a', 'b')     | List            | ['a', 'b']
        scalaList('a', 'b')     | ArrayList       | ['a', 'b']
        scalaList('a', 'b')     | LinkedList      | ['a', 'b']
        scalaList('a', 'b')     | Set             | ['a', 'b']
        scalaSet('a', 'b')      | Set             | ['a', 'b']
        scalaSet('a', 'b')      | HashSet         | ['a', 'b']
        scalaSet('a', 'b')      | SortedSet       | ['a', 'b']
        scalaSet('a', 'b')      | TreeSet         | ['a', 'b']
        scalaList('a', 'b')     | Collection      | ['a', 'b']
        scalaList('a', 'b')     | Iterable        | ['a', 'b']
    }

    void "a Scala collection's elements are converted to the declared Java element type"() {
        when: 'the Scala-to-Java converters ignored the element type entirely'
        def converted = conversionService.convert(scalaList('1', '2'), Argument.listOf(Integer))

        then:
        converted.get() == [1, 2]
        converted.get().every { it instanceof Integer }
    }

    @Unroll
    void "a Scala map converts to java #target.simpleName"() {
        given:
        def map = scala.collection.immutable.Map$.MODULE$.empty().updated('b', '2').updated('a', '1')

        when:
        def converted = conversionService.convert(map, target)

        then:
        converted.isPresent()
        target.isInstance(converted.get())
        converted.get() == [a: '1', b: '2']

        where:
        target << [Map, HashMap, LinkedHashMap, TreeMap, SortedMap]
    }

    // ---- Java -> Scala -------------------------------------------------------------------

    @Unroll
    void "a Java collection converts to #target.name"() {
        when: '''a target with no converter of its own was handed to the converter for the
                 nearest registered supertype, whose result is not an instance of the target'''
        def converted = conversionService.convert(['b', 'a', 'b'], target)

        then:
        converted.isPresent()
        target.isInstance(converted.get())

        and: '''a set keeps each element once -- in order when it is sorted -- and anything else
                keeps every element in the order given'''
        def elements = CollectionConverters.asJava(converted.get().toList())
        if (scala.collection.SortedSet.isAssignableFrom(target)) {
            assert elements == ['a', 'b']
        } else if (scala.collection.Set.isAssignableFrom(target)) {
            assert elements.size() == 2 && elements as Set == ['a', 'b'] as Set
        } else {
            assert elements == ['b', 'a', 'b']
        }

        where:
        target << [
            scala.collection.Iterable,
            scala.collection.Seq,
            scala.collection.IndexedSeq,
            scala.collection.Set,
            scala.collection.SortedSet,
            scala.collection.immutable.Iterable,
            scala.collection.immutable.Seq,
            scala.collection.immutable.IndexedSeq,
            scala.collection.immutable.LinearSeq,
            scala.collection.immutable.List,
            scala.collection.immutable.Vector,
            scala.collection.immutable.Set,
            scala.collection.immutable.HashSet,
            scala.collection.immutable.ListSet,
            scala.collection.immutable.SortedSet,
            scala.collection.immutable.TreeSet,
            scala.collection.immutable.Queue,
            scala.collection.immutable.LazyList,
            scala.collection.mutable.Iterable,
            scala.collection.mutable.Seq,
            scala.collection.mutable.IndexedSeq,
            scala.collection.mutable.Buffer,
            scala.collection.mutable.ArrayBuffer,
            scala.collection.mutable.ListBuffer,
            scala.collection.mutable.ArrayDeque,
            scala.collection.mutable.Queue,
            scala.collection.mutable.Set,
            scala.collection.mutable.HashSet,
            scala.collection.mutable.LinkedHashSet,
            scala.collection.mutable.SortedSet,
            scala.collection.mutable.TreeSet,
        ]
    }

    void "the sorted Scala collections order their elements naturally"() {
        when:
        def converted = conversionService.convert(['c', 'a', 'b'], scala.collection.immutable.TreeSet)

        then:
        CollectionConverters.asJava(converted.get().toList()) == ['a', 'b', 'c']
    }

    @Unroll
    void "a Java map converts to #target.name"() {
        when:
        def converted = conversionService.convert([b: '2', a: '1'], target)

        then:
        converted.isPresent()
        target.isInstance(converted.get())
        CollectionConverters.asJava(converted.get()) == [a: '1', b: '2']

        where:
        target << [
            scala.collection.Map,
            scala.collection.SortedMap,
            scala.collection.immutable.Map,
            scala.collection.immutable.HashMap,
            scala.collection.immutable.ListMap,
            scala.collection.immutable.VectorMap,
            scala.collection.immutable.SortedMap,
            scala.collection.immutable.TreeMap,
            scala.collection.mutable.Map,
            scala.collection.mutable.HashMap,
            scala.collection.mutable.LinkedHashMap,
            scala.collection.mutable.SortedMap,
            scala.collection.mutable.TreeMap,
        ]
    }

    void "the element type is honoured for a concrete Scala target as well as an interface"() {
        when:
        def converted = conversionService.convert(['1', '2'],
            Argument.of(scala.collection.mutable.ArrayBuffer, Argument.of(Integer)))

        then:
        converted.get() instanceof scala.collection.mutable.ArrayBuffer
        converted.get().apply(0) == 1
        converted.get().apply(0) instanceof Integer
    }

    @Unroll
    void "#target.name, whose companion builds one element type only, converts with that element type"() {
        when: '''a WrappedString companion is a SpecificIterableFactory: it declares no type
                 parameter to convert the elements to, because its element type is fixed'''
        def converted = conversionService.convert(source, target)

        then:
        converted.isPresent()
        target.isInstance(converted.get())
        converted.get() == expected

        where:
        target                                    | source     | expected
        scala.collection.immutable.WrappedString  | ['h', 'i'] | new scala.collection.immutable.WrappedString('hi')
    }

    @Unroll
    void "#target.name is not built from converted values"() {
        expect: 'its element values size its storage, so it is declined as a target'
        ScalaCollectionFactory.forType(target) == null
        !conversionService.convert(['3', '1'], target).isPresent()

        where:
        target << [scala.collection.BitSet, scala.collection.immutable.BitSet, scala.collection.mutable.BitSet]
    }

    void "a View is built by its companion, where a SeqView has none that builds one"() {
        expect: 'what the guides say about views'
        def view = conversionService.convert(['1', '2'], Argument.of(scala.collection.View, Argument.of(Integer)))
        view.get() instanceof scala.collection.View
        CollectionConverters.asJava(view.get().toList()) == [1, 2]

        and:
        ScalaCollectionFactory.forType(scala.collection.SeqView) == null
        !conversionService.convert(['1'], scala.collection.SeqView).isPresent()
    }

    void "every collection with a standard companion factory can be built, and the rest are known"() {
        given: '''every class in the Scala library that is a collection and has a companion object.
                  Those listed here have no standard factory to build them from elements: the
                  integer-keyed maps fix their key type outside the type parameters, a range is
                  defined by its bounds rather than by its elements, a view is a lazy window on
                  another collection, a StringBuilder is a string being built, and a BitSet's
                  element values size its storage'''
        def declined = [
            'scala.collection.BitSet',
            'scala.collection.immutable.BitSet',
            'scala.collection.mutable.BitSet',
            'scala.collection.IndexedSeqView',
            'scala.collection.SeqView',
            'scala.collection.StringView',
            'scala.collection.mutable.CheckedIndexedSeqView',
            'scala.collection.mutable.StringBuilder',
            'scala.collection.immutable.IntMap',
            'scala.collection.immutable.LongMap',
            'scala.collection.immutable.NumericRange',
            'scala.collection.immutable.Range',
            'scala.collection.mutable.AnyRefMap',
            'scala.collection.mutable.LongMap',
        ] as Set
        def location = new File(scala.collection.Iterable.protectionDomain.codeSource.location.toURI())
        def collections = new java.util.jar.JarFile(location).withCloseable { jar ->
            jar.entries().collect { it.name }
                .findAll { it.startsWith('scala/collection/') && it.endsWith('$.class') }
                .collect { it.substring(0, it.length() - '$.class'.length()).replace('/', '.') }
                .findAll { !it.contains('$') }
                .collect { name -> try { Class.forName(name) } catch (ClassNotFoundException ignored) { null } }
                .findAll { it != null && java.lang.reflect.Modifier.isPublic(it.modifiers) && scala.collection.Iterable.isAssignableFrom(it) }
        }

        when:
        def unbuildable = collections.findAll { type ->
            def factory = ScalaCollectionFactory.forType(type)
            factory == null || !type.isInstance(factory.newBuilder().result())
        }*.name as Set

        then: 'the scan found the collections, not an empty jar'
        collections.size() > 60

        and:
        unbuildable == declined

        and: '''each of the rest is registered by a direct reference to its companion, so finding
                it needs no reflection -- which a native image has no metadata for. The exception
                is a type newer than the Scala 2.13 library the LTS variant compiles against,
                which is found reflectively and listed in the native-image reflection metadata'''
        def newerThanLts = ['scala.collection.immutable.LazyListIterable'] as Set
        collections.findAll {
            !(it.name in declined) && !(it.name in newerThanLts) && !ScalaCollectionFactory.KNOWN_COMPANIONS.containsKey(it)
        }*.name == []
    }

    @PendingFeature(reason = '''Core returns a value that is already an instance of the target
        before it looks for a converter, unless the value is a java.lang.Iterable or a
        java.util.Map -- whose elements it then converts. A Scala collection is neither, so none
        of this module's converters is asked. Parity needs Core to recognise it too''')
    void "a Scala collection already of the target type has its elements converted, as a Java one does"() {
        given: 'Core converts the elements of a Java list that is already a List'
        assert conversionService.convert(['1'], Argument.listOf(Integer)).get()[0] instanceof Integer

        when:
        def converted = conversionService.convert(scalaList('1'),
            Argument.of(scala.collection.immutable.Seq, Argument.of(Integer)))

        then:
        converted.get().apply(0) instanceof Integer
    }

    void "a target that is not a Scala collection type is declined rather than mis-produced"() {
        expect: 'a Scala collection class with no companion factory cannot be produced'
        !conversionService.convert(['a'], scala.collection.immutable.AbstractSeq).isPresent()
    }

    void "a Scala collection converts to another kind of Scala collection"() {
        when: 'nothing converted a List to a Set, or a Seq of strings to a Seq of ints'
        def asSet = conversionService.convert(scalaList('a', 'a', 'b'), scala.collection.immutable.Set)
        def asInts = conversionService.convert(scalaList('1', '2'),
            Argument.of(scala.collection.immutable.Vector, Argument.of(Integer)))

        then:
        asSet.get() instanceof scala.collection.immutable.Set
        asSet.get().size() == 2
        asInts.get() instanceof scala.collection.immutable.Vector
        asInts.get().apply(0) == 1
    }

    void "a comma-separated string converts to a Scala collection, as it does to a Java one"() {
        when: 'Core splits a string on commas for a java.util.List; a Scala List had nothing'
        def converted = conversionService.convert('1,2,3',
            Argument.of(scala.collection.immutable.List, Argument.of(Integer)))

        then:
        converted.get() == scalaList(1, 2, 3)
    }

    @Unroll
    void "a #target.name property is gathered from its flattened sub-properties"() {
        given: '''the property resolver builds a map from app.limits.* only when nothing converts
                  an Object to the target, so no converter from Object may reach a Scala map'''
        def context = ApplicationContext.run(['app.limits.small': '10', 'app.limits.large': '200'])

        when:
        def limits = context.getProperty('app.limits',
            Argument.of(target, Argument.of(String), Argument.of(Integer))).get()

        then:
        target.isInstance(limits)
        limits.apply('small') == 10
        limits.apply('large') == 200

        cleanup:
        context.close()

        where:
        target << [scala.collection.Map, scala.collection.immutable.Map, scala.collection.mutable.Map]
    }

    void "an array converts to a Scala collection"() {
        expect:
        conversionService.convert(['a', 'b'] as String[], scala.collection.immutable.Seq).get() == scalaList('a', 'b')
    }

    // ---- nulls ---------------------------------------------------------------------------

    void "a null element is kept rather than failing the conversion"() {
        when: 'converting each element treated the empty result for null as a failure'
        def converted = conversionService.convert(['1', null],
            Argument.of(scala.collection.immutable.List, Argument.of(Integer)))

        then:
        converted.isPresent()
        converted.get() == scalaList(1, null)
    }

    void "a null map value is kept rather than failing the conversion"() {
        when:
        def converted = conversionService.convert([a: null, b: '2'],
            Argument.of(scala.collection.immutable.Map, Argument.of(String), Argument.of(Integer)))

        then:
        converted.isPresent()
        converted.get().size() == 2
        converted.get().apply('a') == null
        converted.get().apply('b') == 2
    }

    void "an element that cannot be converted fails the whole conversion and says which"() {
        given:
        def context = ConversionContext.of(Argument.of(scala.collection.immutable.List, Argument.of(Integer)))

        when:
        def converted = conversionService.convert(['1', 'x'], context)

        then:
        !converted.isPresent()
        context.lastError.isPresent()
        context.lastError.get().originalValue.orElse(null) == 'x'
    }

    // ---- ConversionContext --------------------------------------------------------------

    void "the locale of the conversion reaches each element"() {
        given: '''the elements were converted with a context of their own, so the caller's
                  locale, charset and formatting annotation were dropped'''
        def metadata = new MutableAnnotationMetadata()
        metadata.addAnnotation(Format.name, [value: 'dd MMMM yyyy'])
        def element = Argument.of(Date, 'E', metadata)
        def target = Argument.of(scala.collection.immutable.List, element)
        def context = ConversionContext.of(target, Locale.GERMAN)

        when:
        def converted = conversionService.convert(['02 Januar 2024'], context)

        then:
        converted.isPresent()
        converted.get().head() instanceof Date
    }

    // ---- Option --------------------------------------------------------------------------

    void "a Java list converts to an Option of a Scala collection"() {
        when: '''Core's Iterable -> Object converter is found before Object -> Option, so a list
                 was taken as a single value: one element became the Option's content, more
                 than one was rejected'''
        def target = Argument.of(scala.Option,
            Argument.of(scala.collection.immutable.List, Argument.of(Integer)))
        def converted = conversionService.convert(['1', '2'], target)

        then:
        converted.isPresent()
        converted.get().isDefined()
        converted.get().get() == scalaList(1, 2)
    }

    void "a single-element Java list still converts to an Option of the element"() {
        expect: 'which is what a query parameter arrives as'
        conversionService.convert(['30'], Argument.of(scala.Option, Argument.of(Integer))).get().get() == 30
    }

    void "a present Optional converts to Some even when the value is an empty string"() {
        when: '''the empty-string marker is how an annotation member says "no value"; an Optional
                 that is present has already said there is one'''
        def converted = conversionService.convert(Optional.of(''), Argument.of(scala.Option, Argument.of(String)))

        then:
        converted.get() == scala.Option.apply('')
    }

    void "an empty Optional converts to None"() {
        expect:
        conversionService.convert(Optional.empty(), scala.Option).get() == scala.Option.empty()
    }

    void "a raw empty string still converts to None"() {
        expect:
        conversionService.convert('', Argument.of(scala.Option, Argument.of(String))).get() == scala.Option.empty()
    }

    void "an Option converts to a java.util.Optional"() {
        when: '''with no converter of its own, an Option reached Core's Object -> Optional, which
                 wraps the Option object itself: None became Optional.of(None)'''
        def none = conversionService.convert(scala.Option.empty(), Optional)
        def some = conversionService.convert(scala.Option.apply('1'), Argument.of(Optional, Argument.of(Integer)))

        then:
        none.get() == Optional.empty()
        some.get() == Optional.of(1)
    }

    // ---- Scala types ---------------------------------------------------------------------

    void "a string converts to scala.math.BigDecimal and BigInt"() {
        expect:
        conversionService.convert('1.50', scala.math.BigDecimal).get() == scala.math.BigDecimal$.MODULE$.apply('1.50')
        conversionService.convert('12345678901234567890', scala.math.BigInt).get() ==
            scala.math.BigInt$.MODULE$.apply('12345678901234567890')
        conversionService.convert(3, scala.math.BigInt).get() == scala.math.BigInt$.MODULE$.apply(3)
    }

    void "a Scala number converts to a Java one"() {
        expect:
        conversionService.convert(scala.math.BigDecimal$.MODULE$.apply('1.50'), BigDecimal).get() == new BigDecimal('1.50')
        conversionService.convert(scala.math.BigInt$.MODULE$.apply(7), BigInteger).get() == BigInteger.valueOf(7)
        conversionService.convert(scala.math.BigInt$.MODULE$.apply(7), Integer).get() == 7

        and: '''Core's Number -> BigInteger goes through longValue(), which truncates a BigInt
                that does not fit in a long'''
        conversionService.convert(scala.math.BigInt$.MODULE$.apply('12345678901234567890'), BigInteger).get() ==
            new BigInteger('12345678901234567890')
    }

    void "a duration string converts to a Scala Duration"() {
        when:
        def finite = conversionService.convert('10s', scala.concurrent.duration.FiniteDuration)
        def general = conversionService.convert('PT1M', scala.concurrent.duration.Duration)

        then:
        finite.get() == scala.concurrent.duration.FiniteDuration.apply(10, 'seconds')
        general.get() == scala.concurrent.duration.FiniteDuration.apply(1, 'minutes')

        and: 'and a java.time.Duration converts both ways'
        conversionService.convert(java.time.Duration.ofMillis(5), scala.concurrent.duration.FiniteDuration).get() ==
            scala.concurrent.duration.FiniteDuration.apply(5, 'milliseconds')
        conversionService.convert(scala.concurrent.duration.FiniteDuration.apply(5, 'seconds'), java.time.Duration).get() ==
            java.time.Duration.ofSeconds(5)
    }

    @Unroll
    void "a duration beyond what a Scala FiniteDuration holds is rejected: #source"() {
        given: 'a FiniteDuration is at most 2^63-1 nanoseconds, about 292 years'
        def context = ConversionContext.of(Argument.of(scala.concurrent.duration.Duration))

        when:
        def converted = conversionService.convert(source, scala.concurrent.duration.Duration, context)

        then: 'declined, with the reason recorded, rather than thrown from the converter'
        !converted.isPresent()
        context.lastError.isPresent()

        where:
        source << [java.time.Duration.ofDays(Long.MAX_VALUE.intdiv(86400)), '200000d', '200000 days']
    }

    @Unroll
    void "a #target.simpleName given the null elements #source declines rather than throwing"() {
        given: '''a null has no natural order. Scala's sorted builders add a first element without
                  comparing it, so a null that is the only element has to be refused as well'''
        def context = ConversionContext.of(Argument.of(target, Argument.of(String)))

        when:
        def converted = conversionService.convert(source, target, context)

        then:
        !converted.isPresent()
        context.lastError.isPresent()

        where:
        target                                       | source
        scala.collection.immutable.TreeSet           | ['b', null]
        scala.collection.immutable.TreeSet           | [null]
        scala.collection.immutable.SortedSet         | [null]
        scala.collection.mutable.TreeSet             | [null]
        scala.collection.mutable.PriorityQueue       | [null]
    }

    void "a scala.concurrent.Future converts to a CompletionStage and back"() {
        given:
        def future = scala.concurrent.Future$.MODULE$.successful('done')

        when:
        def stage = conversionService.convert(future, java.util.concurrent.CompletionStage)

        then:
        stage.get().toCompletableFuture().get() == 'done'

        when:
        def back = conversionService.convert(java.util.concurrent.CompletableFuture.completedFuture('x'), scala.concurrent.Future)

        then:
        back.get().value().get().get() == 'x'
    }

    // ---- subtypes of a registered target ---------------------------------------------------

    static abstract class CustomStage<T> implements java.util.concurrent.CompletionStage<T> {
    }

    static abstract class CustomFuture<T> implements scala.concurrent.Future<T> {
    }

    static class CustomDecimal extends BigDecimal {
        CustomDecimal() { super(0) }
    }

    static class CustomInteger extends BigInteger {
        CustomInteger() { super('0') }
    }

    @Unroll
    void "a converter registered for #registered.simpleName declines a #target.simpleName it cannot produce"() {
        when: '''Core hands a converter registered for a type the conversions to its subtypes too,
                 and takes whatever comes back as an instance of the subtype'''
        def converted = conversionService.convert(source, target)

        then: 'a result that is not one is declined, rather than failing where it is used'
        !converted.isPresent() || target.isInstance(converted.get())

        where:
        source                                                           | registered                          | target
        scala.concurrent.Future$.MODULE$.successful('done')              | java.util.concurrent.CompletionStage | CustomStage
        java.util.concurrent.CompletableFuture.completedFuture('x')      | scala.concurrent.Future             | CustomFuture
        scala.math.BigDecimal$.MODULE$.apply(new BigDecimal('1.5'))      | BigDecimal                          | CustomDecimal
        scala.math.BigInt$.MODULE$.apply(new BigInteger('7'))            | BigInteger                          | CustomInteger
        java.time.Duration.ofSeconds(1)                                  | scala.concurrent.duration.Duration  | scala.concurrent.duration.Duration.Infinite
        '10s'                                                            | scala.concurrent.duration.Duration  | scala.concurrent.duration.Duration.Infinite
        Optional.empty()                                                 | scala.Option                        | scala.Some
        Optional.of('x')                                                 | scala.Option                        | scala.None$
        'x'                                                              | scala.Option                        | scala.None$
        ''                                                               | scala.Option                        | scala.Some
        ['x']                                                            | scala.Option                        | scala.None$
    }

    @Unroll
    void "a #target.simpleName that can be produced still is"() {
        expect: 'the guard declines only what is not an instance'
        target.isInstance(conversionService.convert(source, target).get())

        where:
        source                                                      | target
        Optional.of('x')                                            | scala.Some
        Optional.empty()                                            | scala.None$
        'Inf'                                                       | scala.concurrent.duration.Duration.Infinite
        '10s'                                                       | scala.concurrent.duration.FiniteDuration
        java.time.Duration.ofSeconds(1)                             | scala.concurrent.duration.FiniteDuration
        scala.concurrent.Future$.MODULE$.successful('done')         | java.util.concurrent.CompletableFuture
    }

    // ---- maps, and what cannot be converted ------------------------------------------------

    scala.collection.Map scalaMap(Map<?, ?> entries) {
        conversionService.convert(entries, scala.collection.immutable.Map).get()
    }

    void "a Scala map converts to another Scala map type, converting its keys and values"() {
        when: 'a map is an Iterable of pairs, built into the target by its companion'
        def converted = conversionService.convert(scalaMap([b: '2', a: '1']),
            Argument.of(scala.collection.immutable.TreeMap, Argument.of(String), Argument.of(Integer)))

        then:
        converted.get() instanceof scala.collection.immutable.TreeMap
        CollectionConverters.asJava(converted.get()) == [a: 1, b: 2]
    }

    void "a Scala collection that is not of pairs is not a map"() {
        expect:
        !conversionService.convert(scalaList('a'), scala.collection.immutable.Map).isPresent()
    }

    @Unroll
    void "a Java map whose #part cannot be converted is declined"() {
        expect:
        !conversionService.convert(source, Argument.of(scala.collection.immutable.Map, keyType, valueType)).isPresent()

        where:
        part    | source     | keyType               | valueType
        'value' | [a: 'x']   | Argument.of(String)   | Argument.of(Integer)
        'key'   | ['x': '1'] | Argument.of(Integer)  | Argument.of(String)
    }

    void "a Java map is declined for a Scala map type no companion builds"() {
        expect:
        !conversionService.convert([a: '1'], scala.collection.immutable.AbstractMap).isPresent()
    }

    @Unroll
    void "a null key is declined by a sorted Scala map: #target.name, #size entries"() {
        given: 'the null key alone, which the builder adds without comparing it, or with another'
        def source = new LinkedHashMap()
        source.put(null, '1')
        if (size > 1) {
            source.put('b', '2')
        }
        def context = ConversionContext.of(Argument.of(target))

        expect:
        !conversionService.convert(source, target, context).isPresent()
        context.lastError.isPresent()

        where:
        target                                 | size
        scala.collection.immutable.TreeMap     | 2
        scala.collection.immutable.TreeMap     | 1
        scala.collection.immutable.SortedMap   | 1
        scala.collection.mutable.TreeMap       | 1
    }

    void "a Scala collection whose elements cannot be converted to the Java element type is declined"() {
        expect:
        !conversionService.convert(scalaList('x'), Argument.listOf(Integer)).isPresent()
    }

    @Unroll
    void "a Scala collection converts to a java #target.simpleName with its elements converted"() {
        when:
        def converted = conversionService.convert(scalaList('1', '2'), Argument.of(target, Argument.of(Integer)))

        then:
        converted.get() as List == [1, 2]

        where:
        target << [Collection, Iterable]
    }

    void "elements with no natural order are declined for a Java SortedSet"() {
        given:
        def context = ConversionContext.of(Argument.of(SortedSet))

        expect:
        !conversionService.convert(scalaList(new Object(), new Object()), SortedSet, context).isPresent()
        context.lastError.isPresent()
    }

    @Unroll
    void "a Scala map whose #part cannot be converted is declined as a Java map"() {
        expect:
        !conversionService.convert(scalaMap(source), Argument.of(Map, keyType, valueType)).isPresent()

        where:
        part    | source     | keyType               | valueType
        'value' | [a: 'x']   | Argument.of(String)   | Argument.of(Integer)
        'key'   | ['x': '1'] | Argument.of(Integer)  | Argument.of(String)
    }

    void "a Scala map converts to a java ConcurrentMap"() {
        when:
        def converted = conversionService.convert(scalaMap([a: '1']), java.util.concurrent.ConcurrentMap)

        then:
        converted.get() instanceof java.util.concurrent.ConcurrentHashMap
        converted.get() == [a: '1']
    }

    @Unroll
    void "a Scala map is declined for a java #target.simpleName that cannot be created"() {
        expect: 'an abstract map, or one with no constructor to call'
        !conversionService.convert(scalaMap([a: '1']), target).isPresent()

        where:
        target << [AbstractMap, EnumMap]
    }

    void "a null key a sorted Java map refuses is declined"() {
        given:
        def source = new LinkedHashMap()
        source.put(null, '1')
        def context = ConversionContext.of(Argument.of(TreeMap))

        expect:
        !conversionService.convert(scalaMap(source), TreeMap, context).isPresent()
        context.lastError.isPresent()
    }

    void "an Option whose content cannot be converted is declined"() {
        expect:
        !conversionService.convert(scala.Option.apply('x'), Argument.of(Optional, Argument.of(Integer))).isPresent()
    }

    void "a type that is not a Scala collection or enum has neither factory nor cases"() {
        expect:
        ScalaCollectionFactory.forType(String) == null
        ScalaEnums.constants(String) == null
        !conversionService.convert('x', scala.reflect.Enum).isPresent()
    }

    void "a Java number converts to a scala.math.BigDecimal and BigInt"() {
        expect:
        conversionService.convert(5, scala.math.BigDecimal).get() == scala.math.BigDecimal$.MODULE$.apply(new BigDecimal(5))
        conversionService.convert(5L, scala.math.BigInt).get() == scala.math.BigInt$.MODULE$.apply(new BigInteger('5'))
    }

    void "a CompletionStage that is not a CompletableFuture converts to a scala.concurrent.Future"() {
        when:
        def future = conversionService.convert(
            java.util.concurrent.CompletableFuture.completedFuture('x').minimalCompletionStage(), scala.concurrent.Future)

        then:
        future.get().value().get().get() == 'x'
    }
}
