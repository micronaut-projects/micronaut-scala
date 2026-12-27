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
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Scala generic placeholder element backed by compiler symbols.
 */
final class ScalaGenericPlaceholderElement extends ScalaClassElement implements GenericPlaceholderElement {

    private final ScalaTypeData typeData;
    private final ScalaVisitorContext visitorContext;
    private final @Nullable Element declaringElement;

    ScalaGenericPlaceholderElement(ScalaTypeData typeData, ScalaVisitorContext visitorContext) {
        this(typeData, visitorContext, (Element) null);
    }

    ScalaGenericPlaceholderElement(ScalaTypeData typeData, ScalaVisitorContext visitorContext, @Nullable Element declaringElement) {
        this(typeData, visitorContext, placeholderMetadata(typeData, visitorContext), declaringElement);
    }

    private ScalaGenericPlaceholderElement(
        ScalaTypeData typeData,
        ScalaVisitorContext visitorContext,
        AnnotationMetadata annotationMetadata,
        @Nullable Element declaringElement) {
        super(typeData, visitorContext, annotationMetadata);
        this.typeData = typeData;
        this.visitorContext = visitorContext;
        this.declaringElement = declaringElement;
    }

    /**
     * The annotations of a type variable: its bound's, with any of its own layered on top.
     *
     * <p>A type variable is erased to its bound, and the annotations that reach a bean
     * definition are the ones on the type that is actually there. Reading only the type
     * parameter's own annotations meant a generic parameter silently lost them:
     * {@code def save(book: MyBook)} carried {@code MyBook}'s {@code @Introspected} while
     * {@code def save[T <: MyBook](book: T)} carried nothing, and the same for a type
     * argument -- {@code List[MyBook]} against {@code List[T]}. The Java module resolves a
     * placeholder to its bound and the bound's metadata comes with it.</p>
     */
    private static AnnotationMetadata placeholderMetadata(ScalaTypeData typeData, ScalaVisitorContext visitorContext) {
        MutableAnnotationMetadata own = visitorContext.annotationMetadata(typeData);
        List<ScalaTypeData> bounds = typeData.bounds();
        if (bounds.isEmpty()) {
            return own;
        }
        ScalaTypeData bound = bounds.get(0);
        // Nothing to take from a plain `Object`. Another type variable can erase to it and have annotations.
        boolean plainObject = Object.class.getName().equals(bound.name()) && !bound.annotatedTypeUse() && !bound.genericPlaceholder();
        if (bound.primitive() || plainObject) {
            return own;
        }
        // The element of the bound has the annotations of its class, inherited ones included, and
        // those written in the bound, as in `Book | Null`. The data of the bound has only some of
        // them. `of` clones, so the metadata of that element is not mutated here.
        MutableAnnotationMetadata combined = MutableAnnotationMetadata.of(
            visitorContext.getElementFactory().newClassElement(bound).getAnnotationMetadata());
        combined.addAnnotationMetadata(own);
        return combined;
    }

    @Override
    public boolean isTypeVariable() {
        return true;
    }

    @Override
    public List<? extends ClassElement> getBounds() {
        return typeData.bounds().stream()
            .map(visitorContext.getElementFactory()::newClassElement)
            .toList();
    }

    @Override
    public String getVariableName() {
        return Objects.requireNonNull(typeData.variableName());
    }

    @Override
    public Optional<Element> getDeclaringElement() {
        if (declaringElement != null) {
            return Optional.of(declaringElement);
        }
        return visitorContext.declaringElementForPlaceholder(typeData);
    }

    @Override
    ScalaClassElement newCopy(ScalaTypeData newTypeData, AnnotationMetadata annotationMetadata) {
        return new ScalaGenericPlaceholderElement(newTypeData, visitorContext, annotationMetadata, declaringElement);
    }

    @Override
    public ClassElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        if (isArray()) {
            return super.withAnnotationMetadata(annotationMetadata);
        }
        return new ScalaGenericPlaceholderElement(typeData, visitorContext, annotationMetadata, declaringElement);
    }

    /**
     * Every other copy -- {@code withTypeArguments} among them -- stays a placeholder too, as
     * {@code JavaGenericPlaceholderElement}'s does; the inherited copy made a plain class
     * element of it.
     */
    @Override
    ClassElement copy(ScalaTypeData newTypeData, AnnotationMetadata annotationMetadata) {
        if (newTypeData.arrayDimensions() > 0) {
            // Its annotations are apart from those of the variable
            return super.copy(newTypeData, annotationMetadata);
        }
        return new ScalaGenericPlaceholderElement(newTypeData, visitorContext, annotationMetadata, declaringElement);
    }

    @Override
    public MutableAnnotationMetadataDelegate<AnnotationMetadata> getGenericTypeAnnotationMetadata() {
        if (isArray()) {
            return getTypeAnnotationMetadata();
        }
        // The elements of an array have what visitors add to them apart from what was declared
        return getTypeAnnotationMetadata() == getElementAnnotationMetadata() || getTypeAnnotationMetadata() == MutableAnnotationMetadataDelegate.EMPTY
            ? getElementAnnotationMetadata() : new UseMetadata();
    }

    /**
     * A placeholder is identified by its variable, not by its erasure.
     *
     * <p>`ScalaClassElement` keys equality on {@code (name, arrayDimensions)}, and a
     * placeholder's name is its erasure, so for {@code class Repo[T, U]} the elements for
     * {@code T}, {@code U} and a plain {@code java.lang.Object} were all equal with the same
     * hash code. Micronaut caches elements aggressively, so distinct type arguments were
     * silently collapsing into one.
     */
    @Override
    protected Class<?> equalityType() {
        return ScalaGenericPlaceholderElement.class;
    }

    @Override
    protected Object equalityKey() {
        return new PlaceholderKey(getVariableName(), getName(), getArrayDimensions());
    }

    private record PlaceholderKey(String variableName, String erasedName, int arrayDimensions) {
    }

    /**
     * The annotations of this element, which are changed where it has its own.
     */
    private final class UseMetadata implements ElementAnnotationMetadata {

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return ScalaGenericPlaceholderElement.this.getAnnotationMetadata();
        }

        @Override
        public <T extends Annotation> AnnotationMetadata annotate(String annotationType, Consumer<AnnotationValueBuilder<T>> consumer) {
            ScalaGenericPlaceholderElement.this.annotate(annotationType, consumer);
            return getAnnotationMetadata();
        }

        @Override
        public <T extends Annotation> AnnotationMetadata annotate(AnnotationValue<T> annotationValue) {
            ScalaGenericPlaceholderElement.this.annotate(annotationValue);
            return getAnnotationMetadata();
        }

        @Override
        public AnnotationMetadata removeAnnotation(String annotationType) {
            ScalaGenericPlaceholderElement.this.removeAnnotation(annotationType);
            return getAnnotationMetadata();
        }

        @Override
        public <T extends Annotation> AnnotationMetadata removeAnnotationIf(Predicate<AnnotationValue<T>> predicate) {
            ScalaGenericPlaceholderElement.this.removeAnnotationIf(predicate);
            return getAnnotationMetadata();
        }

        @Override
        public AnnotationMetadata removeStereotype(String annotationType) {
            ScalaGenericPlaceholderElement.this.removeStereotype(annotationType);
            return getAnnotationMetadata();
        }
    }
}
