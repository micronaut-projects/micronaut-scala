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
package io.micronaut.scala.serde;

import io.micronaut.context.annotation.BootstrapContextCompatible;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Secondary;
import io.micronaut.core.type.Argument;
import io.micronaut.scala.convert.ScalaEnums;
import io.micronaut.serde.Decoder;
import io.micronaut.serde.Deserializer;
import io.micronaut.serde.Encoder;
import io.micronaut.serde.Serializer;
import io.micronaut.serde.config.DeserializationConfiguration;
import io.micronaut.serde.exceptions.SerdeException;
import io.micronaut.serde.util.CustomizableDeserializer;
import io.micronaut.serde.util.CustomizableSerializer;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.Set;

/**
 * Serialization for a Scala 3 {@code enum}, which is a name in a document as a Java enum is.
 *
 * <p>A Scala 3 enum is not a {@code java.lang.Enum} unless it says so, so the serializer Micronaut
 * Serialization has for enums does not apply and the case is introspected as a bean instead. The
 * case objects have no properties, so nothing useful comes out and nothing at all goes back
 * in.</p>
 *
 * <p>The name written is the one the case declares -- its product prefix, not its {@code toString},
 * which an enum may override for display. Reading it back looks the name up among the cases the
 * enum's generated {@code values()} lists, collected once per enum, so a name the enum does not
 * have is rejected here rather than becoming a null the caller meets later -- unless the
 * configuration asks for unknown names to be read as null, or for names to be matched ignoring
 * case, as it can for a Java enum.</p>
 *
 * <p>Two kinds of Scala enum are left to other serializers. One that also extends
 * {@code java.lang.Enum} is Micronaut Serialization's own enum support's to handle; the bean is
 * {@link Secondary} so that, should both ever be candidates for a type, that one is chosen rather
 * than the two tying on order. And an enum whose cases carry data -- an algebraic data type
 * written as an enum -- is not a set of names: its cases are case classes, it has no
 * {@code values()}, and they are handed to the object serializer and deserializer, which treat
 * them as the introspected objects they are.</p>
 *
 * <p>The type parameter is what makes one bean answer for every enum. A serializer is chosen by
 * what it can accept, so naming {@code scala.reflect.Enum} outright would do for writing; a
 * deserializer is chosen by what it can produce, and one that produces {@code scala.reflect.Enum}
 * cannot stand in where a particular enum was asked for. Declaring the bound as a type variable
 * instead publishes the bean under a type variable rather than a fixed type, which matches any
 * subtype -- the same device Micronaut Serialization's own enum support uses.</p>
 *
 * @param <E> The enum type
 */
@Singleton
@Secondary
@BootstrapContextCompatible
@Requires(classes = Serializer.class)
public final class ScalaEnumSerde<E extends scala.reflect.Enum> implements
    CustomizableSerializer<E>,
    CustomizableDeserializer<E> {

    private static final Serializer<scala.reflect.Enum> CASE_NAME_SERIALIZER = new Serializer<>() {
        @Override
        public void serialize(Encoder encoder, EncoderContext context, Argument<? extends scala.reflect.Enum> type,
                              scala.reflect.Enum value) throws IOException {
            encoder.encodeString(ScalaEnums.caseName(value));
        }
    };

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Serializer<E> createSpecific(EncoderContext context, Argument<? extends E> type) throws SerdeException {
        if (ScalaEnums.constants(type.getType()) == null) {
            Serializer objectSerializer = context.findSerializer(Argument.OBJECT_ARGUMENT);
            return (Serializer<E>) objectSerializer.createSpecific(context, (Argument) type);
        }
        return (Serializer<E>) (Serializer<?>) CASE_NAME_SERIALIZER;
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Deserializer<E> createSpecific(DecoderContext context, Argument<? super E> type) throws SerdeException {
        ScalaEnums.Constants constants = ScalaEnums.constants(type.getType());
        if (constants == null) {
            Deserializer objectDeserializer = context.findDeserializer(Argument.OBJECT_ARGUMENT);
            return (Deserializer<E>) objectDeserializer.createSpecific(context, (Argument) type);
        }
        Set<DeserializationConfiguration.Feature> features = context.getFeatures();
        return new CaseNameDeserializer<>(
            constants,
            features.contains(DeserializationConfiguration.Feature.ACCEPT_CASE_INSENSITIVE_VALUES),
            features.contains(DeserializationConfiguration.Feature.READ_UNKNOWN_ENUM_VALUES_AS_NULL)
        );
    }

    /**
     * Reads a case name back into the case.
     *
     * @param constants The enum's cases by name
     * @param caseInsensitive Whether names are matched ignoring case
     * @param unknownAsNull Whether a name the enum does not have is read as null
     * @param <E> The enum type
     */
    private record CaseNameDeserializer<E extends scala.reflect.Enum>(ScalaEnums.Constants constants,
                                                                     boolean caseInsensitive,
                                                                     boolean unknownAsNull) implements Deserializer<E> {

        // Null only when READ_UNKNOWN_ENUM_VALUES_AS_NULL asks for it, as Serde's own enum
        // deserializer does; declared, so the contract this departs from is visible.
        @Override
        @SuppressWarnings({"unchecked", "NullAway"})
        public @Nullable E deserialize(Decoder decoder, DecoderContext decoderContext, Argument<? super E> enumType)
            throws IOException {
            String name = decoder.decodeString();
            scala.reflect.Enum value = caseInsensitive ? constants.byNameIgnoringCase(name) : constants.byName(name);
            if (value == null) {
                if (unknownAsNull) {
                    return null;
                }
                throw new SerdeException("Cannot deserialize [" + name + "] as [" + enumType.getType().getName()
                    + "]: expected one of " + constants.names());
            }
            return (E) value;
        }

        @Override
        public @Nullable E deserializeNullable(Decoder decoder, DecoderContext decoderContext,
                                               Argument<? super E> enumType) throws IOException {
            if (decoder.decodeNull()) {
                return null;
            }
            return deserialize(decoder, decoderContext, enumType);
        }
    }
}
