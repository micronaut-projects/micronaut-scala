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
package io.micronaut.docs.serde

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.BootstrapContextCompatible
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.beans.exceptions.IntrospectionException
import io.micronaut.core.type.Argument
import io.micronaut.inject.annotation.MutableAnnotationMetadata
import io.micronaut.scala.serde.ScalaCollectionDeserializer
import io.micronaut.scala.serde.ScalaEnumSerde
import io.micronaut.scala.serde.ScalaIterableSerde
import io.micronaut.scala.serde.ScalaMapSerde
import io.micronaut.scala.serde.ScalaOptionSerde
import io.micronaut.serde.ObjectMapper
import io.micronaut.serde.config.annotation.SerdeConfig
import io.micronaut.serde.exceptions.SerdeException
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The cases {@link ScalaSerializationSpec} does not cover: enums that more than one serializer
 * accepts or that are not a set of names at all, the nulls Scala permits inside its own
 * collections, the inclusion rules, and collection types more specific than the common ones.
 */
class ScalaSerdeEdgeCaseSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run()

    @Shared
    ObjectMapper mapper = context.getBean(ObjectMapper)

    void "an enum that extends java.lang.Enum is serialized by Micronaut Serialization's enum support"() {
        when: '''such an enum is also a scala.reflect.Enum, so both enum serdes accept it. Pinned
                 because it was reported as ambiguous: with this Micronaut Serialization it is not,
                 and it must keep resolving to exactly one of them'''
        def json = mapper.writeValueAsString(EdgeFixtures.logging())

        then:
        json == '{"level":"Info"}'

        and:
        mapper.readValue(json, Logging) == EdgeFixtures.logging()
    }

    void "an enum case that carries data is serialized as the case class it is"() {
        when: '''every case of a Scala 3 enum is a scala.reflect.Enum, including one with
                 parameters, so the enum serde wrote just the case name and dropped the fields'''
        def json = mapper.writeValueAsString(EdgeFixtures.circle())

        then:
        json == '{"radius":2.0}'

        and: 'a member declared as the case writes the same object'
        mapper.writeValueAsString(EdgeFixtures.drawing()) == '{"circle":{"radius":1.5}}'
    }

    void "an enum case that carries data is read back as the case class it is"() {
        expect:
        mapper.readValue('{"radius":2.0}', Shape.Circle) == EdgeFixtures.circle()
        mapper.readValue('{"circle":{"radius":1.5}}', Drawing) == EdgeFixtures.drawing()
    }

    void "nulls inside a Scala collection, map and Some are written as null"() {
        when: '''the element, value and option serializers are no longer handed the null itself;
                 the null is written by the collection, map and option serializers'''
        def json = mapper.writeValueAsString(EdgeFixtures.withNulls())

        then:
        json.contains('"names":["a",null]')
        json.contains('"byName":{"k":null}')
    }

    void "nulls inside a Scala collection and map are read back as nulls"() {
        when: '''the elements were read with deserialize rather than deserializeNullable, so a null
                 was handed to the element deserializer and rejected'''
        def read = mapper.readValue('{"names":["a",null],"byName":{"k":null},"maybe":null}', WithNulls)

        then:
        read.names().size() == 2
        read.names().apply(1) == null
        read.byName().contains('k')
        read.byName().apply('k') == null
        read.maybe().isEmpty()
    }

    void "a Scala collection or map that is empty is left out where empty values are"() {
        when: '''the collection and map serializers did not say what empty is for them, so the
                 default -- only null is empty -- wrote them anyway'''
        def json = mapper.writeValueAsString(EdgeFixtures.emptySparse())

        then:
        json == '{"reference":"A-1"}'
    }

    void "a Scala collection is written as null rather than as an empty array when it is null"() {
        given:
        def serializer = context.getBean(ObjectMapper)

        expect: 'an absent collection and an empty one are different documents'
        serializer.writeValueAsString(Argument.of(scala.collection.immutable.List, Argument.of(String)), null) == 'null'
        serializer.writeValueAsString(Argument.of(scala.collection.immutable.Map, Argument.of(String), Argument.of(String)), null) == 'null'
    }

    void "a map keyed by an enum writes the case name and reads it back"() {
        when: '''the key was written with String.valueOf, which is the enum's toString -- and this
                 enum overrides it -- and there was no converter to read a name back into a
                 Scala enum'''
        def json = mapper.writeValueAsString(EdgeFixtures.rota())

        then:
        json == '{"byPriority":{"High":"alice","Low":"bob"}}'

        and:
        mapper.readValue(json, Rota) == EdgeFixtures.rota()
    }

    void "a member declared as a concrete Scala collection is read back as that type"() {
        when: '''the deserializer converted through the converters registered for the general
                 types, which produced an ArrayBuffer where a ListBuffer was declared, an
                 unsorted set where a SortedSet was, and a HashMap where a LinkedHashMap was'''
        def json = mapper.writeValueAsString(EdgeFixtures.concrete())
        def read = mapper.readValue(json, Concrete)

        then:
        json == '{"buffer":[1,2],"listBuffer":["x"],"sorted":["a","b"],"ordered":{"z":1,"a":2},"nested":[[1,2],[3]]}'
        read == EdgeFixtures.concrete()
        read.listBuffer() instanceof scala.collection.mutable.ListBuffer
        read.sorted() instanceof scala.collection.immutable.SortedSet
        read.ordered() instanceof scala.collection.mutable.LinkedHashMap
    }

    void "a BitSet is written, but not read back"() {
        expect: 'its element values size its storage, so a document does not get to build one'
        mapper.writeValueAsString(EdgeFixtures.flags()) == '{"immutableBits":[1,3],"mutableBits":[2]}'

        when:
        mapper.readValue('{"immutableBits":[1,3],"mutableBits":[2]}', Flags)

        then:
        def e = thrown(Exception)
        causes(e).any { it instanceof SerdeException && it.message.contains('BitSet') }
    }

    void "a collection of the application's own is read through the converter it registers"() {
        when: '''no standard companion builds it, so the deserializer reads the document as a Java
                 list and asks the conversion service for the declared type -- as it did before it
                 built collections itself'''
        def json = mapper.writeValueAsString(EdgeFixtures.tagged())

        then:
        json == '{"tags":["a","b"]}'
        mapper.readValue(json, Tagged) == EdgeFixtures.tagged()
    }

    void "a map keyed by enum cases that carry data refuses to write keys that would collide"() {
        when: 'Circle(1) and Circle(2) would both have become the field "Circle"'
        mapper.writeValueAsString(EdgeFixtures.shapeIndex())

        then:
        def e = thrown(Exception)
        causes(e).any { it instanceof SerdeException && it.message.contains('Circle') }
    }

    @Unroll
    void "an element a sorted collection rejects says where it was: #sorted"() {
        when: '''a null has no natural order. Scala's sorted builders add a first element without
                 comparing it, so a null that is the only element has to be refused as well'''
        mapper.readValue('{"buffer":[],"listBuffer":[],"sorted":' + sorted + ',"ordered":{},"nested":[]}', Concrete)

        then:
        def e = thrown(Exception)
        causes(e).any { it instanceof SerdeException && it.pathAsString.contains(index) }

        where:
        sorted       | index
        '["b",null]' | '[1]'
        '[null]'     | '[0]'
    }

    void "enum cases are written by name, or as objects when they carry data, case by case"() {
        expect: '''each value decides, rather than whether the enum lists its cases -- which takes
                   reflection, and which an enum mixing the two kinds does not do'''
        mapper.writeValueAsString(EdgeFixtures.forest()) == '{"trees":["Leaf",{"value":1}]}'
        mapper.writeValueAsString(EdgeFixtures.orbit()) == '{"planet":"Earth"}'

        and: 'a singleton case that passes constructor arguments reads back too'
        mapper.readValue('{"planet":"Earth"}', Orbit) == EdgeFixtures.orbit()
    }

    void "a case that carries data keeps the annotations of the argument that declares the enum"() {
        given: '''an argument that asks for a property of its value to be left out, as
                  @JsonIgnoreProperties on the property that declares it does'''
        def metadata = new MutableAnnotationMetadata()
        metadata.addAnnotation(SerdeConfig.SerIgnored.name, [(AnnotationMetadata.VALUE_MEMBER): ['radius'] as String[]])
        def circle = EdgeFixtures.circle()

        expect: '''the case is written by the serializer for its own class, specialised with that
                   argument's annotations, as it is when the argument declares the case itself'''
        mapper.writeValueAsString(Argument.of(circle.getClass(), 'circle', metadata), circle) == '{}'
        mapper.writeValueAsString(Argument.of(Shape, 'shape', metadata), circle) == '{}'

        and: 'an argument that asks for nothing still gets everything'
        mapper.writeValueAsString(Argument.of(Shape, 'plain'), circle) == '{"radius":2.0}'
    }

    void "a case that carries data keeps the annotations of the property that declares it"() {
        expect: '''@JsonIgnoreProperties on a property declared as the enum, or as the case -- which
                   is a scala.reflect.Enum too, so the same serializer writes it -- leaves the
                   property of the case out. A property that asks for nothing still gets it, so
                   the serializers specialised for one declaration are not shared with another'''
        mapper.writeValueAsString(EdgeFixtures.framed()) == '{"shape":{},"circle":{},"plain":{"radius":3.0}}'
    }

    void "a singleton case of an enum that also has cases with data is written, but not read back"() {
        expect: 'it is written by name, as a value and as a map key'
        mapper.writeValueAsString(EdgeFixtures.grove()) == '{"tree":"Leaf"}'
        mapper.writeValueAsString(EdgeFixtures.treeIndex()) == '{"byTree":{"Leaf":"x"}}'

        when: '''the compiler generates no values() for an enum with a case that carries data, so
                 the name cannot be looked up'''
        mapper.readValue('{"tree":"Leaf"}', Grove)

        then: 'it goes to the object deserializer, which has no introspection for the enum itself'
        def value = thrown(Exception)
        causes(value).any { it instanceof IntrospectionException && it.message.contains(Tree.name) }

        when: 'nor can a map key'
        mapper.readValue('{"byTree":{"Leaf":"x"}}', TreeIndex)

        then: 'no converter makes the name a Tree'
        def key = thrown(Exception)
        causes(key).any {
            it instanceof SerdeException && it.message.contains('Map key [Leaf]') && it.pathAsString.contains('byTree')
        }
    }

    void "an enum name is matched ignoring case when the configuration asks for it"() {
        given:
        def insensitive = ApplicationContext.run(['micronaut.serde.deserialization.accept-case-insensitive-enums': true])

        expect:
        insensitive.getBean(ObjectMapper).readValue('{"priority":"hIGh"}', Ticket).priority() == Priority.valueOf('High')

        when: 'and only then'
        mapper.readValue('{"priority":"hIGh"}', Ticket)

        then:
        thrown(Exception)

        cleanup:
        insensitive.close()
    }

    void "an unknown enum name is read as null when the configuration asks for it"() {
        given:
        def lenient = ApplicationContext.run(['micronaut.serde.deserialization.read-unknown-enum-values-as-null': true])

        expect:
        lenient.getBean(ObjectMapper).readValue('{"priority":"Urgent"}', MaybeTicket).priority() == null

        when: 'and only then'
        mapper.readValue('{"priority":"Urgent"}', MaybeTicket)

        then:
        def e = thrown(Exception)
        causes(e).any { it.message?.contains('Urgent') }

        cleanup:
        lenient.close()
    }

    void "an enum nested in an object is read through its companion's cases"() {
        when: '''a nested class gets no static forwarders, so the cases are listed by the companion
                 object rather than by the enum class'''
        def json = mapper.writeValueAsString(EdgeFixtures.swatch())

        then:
        json == '{"colour":"Green"}'
        mapper.readValue(json, Swatch) == EdgeFixtures.swatch()
    }

    void "an element or value that cannot be written says where it was"() {
        when:
        mapper.writeValueAsString(EdgeFixtures.opaqueElement())

        then:
        def element = thrown(Exception)
        causes(element).any { it instanceof SerdeException && it.pathAsString.contains('[1]') }

        when:
        mapper.writeValueAsString(EdgeFixtures.opaqueValue())

        then:
        def value = thrown(Exception)
        causes(value).any { it instanceof SerdeException && it.pathAsString.contains('hidden') }
    }

    void "a null map key is refused rather than written as the text null"() {
        when:
        mapper.writeValueAsString(EdgeFixtures.nullKey())

        then:
        def e = thrown(Exception)
        causes(e).any { it instanceof SerdeException && it.message.contains('Null key') }
    }

    private static List<Throwable> causes(Throwable e) {
        def all = []
        for (Throwable t = e; t != null; t = t.cause) {
            all << t
        }
        all
    }

    void "an element that cannot be read says where it was"() {
        when:
        mapper.readValue('{"buffer":[1,"x"],"listBuffer":[],"sorted":[],"ordered":{},"nested":[]}', Concrete)

        then: 'the reference path names the collection and the index of the element'
        def e = thrown(Exception)
        def paths = []
        for (Throwable t = e; t != null; t = t.cause) {
            if (t instanceof SerdeException) {
                paths << t.pathAsString
            }
        }
        paths.any { it.contains('scala.collection.mutable.ArrayBuffer[1]') }
    }

    void "a map key that cannot be converted is reported as the key that failed"() {
        when:
        mapper.readValue('{"byPriority":{"Urgent":"carol"}}', Rota)

        then:
        def e = thrown(Exception)
        e.message.contains('Urgent')
    }

    void "a class with a builder is read through it"() {
        when: 'the class is looked up while its builder is'
        def vertex = mapper.readValue('{"x":1,"y":2}', Vertex)

        then:
        vertex.x() == 1
        vertex.y() == 2
        vertex.label() == 'built at 1, 2'
    }

    void "an import written as #form generates an introspection"() {
        expect:
        mapper.writeValueAsString(value) == '{"name":"a"}'

        where:
        form                    | value
        'a container'           | new Coordinate('a')
        'the first of a repeat' | new District('a')
        'the last of a repeat'  | new Harbour('a')
    }

    @Unroll
    void "#value.class.simpleName has the name its parent gives it"() {
        expect:
        mapper.writeValueAsString(value) == json
        mapper.readValue(json, parent) == value

        where:
        value               | parent       | json
        new RoundTile(1)    | Tile         | '{"@type":"round","radius":1}'
        new EvenTile(2)     | Tile         | '{"@type":"even","side":2}'
        new Tracks.Rail(3)  | Tracks.Track | '{"kind":"steel-rail","length":3}'
    }

    @Unroll
    void "#type.simpleName is available in the bootstrap context"() {
        expect: '''the bootstrap context, which reads distributed configuration before the
                   application context exists, loads only beans that say they belong in it --
                   Micronaut Serialization's own do'''
        context.getBeanDefinition(type).hasAnnotation(BootstrapContextCompatible)

        where:
        type << [ScalaOptionSerde, ScalaIterableSerde, ScalaMapSerde, ScalaEnumSerde, ScalaCollectionDeserializer]
    }
}
