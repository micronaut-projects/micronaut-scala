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
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;

import java.lang.annotation.Annotation;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * An element's own annotation metadata.
 *
 * <p>Writes change only this element's copy, which is what a read-only factory gives: as in
 * core's {@code AbstractElementAnnotationMetadataFactory}, an element built through one keeps
 * what a visitor writes to it, and the metadata shared with every other lookup of the same
 * declaration is never changed. Core relies on that: it annotates its read-only view of an
 * adapted interface with {@code @Adapter}. Rejecting the write failed every adapter method.</p>
 */
final class SimpleElementAnnotationMetadata implements ElementAnnotationMetadata {

    private AnnotationMetadata annotationMetadata;
    private final ScalaAnnotationMetadataBuilder annotationMetadataBuilder;

    SimpleElementAnnotationMetadata(
        AnnotationMetadata annotationMetadata,
        ScalaAnnotationMetadataBuilder annotationMetadataBuilder) {
        this.annotationMetadata = annotationMetadata;
        this.annotationMetadataBuilder = annotationMetadataBuilder;
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        return annotationMetadata;
    }

    @Override
    public <T extends Annotation> AnnotationMetadata annotate(String annotationType, Consumer<AnnotationValueBuilder<T>> consumer) {
        AnnotationValueBuilder<T> builder = AnnotationValue.builder(annotationType, annotationMetadataBuilder.getRetentionPolicy(annotationType));
        consumer.accept(builder);
        return annotate(builder.build());
    }

    @Override
    public <T extends Annotation> AnnotationMetadata annotate(AnnotationValue<T> annotationValue) {
        annotationMetadata = annotationMetadataBuilder.annotate(annotationMetadata, annotationValue);
        annotationMetadataBuilder.recordMutation();
        return annotationMetadata;
    }

    @Override
    public AnnotationMetadata removeAnnotation(String annotationType) {
        annotationMetadata = annotationMetadataBuilder.removeAnnotation(annotationMetadata, annotationType);
        annotationMetadataBuilder.recordMutation();
        return annotationMetadata;
    }

    @Override
    public <T extends Annotation> AnnotationMetadata removeAnnotationIf(Predicate<AnnotationValue<T>> predicate) {
        annotationMetadata = annotationMetadataBuilder.removeAnnotationIf(annotationMetadata, predicate);
        annotationMetadataBuilder.recordMutation();
        return annotationMetadata;
    }

    @Override
    public AnnotationMetadata removeStereotype(String annotationType) {
        annotationMetadata = annotationMetadataBuilder.removeStereotype(annotationMetadata, annotationType);
        annotationMetadataBuilder.recordMutation();
        return annotationMetadata;
    }
}
