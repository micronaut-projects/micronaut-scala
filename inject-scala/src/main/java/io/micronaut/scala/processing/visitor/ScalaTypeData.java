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
package io.micronaut.scala.processing.visitor;

import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.IntStream;

/**
 * A reduced Scala type model used by the Element API wrappers.
 *
 * @param name The JVM type name
 * @param primitive Whether the type is primitive
 * @param arrayDimensions The array dimensions
 * @param interfaceType Whether the type is an interface
 * @param typeArguments The type arguments
 * @param superType The compiler-resolved super type
 * @param interfaces The compiler-resolved interface types
 * @param annotations The compiler-resolved annotations
 * @param annotatedTypeUse Whether the type reference has type-use annotations
 * @param nativeType The native Scala compiler object
 * @param genericPlaceholder Whether this type is a generic placeholder
 * @param variableName The generic placeholder variable name
 * @param bounds The generic placeholder bounds
 * @param wildcard Whether this type is a wildcard
 * @param upperBounds The wildcard upper bounds
 * @param lowerBounds The wildcard lower bounds
 * @param boundAnnotations For the type a variable with annotations of its own is bound to, the
 *     annotations of that type alone, which {@code annotations} has together with the variable's
 * @param componentType For an array, the type of its elements, whose annotations are its own:
 *     {@code annotations} are those of the array alone
 */
@SuppressWarnings("ParameterNumber")
public record ScalaTypeData(
    String name,
    boolean primitive,
    int arrayDimensions,
    boolean interfaceType,
    Map<String, ScalaTypeData> typeArguments,
    @Nullable ScalaTypeData superType,
    List<ScalaTypeData> interfaces,
    List<ScalaAnnotationData> annotations,
    boolean annotatedTypeUse,
    @Nullable Object nativeType,
    boolean genericPlaceholder,
    @Nullable String variableName,
    List<ScalaTypeData> bounds,
    boolean wildcard,
    List<ScalaTypeData> upperBounds,
    List<ScalaTypeData> lowerBounds,
    List<ScalaAnnotationData> boundAnnotations,
    @Nullable ScalaTypeData componentType
) implements ScalaAnnotatedElementData {

    public ScalaTypeData {
        typeArguments = typeArguments == null ? Collections.emptyMap() : Collections.unmodifiableMap(typeArguments);
        interfaces = interfaces == null ? Collections.emptyList() : List.copyOf(interfaces);
        annotations = annotations == null ? Collections.emptyList() : List.copyOf(annotations);
        bounds = bounds == null ? Collections.emptyList() : List.copyOf(bounds);
        upperBounds = upperBounds == null ? Collections.emptyList() : List.copyOf(upperBounds);
        lowerBounds = lowerBounds == null ? Collections.emptyList() : List.copyOf(lowerBounds);
        boundAnnotations = boundAnnotations == null ? Collections.emptyList() : List.copyOf(boundAnnotations);
    }

    @SuppressWarnings("ParameterNumber")
    public ScalaTypeData(
        String name,
        boolean primitive,
        int arrayDimensions,
        boolean interfaceType,
        Map<String, ScalaTypeData> typeArguments,
        @Nullable ScalaTypeData superType,
        List<ScalaTypeData> interfaces,
        List<ScalaAnnotationData> annotations,
        boolean annotatedTypeUse,
        @Nullable Object nativeType,
        boolean genericPlaceholder,
        @Nullable String variableName,
        List<ScalaTypeData> bounds,
        boolean wildcard,
        List<ScalaTypeData> upperBounds,
        List<ScalaTypeData> lowerBounds
    ) {
        this(name, primitive, arrayDimensions, interfaceType, typeArguments, superType, interfaces, annotations, annotatedTypeUse, nativeType, genericPlaceholder, variableName, bounds,
            wildcard, upperBounds, lowerBounds, Collections.emptyList(), null);
    }

    public ScalaTypeData(
        String name,
        boolean primitive,
        int arrayDimensions,
        boolean interfaceType,
        Map<String, ScalaTypeData> typeArguments,
        @Nullable ScalaTypeData superType,
        List<ScalaTypeData> interfaces,
        List<ScalaAnnotationData> annotations,
        boolean annotatedTypeUse,
        @Nullable Object nativeType
    ) {
        this(name, primitive, arrayDimensions, interfaceType, typeArguments, superType, interfaces, annotations, annotatedTypeUse, nativeType, false, null, Collections.emptyList(),
            false, Collections.emptyList(), Collections.emptyList());
    }

    public ScalaTypeData(
        String name,
        boolean primitive,
        int arrayDimensions,
        boolean interfaceType,
        Map<String, ScalaTypeData> typeArguments,
        @Nullable ScalaTypeData superType,
        List<ScalaTypeData> interfaces,
        List<ScalaAnnotationData> annotations,
        boolean annotatedTypeUse,
        @Nullable Object nativeType,
        boolean genericPlaceholder,
        @Nullable String variableName,
        List<ScalaTypeData> bounds
    ) {
        this(name, primitive, arrayDimensions, interfaceType, typeArguments, superType, interfaces, annotations, annotatedTypeUse, nativeType, genericPlaceholder, variableName, bounds,
            false, Collections.emptyList(), Collections.emptyList());
    }

    public ScalaTypeData(
        String name,
        boolean primitive,
        int arrayDimensions,
        boolean interfaceType,
        Map<String, ScalaTypeData> typeArguments,
        @Nullable ScalaTypeData superType,
        List<ScalaTypeData> interfaces
    ) {
        this(name, primitive, arrayDimensions, interfaceType, typeArguments, superType, interfaces, Collections.emptyList(), false, null, false, null, Collections.emptyList(),
            false, Collections.emptyList(), Collections.emptyList());
    }

    public ScalaTypeData(
        String name,
        boolean primitive,
        int arrayDimensions,
        boolean interfaceType,
        Map<String, ScalaTypeData> typeArguments
    ) {
        this(name, primitive, arrayDimensions, interfaceType, typeArguments, null, Collections.emptyList());
    }

    /**
     * Whether this is the same type as another: the same class, the same array dimensions and
     * the same type arguments. Comparing the name alone paired {@code def xs: Array[Int]} with
     * {@code def xs_=(v: Int)}, whose types share the component name {@code int} and nothing else.
     *
     * @param other The other type
     * @return Whether they are the same, apart from their annotations
     */
    public boolean isSameType(ScalaTypeData other) {
        return name.equals(other.name)
            // `A` and `B` both erase to their bound, and are still two types
            && genericPlaceholder == other.genericPlaceholder
            && Objects.equals(variableName, other.variableName)
            && arrayDimensions == other.arrayDimensions
            // The name of `? >: String` is that of its upper bound, as is the one of `? >: Integer`
            && wildcard == other.wildcard
            && areSameTypes(upperBounds, other.upperBounds)
            && areSameTypes(lowerBounds, other.lowerBounds)
            && typeArguments.size() == other.typeArguments.size()
            && typeArguments.entrySet().stream().allMatch(argument -> {
                ScalaTypeData otherArgument = other.typeArguments.get(argument.getKey());
                return otherArgument != null && argument.getValue().isSameType(otherArgument);
            });
    }

    private static boolean areSameTypes(List<ScalaTypeData> types, List<ScalaTypeData> others) {
        return types.size() == others.size()
            && IntStream.range(0, types.size()).allMatch(index -> types.get(index).isSameType(others.get(index)));
    }

    /**
     * An array.
     *
     * @param componentType The type of its elements, which can be an array itself
     * @param annotations The annotations written on the array
     * @param annotatedTypeUse Whether there are any
     * @return The array
     */
    public static ScalaTypeData arrayOf(ScalaTypeData componentType, List<ScalaAnnotationData> annotations, boolean annotatedTypeUse) {
        return new ScalaTypeData(componentType.name, componentType.primitive, componentType.arrayDimensions + 1, componentType.interfaceType, componentType.typeArguments,
            componentType.superType, componentType.interfaces, annotations, annotatedTypeUse, componentType.nativeType, componentType.genericPlaceholder,
            componentType.variableName, componentType.bounds, componentType.wildcard, componentType.upperBounds, componentType.lowerBounds, Collections.emptyList(), componentType);
    }

    /**
     * A copy of this type with its type arguments replaced. This is how a generic type is
     * resolved against a concrete parameterisation.
     *
     * @param newTypeArguments The resolved type arguments
     * @return The copy
     */
    public ScalaTypeData withTypeArguments(Map<String, ScalaTypeData> newTypeArguments) {
        return new ScalaTypeData(name, primitive, arrayDimensions, interfaceType, newTypeArguments, superType, interfaces, annotations, annotatedTypeUse, nativeType,
            genericPlaceholder, variableName, bounds, wildcard, upperBounds, lowerBounds, boundAnnotations,
            componentType == null ? null : componentType.withTypeArguments(newTypeArguments));
    }

    /**
     * The type a wildcard stands for, as a plain type: its name and arguments without the
     * bounds. For {@code ? <: Number} that is {@code Number} and for {@code ? >: Book} it is
     * {@code Book}, as Core resolves a wildcard argument; for an unbounded wildcard written
     * for a bounded parameter -- {@code Bounded[?]} with {@code T <: Number} -- it is the
     * parameter's bound, while {@link #upperBounds()} keeps the {@code Object} that was
     * written. A type that is not a wildcard is its own resolution.
     *
     * @return The resolved type
     */
    public ScalaTypeData resolved() {
        if (!wildcard) {
            return this;
        }
        if (!lowerBounds.isEmpty()) {
            return lowerBounds.get(0).resolved();
        }
        Object resolvedNativeType = upperBounds.stream()
            .filter(bound -> bound.name().equals(name))
            .map(ScalaTypeData::nativeType)
            .findFirst()
            .orElse(null);
        return new ScalaTypeData(name, primitive, arrayDimensions, interfaceType, typeArguments, superType, interfaces, annotations, annotatedTypeUse, resolvedNativeType,
            false, null, Collections.emptyList(), false, Collections.emptyList(), Collections.emptyList(), boundAnnotations, componentType);
    }

    /**
     * This type with other array dimensions: that of its elements for fewer, and an array of
     * this for more.
     *
     * @param dimensions The number of dimensions
     * @return The type
     */
    public ScalaTypeData withArrayDimensions(int dimensions) {
        if (dimensions == arrayDimensions) {
            return this;
        }
        if (dimensions > arrayDimensions) {
            return arrayOf(withArrayDimensions(dimensions - 1), Collections.emptyList(), false);
        }
        if (componentType != null) {
            return componentType.withArrayDimensions(dimensions);
        }
        return new ScalaTypeData(name, primitive, dimensions, interfaceType, typeArguments, superType, interfaces, annotations, annotatedTypeUse, nativeType, genericPlaceholder,
            variableName, bounds, wildcard, upperBounds, lowerBounds, boundAnnotations, null);
    }

    /**
     * This type as an interface, for one known to be implemented when nothing else says what
     * it is.
     *
     * @return The type as an interface
     */
    public ScalaTypeData asInterface() {
        if (interfaceType) {
            return this;
        }
        return new ScalaTypeData(name, primitive, arrayDimensions, true, typeArguments, superType, interfaces, annotations, annotatedTypeUse, nativeType, genericPlaceholder,
            variableName, bounds, wildcard, upperBounds, lowerBounds, boundAnnotations, componentType);
    }
}
