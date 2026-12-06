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
import org.jspecify.annotations.Nullable;
import scala.Tuple2;
import scala.collection.EvidenceIterableFactory;
import scala.collection.IterableFactory;
import scala.collection.MapFactory;
import scala.collection.SortedIterableFactory;
import scala.collection.SortedMapFactory;
import scala.collection.SpecificIterableFactory;
import scala.collection.mutable.Builder;
import scala.math.Ordering;
import scala.reflect.ClassTag$;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Builds the Scala collection a member declares, whatever that declaration names.
 *
 * <p>Every Scala collection type has a companion object that knows how to build it, and that
 * companion is the only thing that does: the declared type is often a trait ({@code Seq},
 * {@code mutable.Buffer}) whose companion picks the implementation, and the concrete types
 * ({@code ArrayBuffer}, {@code TreeSet}) have no public constructor to call instead. Asking the
 * companion is therefore what makes a conversion produce an instance of the requested type,
 * rather than of some supertype that happened to have a converter registered -- which Core
 * then hands back as the requested type, and which fails with a {@code ClassCastException}
 * where it is used.</p>
 *
 * <p>The standard library's companions are referenced directly, so finding them needs no
 * reflection -- which a native image would need metadata for. Only a collection of an
 * application's own is found through its {@code MODULE$} field. A sorted collection is built
 * with the elements' natural ordering, which is what an author who declares one without saying
 * otherwise gets from Scala too.</p>
 *
 * <p>Every standard companion shape is covered: {@code IterableFactory} (with its
 * {@code SeqFactory} and strict-optimized refinements), {@code SortedIterableFactory},
 * {@code EvidenceIterableFactory} (the {@code ClassTag} ones behind {@code ArraySeq}),
 * {@code SpecificIterableFactory} ({@code WrappedString}), {@code MapFactory} and
 * {@code SortedMapFactory}. A type whose companion is none of these -- {@code IntMap},
 * {@code LongMap}, a {@code Range}, a view -- or whose companion builds some other type has no
 * factory here, and neither has a {@code BitSet}.</p>
 */
@Internal
public final class ScalaCollectionFactory {

    private static final Ordering<Object> NATURAL_ORDERING = naturalOrdering();

    private static final Map<Class<?>, Object> KNOWN_COMPANIONS = knownCompanions();

    private static final ClassValue<Optional<ScalaCollectionFactory>> FACTORIES = new ClassValue<>() {
        @Override
        protected Optional<ScalaCollectionFactory> computeValue(Class<?> type) {
            return Optional.ofNullable(resolve(type));
        }
    };

    private final boolean map;
    private final @Nullable Class<?> elementType;
    private final Supplier<Builder<Object, Object>> builders;

    private ScalaCollectionFactory(boolean map, Supplier<Builder<Object, Object>> builders) {
        this(map, null, builders);
    }

    private ScalaCollectionFactory(boolean map, @Nullable Class<?> elementType,
                                   Supplier<Builder<Object, Object>> builders) {
        this.map = map;
        this.elementType = elementType;
        this.builders = builders;
    }

    /**
     * The element type the collection fixes, for one whose companion builds a single element
     * type -- a {@code WrappedString} holds {@code Char}s -- and so has no type argument that
     * says it.
     *
     * @return The element type, or {@code null} when the declared type arguments say it
     */
    public @Nullable Class<?> getFixedElementType() {
        return elementType;
    }

    /**
     * The factory for a Scala collection type.
     *
     * @param type The type a member declares
     * @return The factory, or {@code null} when the type is not a Scala collection whose
     *         companion can build it
     */
    public static @Nullable ScalaCollectionFactory forType(Class<?> type) {
        return FACTORIES.get(type).orElse(null);
    }

    /**
     * Whether the collection built is a map.
     *
     * @return {@code true} when the builder takes {@code Tuple2} entries
     */
    public boolean isMap() {
        return map;
    }

    /**
     * A new builder. The result is an instance of the type this factory was resolved for.
     *
     * @return The builder
     */
    public Builder<Object, Object> newBuilder() {
        return builders.get();
    }

    @SuppressWarnings("unchecked")
    private static Ordering<Object> naturalOrdering() {
        // Never given a null: NaturallySortedBuilder refuses one before it gets here.
        Comparator<Object> natural = (left, right) -> ((Comparable<Object>) left).compareTo(right);
        return scala.math.Ordering$.MODULE$.comparatorToOrdering(natural);
    }

    private static @Nullable ScalaCollectionFactory resolve(Class<?> type) {
        if (!scala.collection.Iterable.class.isAssignableFrom(type)
            // A BitSet's element values size its storage, so it is not built from values that
            // arrive from outside.
            || scala.collection.BitSet.class.isAssignableFrom(type)) {
            return null;
        }
        Object companion = KNOWN_COMPANIONS.get(type);
        if (companion == null) {
            companion = companionOf(type);
        }
        ScalaCollectionFactory factory = companion == null ? null : of(companion, fixedElementType(type));
        if (factory == null) {
            return null;
        }
        // A companion may build something other than its own type -- a view's builds the
        // collection it views -- and that would reach the caller as the declared type.
        try {
            return type.isInstance(factory.newBuilder().result()) ? factory : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static @Nullable ScalaCollectionFactory of(Object companion, @Nullable Class<?> elementType) {
        if (companion instanceof SpecificIterableFactory factory) {
            return new ScalaCollectionFactory(false, elementType, () -> factory.newBuilder());
        }
        if (companion instanceof IterableFactory factory) {
            return new ScalaCollectionFactory(false, () -> factory.newBuilder());
        }
        if (companion instanceof SortedIterableFactory factory) {
            return new ScalaCollectionFactory(false,
                () -> new NaturallySortedBuilder(factory.newBuilder(NATURAL_ORDERING), false));
        }
        if (companion instanceof EvidenceIterableFactory factory) {
            return new ScalaCollectionFactory(false, () -> factory.newBuilder(ClassTag$.MODULE$.AnyRef()));
        }
        if (companion instanceof MapFactory factory) {
            return new ScalaCollectionFactory(true, () -> factory.newBuilder());
        }
        if (companion instanceof SortedMapFactory factory) {
            return new ScalaCollectionFactory(true,
                () -> new NaturallySortedBuilder(factory.newBuilder(NATURAL_ORDERING), true));
        }
        return null;
    }

    /**
     * The element type a collection fixes rather than declares: what a {@code WrappedString}
     * holds, which no type argument says.
     */
    private static @Nullable Class<?> fixedElementType(Class<?> type) {
        return scala.collection.immutable.WrappedString.class.isAssignableFrom(type) ? Character.class : null;
    }

    private static @Nullable Object companionOf(Class<?> type) {
        try {
            Class<?> companionClass = Class.forName(type.getName() + "$", false, type.getClassLoader());
            Field module = companionClass.getField("MODULE$");
            if (!Modifier.isStatic(module.getModifiers())) {
                return null;
            }
            return module.get(null);
        } catch (ReflectiveOperationException | LinkageError | SecurityException e) {
            return null;
        }
    }

    @SuppressWarnings("deprecation") // Stream, mutable.ListMap and OpenHashMap are deprecated, not gone
    private static Map<Class<?>, Object> knownCompanions() {
        Map<Class<?>, Object> companions = new HashMap<>();
        companions.put(scala.collection.Iterable.class, scala.collection.Iterable$.MODULE$);
        companions.put(scala.collection.Seq.class, scala.collection.Seq$.MODULE$);
        companions.put(scala.collection.IndexedSeq.class, scala.collection.IndexedSeq$.MODULE$);
        companions.put(scala.collection.LinearSeq.class, scala.collection.LinearSeq$.MODULE$);
        companions.put(scala.collection.Set.class, scala.collection.Set$.MODULE$);
        companions.put(scala.collection.SortedSet.class, scala.collection.SortedSet$.MODULE$);
        companions.put(scala.collection.Map.class, scala.collection.Map$.MODULE$);
        companions.put(scala.collection.SeqMap.class, scala.collection.SeqMap$.MODULE$);
        companions.put(scala.collection.SortedMap.class, scala.collection.SortedMap$.MODULE$);
        companions.put(scala.collection.View.class, scala.collection.View$.MODULE$);
        companions.put(scala.collection.MapView.class, scala.collection.MapView$.MODULE$);
        companions.put(scala.collection.concurrent.TrieMap.class, scala.collection.concurrent.TrieMap$.MODULE$);

        companions.put(scala.collection.immutable.Iterable.class, scala.collection.immutable.Iterable$.MODULE$);
        companions.put(scala.collection.immutable.Seq.class, scala.collection.immutable.Seq$.MODULE$);
        companions.put(scala.collection.immutable.IndexedSeq.class, scala.collection.immutable.IndexedSeq$.MODULE$);
        companions.put(scala.collection.immutable.LinearSeq.class, scala.collection.immutable.LinearSeq$.MODULE$);
        companions.put(scala.collection.immutable.List.class, scala.collection.immutable.List$.MODULE$);
        companions.put(scala.collection.immutable.Vector.class, scala.collection.immutable.Vector$.MODULE$);
        companions.put(scala.collection.immutable.Queue.class, scala.collection.immutable.Queue$.MODULE$);
        companions.put(scala.collection.immutable.LazyList.class, scala.collection.immutable.LazyList$.MODULE$);
        companions.put(scala.collection.immutable.ArraySeq.class, scala.collection.immutable.ArraySeq$.MODULE$);
        companions.put(scala.collection.immutable.Set.class, scala.collection.immutable.Set$.MODULE$);
        companions.put(scala.collection.immutable.HashSet.class, scala.collection.immutable.HashSet$.MODULE$);
        companions.put(scala.collection.immutable.ListSet.class, scala.collection.immutable.ListSet$.MODULE$);
        companions.put(scala.collection.immutable.SortedSet.class, scala.collection.immutable.SortedSet$.MODULE$);
        companions.put(scala.collection.immutable.TreeSet.class, scala.collection.immutable.TreeSet$.MODULE$);
        companions.put(scala.collection.immutable.Map.class, scala.collection.immutable.Map$.MODULE$);
        companions.put(scala.collection.immutable.HashMap.class, scala.collection.immutable.HashMap$.MODULE$);
        companions.put(scala.collection.immutable.ListMap.class, scala.collection.immutable.ListMap$.MODULE$);
        companions.put(scala.collection.immutable.VectorMap.class, scala.collection.immutable.VectorMap$.MODULE$);
        companions.put(scala.collection.immutable.SeqMap.class, scala.collection.immutable.SeqMap$.MODULE$);
        companions.put(scala.collection.immutable.SortedMap.class, scala.collection.immutable.SortedMap$.MODULE$);
        companions.put(scala.collection.immutable.TreeMap.class, scala.collection.immutable.TreeMap$.MODULE$);
        companions.put(scala.collection.immutable.TreeSeqMap.class, scala.collection.immutable.TreeSeqMap$.MODULE$);
        companions.put(scala.collection.immutable.WrappedString.class, scala.collection.immutable.WrappedString$.MODULE$);
        companions.put(scala.collection.immutable.Stream.class, scala.collection.immutable.Stream$.MODULE$);

        companions.put(scala.collection.mutable.Iterable.class, scala.collection.mutable.Iterable$.MODULE$);
        companions.put(scala.collection.mutable.Seq.class, scala.collection.mutable.Seq$.MODULE$);
        companions.put(scala.collection.mutable.IndexedSeq.class, scala.collection.mutable.IndexedSeq$.MODULE$);
        companions.put(scala.collection.mutable.Buffer.class, scala.collection.mutable.Buffer$.MODULE$);
        companions.put(scala.collection.mutable.IndexedBuffer.class, scala.collection.mutable.IndexedBuffer$.MODULE$);
        companions.put(scala.collection.mutable.ArrayBuffer.class, scala.collection.mutable.ArrayBuffer$.MODULE$);
        companions.put(scala.collection.mutable.ListBuffer.class, scala.collection.mutable.ListBuffer$.MODULE$);
        companions.put(scala.collection.mutable.ArrayDeque.class, scala.collection.mutable.ArrayDeque$.MODULE$);
        companions.put(scala.collection.mutable.Queue.class, scala.collection.mutable.Queue$.MODULE$);
        companions.put(scala.collection.mutable.Stack.class, scala.collection.mutable.Stack$.MODULE$);
        companions.put(scala.collection.mutable.Set.class, scala.collection.mutable.Set$.MODULE$);
        companions.put(scala.collection.mutable.HashSet.class, scala.collection.mutable.HashSet$.MODULE$);
        companions.put(scala.collection.mutable.LinkedHashSet.class, scala.collection.mutable.LinkedHashSet$.MODULE$);
        companions.put(scala.collection.mutable.SortedSet.class, scala.collection.mutable.SortedSet$.MODULE$);
        companions.put(scala.collection.mutable.TreeSet.class, scala.collection.mutable.TreeSet$.MODULE$);
        companions.put(scala.collection.mutable.Map.class, scala.collection.mutable.Map$.MODULE$);
        companions.put(scala.collection.mutable.HashMap.class, scala.collection.mutable.HashMap$.MODULE$);
        companions.put(scala.collection.mutable.LinkedHashMap.class, scala.collection.mutable.LinkedHashMap$.MODULE$);
        companions.put(scala.collection.mutable.SeqMap.class, scala.collection.mutable.SeqMap$.MODULE$);
        companions.put(scala.collection.mutable.SortedMap.class, scala.collection.mutable.SortedMap$.MODULE$);
        companions.put(scala.collection.mutable.TreeMap.class, scala.collection.mutable.TreeMap$.MODULE$);
        companions.put(scala.collection.mutable.ArraySeq.class, scala.collection.mutable.ArraySeq$.MODULE$);
        companions.put(scala.collection.mutable.UnrolledBuffer.class, scala.collection.mutable.UnrolledBuffer$.MODULE$);
        companions.put(scala.collection.mutable.PriorityQueue.class, scala.collection.mutable.PriorityQueue$.MODULE$);
        companions.put(scala.collection.mutable.WeakHashMap.class, scala.collection.mutable.WeakHashMap$.MODULE$);
        companions.put(scala.collection.mutable.CollisionProofHashMap.class, scala.collection.mutable.CollisionProofHashMap$.MODULE$);
        companions.put(scala.collection.mutable.ListMap.class, scala.collection.mutable.ListMap$.MODULE$);
        companions.put(scala.collection.mutable.OpenHashMap.class, scala.collection.mutable.OpenHashMap$.MODULE$);
        return companions;
    }

    /**
     * The builder for a collection kept in the natural order of its elements, or of its keys for
     * a map, which refuses a null one itself. The ordering alone would not: Scala's sorted
     * builders add the first element without comparing it to anything, so a null that is the
     * only one would be built into the collection.
     */
    private static final class NaturallySortedBuilder implements Builder<Object, Object> {

        private final Builder<Object, Object> builder;
        private final boolean map;

        NaturallySortedBuilder(Builder<Object, Object> builder, boolean map) {
            this.builder = builder;
            this.map = map;
        }

        @Override
        public NaturallySortedBuilder addOne(@Nullable Object element) {
            Object ordered = map && element instanceof Tuple2<?, ?> entry ? entry._1() : element;
            if (ordered == null) {
                throw new IllegalArgumentException("A sorted collection cannot hold null");
            }
            builder.addOne(element);
            return this;
        }

        @Override
        public void clear() {
            builder.clear();
        }

        @Override
        public Object result() {
            return builder.result();
        }

        @Override
        public void sizeHint(int size) {
            builder.sizeHint(size);
        }
    }
}
