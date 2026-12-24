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
 * @param declarationAnnotations Whether {@code annotations} has those the class declares as well,
 *     which only the type of a member or parameter has, and no type argument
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
    boolean declarationAnnotations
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
            wildcard, upperBounds, lowerBounds, Collections.emptyList(), false);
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
     * A copy of this type with its type arguments replaced. This is how a generic type is
     * resolved against a concrete parameterisation.
     *
     * @param newTypeArguments The resolved type arguments
     * @return The copy
     */
    public ScalaTypeData withTypeArguments(Map<String, ScalaTypeData> newTypeArguments) {
        return new ScalaTypeData(name, primitive, arrayDimensions, interfaceType, newTypeArguments, superType, interfaces, annotations, annotatedTypeUse, nativeType,
            genericPlaceholder, variableName, bounds, wildcard, upperBounds, lowerBounds, boundAnnotations, declarationAnnotations);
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
            false, null, Collections.emptyList(), false, Collections.emptyList(), Collections.emptyList(), boundAnnotations, declarationAnnotations);
    }

    public ScalaTypeData withArrayDimensions(int dimensions) {
        return new ScalaTypeData(name, primitive, dimensions, interfaceType, typeArguments, superType, interfaces, annotations, annotatedTypeUse, nativeType, genericPlaceholder,
            variableName, bounds, wildcard, upperBounds, lowerBounds, boundAnnotations, declarationAnnotations);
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
            variableName, bounds, wildcard, upperBounds, lowerBounds, boundAnnotations, declarationAnnotations);
    }

    /**
     * This type with a note that its annotations include those the class declares.
     *
     * @return The type
     */
    public ScalaTypeData withDeclarationAnnotations() {
        return new ScalaTypeData(name, primitive, arrayDimensions, interfaceType, typeArguments, superType, interfaces, annotations, annotatedTypeUse, nativeType, genericPlaceholder,
            variableName, bounds, wildcard, upperBounds, lowerBounds, boundAnnotations, true);
    }
}
