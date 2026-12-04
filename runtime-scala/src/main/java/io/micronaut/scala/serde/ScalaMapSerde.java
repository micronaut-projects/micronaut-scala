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
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.type.Argument;
import io.micronaut.scala.convert.ScalaEnums;
import io.micronaut.serde.Encoder;
import io.micronaut.serde.Serializer;
import io.micronaut.serde.exceptions.SerdeException;
import io.micronaut.serde.exceptions.path.ReferencePath;
import io.micronaut.serde.util.CustomizableSerializer;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import scala.Tuple2;
import scala.collection.Map;
import scala.runtime.EnumValue;

import java.io.IOException;

/**
 * Serialization for a Scala {@code Map}, which is a JSON object rather than a list of pairs.
 *
 * <p>A Scala map is an iterable of {@code Tuple2}, so the serializer for the collections would
 * take it as one and write an array of tuples -- and then fail, because a tuple has no
 * introspection either. It needs its own handling for the same reason {@code java.util.Map} does:
 * the keys become the field names.</p>
 *
 * <p>Reading a map back is {@link ScalaCollectionDeserializer}'s job, for the reason given
 * there.</p>
 *
 * <p>Declared over any key type, as {@code java.util.Map}'s own serializer is: a serializer is
 * matched by the type arguments it declares, so one written for {@code Map[String, V]} did not
 * answer for a member declared {@code Map[Int, V]}, and that member fell back to being
 * introspected as a bean. A JSON key is a string whatever the map's key is. A string key is
 * written as it is, a Scala 3 enum key as its case name -- what the deserializer reads back, where
 * {@code toString} may be overridden for display -- and any other key as the conversion service
 * makes it a string, as serialization does for a {@code java.util.Map}. An enum case that
 * carries data is refused as a key: its name is its case's, which every instance shares.</p>
 *
 * @param <K> The key type
 * @param <V> The value type
 */
@Singleton
@BootstrapContextCompatible
@Requires(classes = Serializer.class)
public final class ScalaMapSerde<K, V> implements CustomizableSerializer<Map<K, V>> {

    @Override
    public Serializer<Map<K, V>> createSpecific(EncoderContext context, Argument<? extends Map<K, V>> type)
        throws SerdeException {
        Argument<Object> valueType = valueType(type);
        Serializer<Object> valueSerializer = context.findSerializer(valueType)
            .createSpecific(context, valueType);
        return new Serializer<>() {

            @Override
            public void serialize(Encoder encoder, EncoderContext encoderContext,
                                  Argument<? extends Map<K, V>> mapType, Map<K, V> value) throws IOException {
                // Never asked to write a null: serialization writes an absent map itself.
                Encoder object = encoder.encodeObject(mapType);
                scala.collection.Iterator<Tuple2<K, V>> entries = value.iterator();
                while (entries.hasNext()) {
                    Tuple2<K, V> entry = entries.next();
                    String key = key(encoderContext, entry._1());
                    try {
                        object.encodeKey(key);
                        V entryValue = entry._2();
                        if (entryValue == null) {
                            object.encodeNull();
                        } else {
                            valueSerializer.serialize(object, encoderContext, valueType, entryValue);
                        }
                    } catch (SerdeException e) {
                        e.getPath().add(ReferencePath.ofMap(value.getClass(), mapType, key));
                        throw e;
                    }
                }
                object.finishStructure();
            }

            @Override
            public boolean isEmpty(EncoderContext encoderContext, @Nullable Map<K, V> value) {
                return value == null || value.isEmpty();
            }
        };
    }

    private static String key(EncoderContext context, @Nullable Object key) throws SerdeException {
        if (key == null) {
            // What serialization says for a java.util.Map; String.valueOf wrote "null".
            throw new SerdeException("Null key for a Map not allowed in JSON");
        }
        if (key instanceof CharSequence text) {
            return text.toString();
        }
        if (key instanceof scala.reflect.Enum enumKey) {
            if (!(key instanceof EnumValue)) {
                // A case that carries data has its case's name, which every instance shares:
                // Circle(1) and Circle(2) would both be written as the field "Circle".
                throw new SerdeException("Cannot write [" + key + "] as a Map key: an enum case that carries "
                    + "data has no name of its own, so two such keys would be written as the same field");
            }
            return ScalaEnums.caseName(enumKey);
        }
        try {
            return context.getConversionService().convertRequired(key, String.class);
        } catch (ConversionErrorException e) {
            throw new SerdeException("Error converting Map key [" + key + "] to String: " + e.getMessage(), e);
        }
    }

    private static Argument<Object> valueType(Argument<?> type) {
        Argument<?>[] parameters = type.getTypeParameters();
        @SuppressWarnings("unchecked")
        Argument<Object> value = (Argument<Object>)
            (parameters.length == 2 ? parameters[1] : Argument.OBJECT_ARGUMENT);
        return value;
    }
}
