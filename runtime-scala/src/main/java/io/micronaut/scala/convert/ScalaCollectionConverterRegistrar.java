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
package io.micronaut.scala.convert;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.MutableConversionService;
import io.micronaut.core.convert.TypeConverter;
import io.micronaut.core.convert.TypeConverterRegistrar;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.CollectionUtils;
import org.jspecify.annotations.Nullable;
import scala.Tuple2;
import scala.collection.mutable.Builder;
import scala.jdk.javaapi.CollectionConverters;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.SequencedCollection;
import java.util.SequencedMap;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Converters for Scala collection types and {@code Option}.
 *
 * <p>Every converter into a Scala collection produces an independent copy rather than a view over
 * the Java collection it was given. Micronaut hands these converters a container-owned collection,
 * and a view over it would let a later mutation change the value already injected into a bean. The
 * mutable targets copy into a mutable Scala collection, so the bean still owns something it can
 * modify; the mutation simply does not travel back. The Scala-to-Java converters wrap instead when
 * nothing has to be converted and the view is an instance of the requested type: there the caller
 * owns the source, and wrapping is the cheaper, expected behaviour of
 * {@code CollectionConverters}.</p>
 *
 * <p>Core finds a converter by walking the requested target type's supertypes, so a converter
 * registered for {@code scala.collection.Iterable} is also asked for {@code ArrayBuffer},
 * {@code TreeSet} or any other collection below it. Each converter here therefore builds exactly
 * the requested type -- through the type's companion, see {@link ScalaCollectionFactory} -- or
 * declines; it never answers with a value of some other type, which Core would hand back as the
 * requested one.</p>
 */
@Internal
public final class ScalaCollectionConverterRegistrar implements TypeConverterRegistrar {

    private static final boolean REACTIVE_PRESENT = ClassUtils.isPresent(
        "io.micronaut.core.async.publisher.Publishers", ScalaCollectionConverterRegistrar.class.getClassLoader());

    @Override
    public void register(MutableConversionService conversionService) {
        new Converters(conversionService).register();
        new ScalaValueConverters(conversionService).register();
        if (REACTIVE_PRESENT) {
            ScalaFutureConverters.register(conversionService);
        }
    }

    /**
     * The converters, holding the conversion service they convert elements with. Captured at
     * registration rather than kept in a mutable field of the registrar.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static final class Converters {

        /**
         * The Scala collection targets registered for each source explicitly. Every other
         * collection type reaches the same converter through Core's supertype walk; naming these
         * keeps the common lookups from depending on it.
         */
        private static final List<Class<?>> SCALA_TARGETS = List.of(
            scala.collection.Iterable.class,
            scala.collection.Seq.class,
            scala.collection.Set.class,
            scala.collection.IndexedSeq.class,
            scala.collection.mutable.Iterable.class,
            scala.collection.mutable.Seq.class,
            scala.collection.mutable.Set.class,
            scala.collection.mutable.Buffer.class,
            scala.collection.mutable.IndexedSeq.class,
            scala.collection.immutable.Iterable.class,
            scala.collection.immutable.Seq.class,
            scala.collection.immutable.Set.class,
            scala.collection.immutable.IndexedSeq.class,
            scala.collection.immutable.List.class,
            scala.collection.immutable.Vector.class
        );

        private static final List<Class<?>> SCALA_MAP_TARGETS = List.of(
            scala.collection.Map.class,
            scala.collection.mutable.Map.class,
            scala.collection.immutable.Map.class
        );

        private final MutableConversionService conversionService;

        Converters(MutableConversionService conversionService) {
            this.conversionService = conversionService;
        }

        void register() {
            TypeConverter<Collection, Object> fromCollection =
                (collection, targetType, context) -> (Optional) toScalaCollection(collection, targetType, context);
            for (Class<?> target : SCALA_TARGETS) {
                conversionService.addConverter(Collection.class, (Class<Object>) target, fromCollection);
            }
            TypeConverter<Map, Object> fromMap =
                (map, targetType, context) -> (Optional) toScalaMap(map, targetType, context);
            for (Class<?> target : SCALA_MAP_TARGETS) {
                conversionService.addConverter(Map.class, (Class<Object>) target, fromMap);
            }
            // One Scala collection to another: List to Set, or Seq[String] to Vector[Int]. A Scala
            // map is also a Scala Iterable, of pairs, so this covers map-to-map as well. It is
            // not asked when the value is already an instance of the target -- a List[String]
            // for a Seq[Int] -- because Core returns such a value before looking for a
            // converter, except for a java.lang.Iterable or java.util.Map.
            conversionService.addConverter(scala.collection.Iterable.class, scala.collection.Iterable.class,
                (iterable, targetType, context) -> toScalaCollection(CollectionConverters.asJavaCollection(iterable), targetType, context));
            conversionService.addConverter(Object[].class, scala.collection.Iterable.class,
                (array, targetType, context) -> toScalaCollection(Arrays.asList(array), targetType, context));
            // A comma-separated value, which Core splits for a java.util.List target.
            conversionService.addConverter(CharSequence.class, scala.collection.Iterable.class,
                (text, targetType, context) -> toScalaCollection(Arrays.asList(text.toString().split(",", -1)), targetType, context));
            // There is deliberately no Object -> Scala collection converter, as Core has for
            // java.util.List: a Scala Map is a scala.collection.Iterable, and the property
            // resolver gathers a map from its flattened sub-properties only when no converter
            // from Object reaches the target -- with one, app.limits.small=10 no longer bound
            // to a Map member.

            conversionService.addConverter(scala.collection.Iterable.class, Iterable.class,
                (iterable, targetType, context) -> toJavaCollection(iterable, (Class) targetType, context));
            conversionService.addConverter(scala.collection.Iterable.class, Collection.class,
                (iterable, targetType, context) -> toJavaCollection(iterable, (Class) targetType, context));
            conversionService.addConverter(scala.collection.Map.class, Map.class,
                (map, targetType, context) -> toJavaMap(map, targetType, context));

            // Each Option converter is also asked for Some and None, its subtypes, and checks
            // that what it made is one: None is not a Some.
            conversionService.addConverter(Optional.class, scala.Option.class,
                (optional, targetType, context) -> {
                    Optional<scala.Option> option = optional.isPresent()
                        ? some(optional.get(), context)
                        : Optional.of(scala.Option.empty());
                    return option.filter(targetType::isInstance);
                });
            conversionService.addConverter(Object.class, scala.Option.class,
                (value, targetType, context) -> option(value, context).filter(targetType::isInstance));
            // Core's own Iterable -> Object is found before Object -> Option, because Core walks
            // the source type's supertypes first. It takes a list as a single value, so an
            // Option[List[Int]] bound from a list got its first element, or nothing.
            conversionService.addConverter(Iterable.class, scala.Option.class,
                (value, targetType, context) -> option(value, context).filter(targetType::isInstance));
            // Without this an Option reached Core's Object -> Optional, which wrapped the Option
            // itself: None became Optional.of(None).
            conversionService.addConverter(scala.Option.class, Optional.class, this::toOptional);
        }

        /**
         * An {@code Option} as a {@code java.util.Optional}: the converter's result is itself an
         * optional, which is empty only when the content cannot be converted.
         */
        private Optional<Optional> toOptional(scala.Option<?> option, Class<Optional> targetType, ConversionContext context) {
            Object value = option.isEmpty() ? null : option.get();
            Optional<Optional<Object>> converted = convertValue(value, context.getFirstTypeVariable().orElse(null), context);
            if (converted.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(converted.get());
        }

        private Optional<scala.Option> option(@Nullable Object value, ConversionContext context) {
            if (value == null || isEmptyDefault(value)) {
                return Optional.of(scala.Option.empty());
            }
            return some(value, context);
        }

        private Optional<scala.Option> some(Object value, ConversionContext context) {
            Argument<?> valueType = context.getFirstTypeVariable().orElse(null);
            if (valueType == null || valueType.getType() == Object.class) {
                return Optional.of(scala.Option.apply(value));
            }
            return convertValue(value, valueType, context).map(converted -> scala.Option.apply(converted.orElse(null)));
        }

        /**
         * Whether a source value is Micronaut's "no value" marker.
         *
         * <p>An empty string is how an absent value is written in annotation members --
         * {@code @Bindable(defaultValue = "")}, {@code @Value("${x:}")} -- and core converts that
         * marker to the target type rather than special-casing it. Converting it to
         * {@code Some("")} would make an unset property indistinguishable from one explicitly set
         * to the empty string, and would make an {@code Option} constructor parameter with no
         * value present arrive as {@code Some("")} rather than {@code None}. A
         * {@code java.util.Optional} that is present has already said there is a value, so this
         * applies only to a raw value.</p>
         */
        private static boolean isEmptyDefault(Object value) {
            return value instanceof CharSequence text && text.isEmpty();
        }

        private Optional<scala.collection.Iterable> toScalaCollection(Collection<?> source,
                                                                      Class<?> targetType,
                                                                      ConversionContext context) {
            ScalaCollectionFactory factory = ScalaCollectionFactory.forType(targetType);
            if (factory == null) {
                return Optional.empty();
            }
            Builder<Object, Object> builder = factory.newBuilder();
            builder.sizeHint(source.size());
            try {
                boolean added = factory.isMap()
                    ? addEntries(builder, source, context)
                    : addElements(builder, source, factory.getFixedElementType(), context);
                return added ? checked(builder.result(), targetType) : Optional.empty();
            } catch (ClassCastException | IllegalArgumentException e) {
                // The builder refused an element: one with no natural ordering, or a null, for
                // a sorted target.
                context.reject(source, e);
                return Optional.empty();
            }
        }

        /**
         * Adds the pairs of a source collection to a map builder, converting each key and value.
         *
         * @return Whether every element was a pair whose key and value converted
         */
        private boolean addEntries(Builder<Object, Object> builder, Collection<?> source, ConversionContext context) {
            Argument<?>[] typeParameters = context.getTypeParameters();
            Argument<?> keyType = typeParameters.length > 0 ? typeParameters[0] : null;
            Argument<?> valueType = typeParameters.length > 1 ? typeParameters[1] : null;
            for (Object element : source) {
                if (!(element instanceof Tuple2<?, ?> entry)
                    || !addEntry(builder, entry._1(), entry._2(), keyType, valueType, context)) {
                    return false;
                }
            }
            return true;
        }

        /**
         * Adds the elements of a source collection to a builder, converting each to the declared
         * element type, or to the one element type the companion builds when none is declared.
         *
         * @return Whether every element converted
         */
        private boolean addElements(Builder<Object, Object> builder,
                                    Collection<?> source,
                                    @Nullable Class<?> fixedElementType,
                                    ConversionContext context) {
            Argument<?> elementType = context.getFirstTypeVariable()
                .orElse(fixedElementType == null ? null : Argument.of(fixedElementType));
            for (Object element : source) {
                Optional<Optional<Object>> converted = convertValue(element, elementType, context);
                if (converted.isEmpty()) {
                    return false;
                }
                builder.addOne(converted.get().orElse(null));
            }
            return true;
        }

        private Optional<scala.collection.Iterable> toScalaMap(Map<?, ?> map, Class<?> targetType, ConversionContext context) {
            ScalaCollectionFactory factory = ScalaCollectionFactory.forType(targetType);
            if (factory == null || !factory.isMap()) {
                return Optional.empty();
            }
            Argument<?>[] typeParameters = context.getTypeParameters();
            Argument<?> keyType = typeParameters.length > 0 ? typeParameters[0] : null;
            Argument<?> valueType = typeParameters.length > 1 ? typeParameters[1] : null;
            Builder<Object, Object> builder = factory.newBuilder();
            builder.sizeHint(map.size());
            try {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!addEntry(builder, entry.getKey(), entry.getValue(), keyType, valueType, context)) {
                        return Optional.empty();
                    }
                }
                return checked(builder.result(), targetType);
            } catch (ClassCastException | IllegalArgumentException e) {
                context.reject(map, e);
                return Optional.empty();
            }
        }

        private boolean addEntry(Builder<Object, Object> builder,
                                 @Nullable Object key,
                                 @Nullable Object value,
                                 @Nullable Argument<?> keyType,
                                 @Nullable Argument<?> valueType,
                                 ConversionContext context) {
            Optional<Optional<Object>> convertedKey = convertValue(key, keyType, context);
            if (convertedKey.isEmpty()) {
                return false;
            }
            Optional<Optional<Object>> convertedValue = convertValue(value, valueType, context);
            if (convertedValue.isEmpty()) {
                return false;
            }
            builder.addOne(new Tuple2<>(convertedKey.get().orElse(null), convertedValue.get().orElse(null)));
            return true;
        }

        private static Optional<scala.collection.Iterable> checked(Object result, Class<?> targetType) {
            return targetType.isInstance(result) ? Optional.of((scala.collection.Iterable) result) : Optional.empty();
        }

        private Optional<Collection> toJavaCollection(scala.collection.Iterable<?> iterable,
                                                      Class<? extends Iterable> targetType,
                                                      ConversionContext context) {
            Argument<?> elementType = context.getFirstTypeVariable().orElse(null);
            boolean convertsElements = elementType != null && elementType.getType() != Object.class;
            if (!convertsElements) {
                Collection<?> view = view(iterable, targetType);
                if (targetType.isInstance(view)) {
                    return Optional.of(view);
                }
            }
            List<Object> converted = new ArrayList<>(iterable.knownSize() > 0 ? iterable.knownSize() : 10);
            scala.collection.Iterator<?> elements = iterable.iterator();
            while (elements.hasNext()) {
                Object element = elements.next();
                Optional<Optional<Object>> convertedElement = convertValue(element, elementType, context);
                if (convertedElement.isEmpty()) {
                    return Optional.empty();
                }
                converted.add(convertedElement.get().orElse(null));
            }
            if (targetType == Iterable.class || targetType == Collection.class) {
                return Optional.of(converted);
            }
            if (targetType == Set.class) {
                // A Set rather than Core's HashSet, so a Scala collection's order survives.
                return Optional.of(new LinkedHashSet<>(converted));
            }
            try {
                if (targetType == SortedSet.class || targetType == NavigableSet.class) {
                    return Optional.of(new TreeSet<>(converted));
                }
            } catch (ClassCastException | NullPointerException e) {
                // Elements with no natural ordering, or a null one.
                context.reject(iterable, e);
                return Optional.empty();
            }
            return CollectionUtils.convertCollection((Class) targetType, converted)
                .filter(targetType::isInstance)
                .map(Collection.class::cast);
        }

        private static Collection<?> view(scala.collection.Iterable<?> iterable, Class<?> targetType) {
            if (iterable instanceof scala.collection.Seq<?> seq && (targetType == List.class || targetType == SequencedCollection.class)) {
                return CollectionConverters.asJava(seq);
            }
            if (iterable instanceof scala.collection.Set<?> set && targetType == Set.class) {
                return CollectionConverters.asJava(set);
            }
            return CollectionConverters.asJavaCollection(iterable);
        }

        /**
         * A Scala map as a Java map.
         *
         * <p>A {@code scala.collection.Map} is a {@code scala.collection.Iterable} of tuples, so
         * without this the only candidate converter was the one to {@code Collection} -- which
         * does not produce a {@code Map}, so the conversion simply failed and anything asking a
         * Scala bean for a {@code Map} (the metadata a {@code @ConfigurationProperties} writer
         * reads, an HTTP body serialized from a returned map) got nothing back.</p>
         *
         * <p>Wrapping is the documented behaviour in this direction, so the view is returned
         * whenever the target is {@code java.util.Map} and states no key or value type. Otherwise
         * the entries are converted into a map of the requested type.</p>
         */
        private Optional<Map> toJavaMap(scala.collection.Map<?, ?> map, Class<Map> targetType, ConversionContext context) {
            Argument<?>[] typeParameters = context.getTypeParameters();
            Argument<?> keyType = typeParameters.length > 0 ? typeParameters[0] : null;
            Argument<?> valueType = typeParameters.length > 1 ? typeParameters[1] : null;
            boolean convertsEntries = (keyType != null && keyType.getType() != Object.class)
                || (valueType != null && valueType.getType() != Object.class);
            if (!convertsEntries && targetType == Map.class) {
                return Optional.of(CollectionConverters.asJava((scala.collection.Map<Object, Object>) map));
            }
            Map<Object, Object> converted = newJavaMap(targetType, map.knownSize());
            if (converted == null) {
                return Optional.empty();
            }
            scala.collection.Iterator<? extends Tuple2<?, ?>> entries = map.iterator();
            while (entries.hasNext()) {
                Tuple2<?, ?> entry = entries.next();
                Optional<Optional<Object>> key = convertValue(entry._1(), keyType, context);
                if (key.isEmpty()) {
                    return Optional.empty();
                }
                Optional<Optional<Object>> value = convertValue(entry._2(), valueType, context);
                if (value.isEmpty()) {
                    return Optional.empty();
                }
                try {
                    converted.put(key.get().orElse(null), value.get().orElse(null));
                } catch (NullPointerException | ClassCastException e) {
                    // A null key or value in a map that does not take one, or a key with no
                    // natural ordering in a sorted one.
                    context.reject(map, e);
                    return Optional.empty();
                }
            }
            return Optional.of(converted);
        }

        private static @Nullable Map<Object, Object> newJavaMap(Class<?> targetType, int size) {
            if (targetType == Map.class || targetType == SequencedMap.class || targetType == LinkedHashMap.class) {
                return size > 0 ? CollectionUtils.newLinkedHashMap(size) : new LinkedHashMap<>();
            }
            if (targetType == SortedMap.class || targetType == NavigableMap.class || targetType == TreeMap.class) {
                return new TreeMap<>();
            }
            if (targetType == ConcurrentMap.class || targetType == ConcurrentHashMap.class) {
                return new ConcurrentHashMap<>();
            }
            if (targetType.isInterface() || java.lang.reflect.Modifier.isAbstract(targetType.getModifiers())) {
                return null;
            }
            try {
                Object instance = targetType.getConstructor().newInstance();
                return instance instanceof Map ? (Map<Object, Object>) instance : null;
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }

        /**
         * One element, key or value converted to its declared type, with the caller's context.
         *
         * <p>The context is derived from the caller's rather than created afresh, so the
         * locale, charset and formatting annotations of the conversion reach each element, and
         * an element that cannot be converted is reported against the caller's context.</p>
         *
         * @return empty when the value cannot be converted; otherwise the converted value, which
         *         is empty for a {@code null} element -- a Scala collection may hold one
         */
        @SuppressWarnings("ReferenceEquality") // whether the element's converter recorded an error of its own
        private Optional<Optional<Object>> convertValue(@Nullable Object value,
                                                        @Nullable Argument<?> type,
                                                        ConversionContext context) {
            if (value == null) {
                return Optional.of(Optional.empty());
            }
            if (type == null || type.getType() == Object.class) {
                return Optional.of(Optional.of(value));
            }
            if (type.getTypeParameters().length == 0 && ReflectionUtils.getWrapperType(type.getType()).isInstance(value)) {
                return Optional.of(Optional.of(value));
            }
            ArgumentConversionContext<?> elementContext = context.with(type);
            Object lastError = context.getLastError().orElse(null);
            Optional<?> converted = conversionService.convert(value, elementContext);
            if (converted.isEmpty()) {
                // The element's own converter may already have said why; only say something
                // when it did not.
                if (context.getLastError().orElse(null) == lastError) {
                    context.reject(value, new ConversionErrorException(type,
                        new IllegalArgumentException("Cannot convert [" + value + "] to " + type.getType().getName())));
                }
                return Optional.empty();
            }
            return Optional.of(Optional.of(converted.get()));
        }
    }
}
