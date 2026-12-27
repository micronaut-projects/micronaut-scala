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
import io.micronaut.core.order.Ordered;
import io.micronaut.core.reflect.GenericTypeUtils;
import io.micronaut.inject.visitor.TypeElementVisitor;

/**
 * A loaded type element visitor with resolved annotation filters.
 */
final class LoadedScalaVisitor implements Ordered {

    private final TypeElementVisitor<?, ?> visitor;
    private final String classAnnotation;
    private final String elementAnnotation;
    private final boolean matchAllClasses;
    private final boolean matchAllElements;

    LoadedScalaVisitor(TypeElementVisitor<?, ?> visitor) {
        this.visitor = visitor;
        Class<?>[] classes = GenericTypeUtils.resolveInterfaceTypeArguments(
            visitor.getClass(),
            TypeElementVisitor.class
        );
        String resolvedClassAnnotation;
        String resolvedElementAnnotation;
        if (classes != null && classes.length == 2) {
            resolvedClassAnnotation = classes[0] == Object.class ? visitor.getClassType() : classes[0].getName();
            resolvedElementAnnotation = classes[1] == Object.class ? visitor.getElementType() : classes[1].getName();
        } else {
            resolvedClassAnnotation = visitor.getClassType();
            resolvedElementAnnotation = visitor.getElementType();
        }
        this.matchAllClasses = resolvedClassAnnotation == null || resolvedClassAnnotation.equals(Object.class.getName());
        this.matchAllElements = resolvedElementAnnotation == null || resolvedElementAnnotation.equals(Object.class.getName());
        this.classAnnotation = this.matchAllClasses ? Object.class.getName() : resolvedClassAnnotation;
        this.elementAnnotation = this.matchAllElements ? Object.class.getName() : resolvedElementAnnotation;
    }

    TypeElementVisitor<?, ?> getVisitor() {
        return visitor;
    }

    /**
     * Whether what the visitor writes follows from all the classes of the module.
     */
    boolean isAggregating() {
        return visitor.getVisitorKind() == TypeElementVisitor.VisitorKind.AGGREGATING || visitor.aggregatesCompilation();
    }

    boolean matchesClass(AnnotationMetadata annotationMetadata) {
        return matchAllClasses || annotationMetadata.hasStereotype(classAnnotation);
    }

    boolean matchesElement(AnnotationMetadata annotationMetadata) {
        return matchAllElements || annotationMetadata.hasStereotype(elementAnnotation);
    }

    @Override
    public int getOrder() {
        return visitor.getOrder();
    }
}
