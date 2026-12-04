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
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.type.Argument;
import io.micronaut.scala.convert.ScalaCollectionFactory;
import io.micronaut.serde.Decoder;
import io.micronaut.serde.Deserializer;
import io.micronaut.serde.Serializer;
import io.micronaut.serde.exceptions.SerdeException;
import io.micronaut.serde.exceptions.path.ReferencePath;
import io.micronaut.serde.util.CustomizableDeserializer;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import scala.Tuple2;
import scala.collection.Iterable;
import scala.collection.mutable.Builder;

import java.io.IOException;

/**
 * Reads a JSON array or object back into whichever Scala collection the member declares.
 *
 * <p>Writing and reading need different shapes of bean here, which is why this is separate from
 * {@link ScalaIterableSerde} and {@link ScalaMapSerde} rather than part of them. A serializer is
 * chosen by what it can accept, so one written for {@code scala.collection.Iterable} serves every
 * Scala collection; a deserializer is chosen by what it can <em>produce</em>, and one that
 * produces an {@code Iterable} cannot stand in where a {@code List} was asked for.</p>
 *
 * <p>The type parameter is what makes one bean answer for all of them. Its bound is published as
 * a type variable rather than a fixed type, and a type variable matches any subtype -- the device
 * Micronaut Serialization's own enum support uses, and the only alternative to naming every
 * collection anyone might declare.</p>
 *
 * <p>The decoded elements go straight into a builder from the declared type's companion, so the
 * value produced is a {@code List}, a {@code Seq}, a {@code SortedSet} or an {@code ArrayBuffer}
 * according to the declaration rather than one shape for all of them, and nothing is copied on
 * the way. Only a map's keys are converted, from the JSON field name to the declared key type,
 * through the conversion service as serialization does for a {@code java.util.Map}.</p>
 *
 * @param <C> The declared collection type
 */
@Singleton
@BootstrapContextCompatible
@Requires(classes = Serializer.class)
public final class ScalaCollectionDeserializer<C extends Iterable<?>> implements CustomizableDeserializer<C> {

    private final ConversionService conversionService;

    /**
     * @param conversionService Converts a map's keys from the field name to the declared key type
     */
    public ScalaCollectionDeserializer(ConversionService conversionService) {
        this.conversionService = conversionService;
    }

    @Override
    public Deserializer<C> createSpecific(DecoderContext context, Argument<? super C> type) throws SerdeException {
        ScalaCollectionFactory factory = ScalaCollectionFactory.forType(type.getType());
        if (factory == null) {
            throw new SerdeException("Cannot deserialize [" + type.getType().getName()
                + "]: it is not a Scala collection with a companion that can build it");
        }
        // A Scala Map is an Iterable of pairs, so it arrives here too -- but a map is a JSON
        // object, not a list of two-element arrays, for the same reason java.util.Map is.
        boolean map = factory.isMap();
        Argument<Object> componentType = map ? componentType(type, 1) : elementType(factory, type);
        Argument<Object> keyType = map ? componentType(type, 0) : Argument.OBJECT_ARGUMENT;
        @SuppressWarnings("unchecked")
        Deserializer<Object> componentDeserializer = (Deserializer<Object>) context.findDeserializer(componentType)
            .createSpecific(context, componentType);
        return new CollectionDeserializer<>(factory, map, componentType, keyType, componentDeserializer, conversionService);
    }

    /**
     * A collection's element type: the declared type argument, or the one element type a
     * companion such as {@code BitSet}'s builds when the declared type has none.
     */
    @SuppressWarnings("unchecked")
    private static Argument<Object> elementType(ScalaCollectionFactory factory, Argument<?> type) {
        Class<?> fixedElementType = factory.getFixedElementType();
        if (fixedElementType != null && type.getTypeParameters().length == 0) {
            return (Argument<Object>) Argument.of(fixedElementType);
        }
        return componentType(type, 0);
    }

    /**
     * Reads one declared collection type: a JSON array into a collection, or a JSON object into
     * a map, through a builder from the declared type's companion.
     *
     * @param factory The companion factory of the declared type
     * @param map Whether the declared type is a map
     * @param componentType The element type, or a map's value type
     * @param keyType A map's key type
     * @param componentDeserializer Reads an element or a map value
     * @param conversionService Converts a map key from the field name
     * @param <C> The declared collection type
     */
    private record CollectionDeserializer<C extends Iterable<?>>(ScalaCollectionFactory factory,
                                                                boolean map,
                                                                Argument<Object> componentType,
                                                                Argument<Object> keyType,
                                                                Deserializer<Object> componentDeserializer,
                                                                ConversionService conversionService)
        implements Deserializer<C> {

        @Override
        @SuppressWarnings("unchecked")
        public C deserialize(Decoder decoder, DecoderContext decoderContext, Argument<? super C> declared)
            throws IOException {
            Builder<Object, Object> builder = factory.newBuilder();
            if (map) {
                decodeEntries(decoder, decoderContext, declared, builder);
            } else {
                decodeElements(decoder, decoderContext, declared, builder);
            }
            try {
                return (C) builder.result();
            } catch (ClassCastException e) {
                // A sorted collection of elements with no natural ordering.
                throw new SerdeException("Cannot build [" + declared.getType().getName() + "]: " + e.getMessage(), e);
            }
        }

        @Override
        public @Nullable C deserializeNullable(Decoder decoder, DecoderContext decoderContext,
                                               Argument<? super C> declared) throws IOException {
            if (decoder.decodeNull()) {
                return null;
            }
            return deserialize(decoder, decoderContext, declared);
        }

        private void decodeElements(Decoder decoder, DecoderContext decoderContext,
                                    Argument<? super C> declared, Builder<Object, Object> builder) throws IOException {
            Decoder array = decoder.decodeArray(declared);
            int index = 0;
            try {
                while (array.hasNextArrayValue()) {
                    // A null element is a value Scala allows, and the element deserializer
                    // decides what it is: null for most, None for an Option.
                    builder.addOne(componentDeserializer.deserializeNullable(array, decoderContext, componentType));
                    index++;
                }
            } catch (SerdeException e) {
                e.getPath().add(ReferencePath.ofCollection(declared.getType(), declared, index));
                throw e;
            }
            array.finishStructure();
        }

        private void decodeEntries(Decoder decoder, DecoderContext decoderContext,
                                   Argument<? super C> declared, Builder<Object, Object> builder) throws IOException {
            Decoder object = decoder.decodeObject(declared);
            String key = null;
            try {
                while ((key = object.decodeKey()) != null) {
                    Object convertedKey = convertKey(key);
                    Object value = componentDeserializer.deserializeNullable(object, decoderContext, componentType);
                    builder.addOne(new Tuple2<>(convertedKey, value));
                }
            } catch (SerdeException e) {
                e.getPath().add(ReferencePath.ofMap(declared.getType(), declared, key == null ? "<null>" : key));
                throw e;
            }
            object.finishStructure();
        }

        private Object convertKey(String key) throws SerdeException {
            if (keyType.isInstance(key)) {
                return key;
            }
            try {
                return conversionService.convertRequired(key, keyType);
            } catch (ConversionErrorException | IllegalArgumentException e) {
                throw new SerdeException("Error converting Map key [" + key + "] to target type ["
                    + keyType + "]: " + e.getMessage(), e);
            }
        }
    }

    /**
     * The type at a position of the declared type's type arguments: a map's key or value, or a
     * collection's element.
     */
    private static Argument<Object> componentType(Argument<?> type, int index) {
        Argument<?>[] parameters = type.getTypeParameters();
        @SuppressWarnings("unchecked")
        Argument<Object> component = (Argument<Object>)
            (parameters.length > index ? parameters[index] : Argument.OBJECT_ARGUMENT);
        return component;
    }
}
