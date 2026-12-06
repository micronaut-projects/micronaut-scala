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
import scala.runtime.EnumValue;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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
 * <p>A case that carries data -- an enum written as an algebraic data type -- is not a name: it
 * is a case class, and is handed to the object serializer and deserializer, which treat it as the
 * introspected object it is. Which kind a value is is decided case by case when writing, from
 * whether it is one of the singleton cases the compiler marks {@link EnumValue}, so an enum that
 * mixes the two kinds writes each correctly, and writing needs no reflection. An enum that also
 * extends {@code java.lang.Enum} is Micronaut Serialization's own enum support's to handle; the
 * bean is {@link Secondary} so that, should both ever be candidates for a type, that one is
 * chosen rather than the two tying on order.</p>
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

    @Override
    public Serializer<E> createSpecific(EncoderContext context, Argument<? extends E> type) {
        return new CaseSerializer<>(type);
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
     * Writes a singleton case as its name, and a case that carries data as the object it is.
     *
     * <p>One is made for each argument that declares the enum, so the serializers it keeps for
     * the case classes are specialised with that argument's annotations -- a
     * {@code @JsonIgnoreProperties} on the property, say -- and are not shared with another
     * declaration.</p>
     *
     * @param <E> The enum type
     */
    private static final class CaseSerializer<E extends scala.reflect.Enum> implements Serializer<E> {

        private final Argument<? extends E> declared;
        private final Map<Class<?>, Serializer<Object>> objectSerializers = new ConcurrentHashMap<>();

        private CaseSerializer(Argument<? extends E> declared) {
            this.declared = declared;
        }

        @Override
        public void serialize(Encoder encoder, EncoderContext context, Argument<? extends E> type, E value)
            throws IOException {
            if (value instanceof EnumValue) {
                encoder.encodeString(ScalaEnums.caseName(value));
                return;
            }
            // The case's own class, which is what the object serializer introspects, carrying
            // what the declaration says about how to write it.
            @SuppressWarnings("unchecked")
            Argument<Object> caseType = (Argument<Object>) (Argument<?>) Argument.of(
                value.getClass(), declared.getName(), declared.getAnnotationMetadata());
            objectSerializer(context, caseType).serialize(encoder, context, caseType, value);
        }

        private Serializer<Object> objectSerializer(EncoderContext context, Argument<Object> caseType)
            throws SerdeException {
            Serializer<Object> serializer = objectSerializers.get(caseType.getType());
            if (serializer == null) {
                serializer = context.findSerializer(Argument.OBJECT_ARGUMENT).createSpecific(context, caseType);
                objectSerializers.put(caseType.getType(), serializer);
            }
            return serializer;
        }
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

        @Override
        public E deserialize(Decoder decoder, DecoderContext decoderContext, Argument<? super E> enumType)
            throws IOException {
            String name = decoder.decodeString();
            E value = lookup(name);
            if (value == null) {
                // Never null here, as the contract says: only deserializeNullable may answer null
                // for an unknown name, as Serde's own enum deserializer does.
                throw unknown(name, enumType);
            }
            return value;
        }

        @Override
        public @Nullable E deserializeNullable(Decoder decoder, DecoderContext decoderContext,
                                               Argument<? super E> enumType) throws IOException {
            if (decoder.decodeNull()) {
                return null;
            }
            String name = decoder.decodeString();
            E value = lookup(name);
            if (value == null && !unknownAsNull) {
                throw unknown(name, enumType);
            }
            return value;
        }

        @SuppressWarnings("unchecked")
        private @Nullable E lookup(String name) {
            return (E) (caseInsensitive ? constants.byNameIgnoringCase(name) : constants.byName(name));
        }

        private SerdeException unknown(String name, Argument<?> enumType) {
            return new SerdeException("Cannot deserialize [" + name + "] as [" + enumType.getType().getName()
                + "]: expected one of " + constants.names());
        }
    }
}
