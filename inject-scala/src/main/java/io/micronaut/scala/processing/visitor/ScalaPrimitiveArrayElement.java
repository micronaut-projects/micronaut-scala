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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.AnnotationValueBuilder;
import io.micronaut.inject.ast.ArrayableClassElement;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;

import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * An array of arrays of a primitive type, some of which are annotated. Core's element keeps the
 * type annotations of each dimension, but has the same other metadata for all of them, and with
 * it the same answer to whether they can be null.
 */
final class ScalaPrimitiveArrayElement implements ArrayableClassElement {

    private final List<PrimitiveElement> dimensions;
    private final PrimitiveElement unannotated;
    private final PrimitiveElement element;

    /**
     * @param dimensions The array of each number of dimensions, from one to those of this
     * @param unannotated The same type with the annotations of its primitive elements alone
     */
    ScalaPrimitiveArrayElement(List<PrimitiveElement> dimensions, PrimitiveElement unannotated) {
        this(dimensions, unannotated, dimensions.get(dimensions.size() - 1));
    }

    private ScalaPrimitiveArrayElement(List<PrimitiveElement> dimensions, PrimitiveElement unannotated, PrimitiveElement element) {
        this.dimensions = dimensions;
        this.unannotated = unannotated;
        this.element = element;
    }

    @Override
    public ClassElement withArrayDimensions(int arrayDimensions) {
        if (arrayDimensions == 0) {
            return unannotated.withArrayDimensions(0);
        }
        return new ScalaPrimitiveArrayElement(dimensions, unannotated, arrayDimensions <= dimensions.size()
            ? dimensions.get(arrayDimensions - 1) : unannotated.withArrayDimensions(arrayDimensions));
    }

    @Override
    public String getName() {
        return element.getName();
    }

    @Override
    public Object getNativeType() {
        return element.getNativeType();
    }

    @Override
    public boolean isPrimitive() {
        return true;
    }

    @Override
    public boolean isArray() {
        return true;
    }

    @Override
    public int getArrayDimensions() {
        return element.getArrayDimensions();
    }

    @Override
    public boolean isProtected() {
        return element.isProtected();
    }

    @Override
    public boolean isPublic() {
        return element.isPublic();
    }

    @Override
    public boolean isAssignable(String type) {
        return element.isAssignable(type);
    }

    @Override
    public boolean isAssignable(ClassElement type) {
        return element.isAssignable(type);
    }

    @Override
    public ClassElement withTypeArguments(Map<String, ClassElement> typeArguments) {
        return typeArguments.isEmpty() ? this : ArrayableClassElement.super.withTypeArguments(typeArguments);
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        return element.getAnnotationMetadata();
    }

    @Override
    public MutableAnnotationMetadataDelegate<AnnotationMetadata> getTypeAnnotationMetadata() {
        return element.getTypeAnnotationMetadata();
    }

    @Override
    public ClassElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        return element.withAnnotationMetadata(annotationMetadata);
    }

    @Override
    public <T extends Annotation> Element annotate(String annotationType, Consumer<AnnotationValueBuilder<T>> consumer) {
        element.annotate(annotationType, consumer);
        return this;
    }

    @Override
    public Element annotate(String annotationType) {
        element.annotate(annotationType);
        return this;
    }

    @Override
    public <T extends Annotation> Element annotate(Class<T> annotationType, Consumer<AnnotationValueBuilder<T>> consumer) {
        element.annotate(annotationType, consumer);
        return this;
    }

    @Override
    public <T extends Annotation> Element annotate(Class<T> annotationType) {
        element.annotate(annotationType);
        return this;
    }

    @Override
    public <T extends Annotation> Element annotate(AnnotationValue<T> annotationValue) {
        element.annotate(annotationValue);
        return this;
    }

    @Override
    public Element removeAnnotation(String annotationType) {
        element.removeAnnotation(annotationType);
        return this;
    }

    @Override
    public <T extends Annotation> Element removeAnnotation(Class<T> annotationType) {
        element.removeAnnotation(annotationType);
        return this;
    }

    @Override
    public <T extends Annotation> Element removeAnnotationIf(Predicate<AnnotationValue<T>> predicate) {
        element.removeAnnotationIf(predicate);
        return this;
    }

    @Override
    public Element removeStereotype(String annotationType) {
        element.removeStereotype(annotationType);
        return this;
    }

    @Override
    public <T extends Annotation> Element removeStereotype(Class<T> annotationType) {
        element.removeStereotype(annotationType);
        return this;
    }

    @Override
    public String toString() {
        return element.toString();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ScalaPrimitiveArrayElement array && element.equals(array.element);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(element);
    }
}
