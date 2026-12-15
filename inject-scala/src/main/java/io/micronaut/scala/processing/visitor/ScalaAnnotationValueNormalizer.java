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

import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Normalizes raw annotation member values read from the Scala model or reflective defaults into the
 * representation Micronaut's annotation metadata writer expects.
 */
final class ScalaAnnotationValueNormalizer {

    private final ScalaAnnotationMetadataBuilder builder;
    private final VisitorContext visitorContext;

    ScalaAnnotationValueNormalizer(ScalaAnnotationMetadataBuilder builder, VisitorContext visitorContext) {
        this.builder = builder;
        this.visitorContext = visitorContext;
    }

    Object normalizeValue(
        Object originatingElement,
        @Nullable ScalaAnnotationMemberData nativeMember,
        Object value,
        Map<String, Map<CharSequence, Object>> resolvedDefaults) {
        if (nativeMember != null) {
            return normalizeNativeValue(originatingElement, nativeMember, value, resolvedDefaults);
        }
        Object resolvedValue = normalizeLooseValue(originatingElement, value, resolvedDefaults);
        return resolvedValue == null ? value : resolvedValue;
    }

    AnnotationValue<?> nestedAnnotationValue(
        Object originatingElement,
        AnnotationValue<?> annotationValue,
        Map<String, Map<CharSequence, Object>> resolvedDefaults) {
        return builder.readNestedAnnotation(
            originatingElement,
            new ScalaAnnotationData(annotationValue.getAnnotationName(), annotationValue.getValues()),
            resolvedDefaults);
    }

    private Object normalizeNativeValue(
        Object originatingElement,
        ScalaAnnotationMemberData nativeMember,
        Object value,
        Map<String, Map<CharSequence, Object>> resolvedDefaults) {
        if (nativeMember.array()) {
            List<Object> values = arrayValues(value);
            if (nativeMember.classType()) {
                AnnotationClassValue<?>[] converted = new AnnotationClassValue<?>[values.size()];
                for (int i = 0; i < values.size(); i++) {
                    converted[i] = annotationClassValue(values.get(i));
                }
                return converted;
            }
            if (nativeMember.enumType()) {
                String[] converted = new String[values.size()];
                for (int i = 0; i < values.size(); i++) {
                    converted[i] = enumValue(values.get(i));
                }
                return converted;
            }
            if (nativeMember.annotationType()) {
                AnnotationValue<?>[] converted = new AnnotationValue<?>[values.size()];
                for (int i = 0; i < values.size(); i++) {
                    converted[i] = nestedAnnotationValue(originatingElement, nativeMember.typeName(), values.get(i), resolvedDefaults);
                }
                return converted;
            }
            return value;
        }
        if (nativeMember.classType()) {
            return annotationClassValue(value);
        }
        if (nativeMember.enumType()) {
            return enumValue(value);
        }
        if (nativeMember.annotationType()) {
            return nestedAnnotationValue(originatingElement, nativeMember.typeName(), value, resolvedDefaults);
        }
        return value;
    }

    @Nullable
    private Object normalizeLooseValue(
        Object originatingElement,
        @Nullable Object value,
        Map<String, Map<CharSequence, Object>> resolvedDefaults) {
        if (value == null) {
            return null;
        }
        if (value instanceof Class<?> || value instanceof AnnotationClassValue<?> || value instanceof ScalaClassValueData) {
            return annotationClassValue(value);
        }
        if (value instanceof Class<?>[] types) {
            return annotationClassValues(types);
        }
        if (value instanceof Enum<?> enumValue) {
            return enumValue.name();
        }
        if (value instanceof AnnotationValue<?> annotationValue) {
            return nestedAnnotationValue(originatingElement, annotationValue, resolvedDefaults);
        }
        if (value instanceof AnnotationValue<?>[] annotationValues) {
            AnnotationValue<?>[] values = new AnnotationValue<?>[annotationValues.length];
            for (int i = 0; i < annotationValues.length; i++) {
                values[i] = nestedAnnotationValue(originatingElement, annotationValues[i], resolvedDefaults);
            }
            return values;
        }
        return value;
    }

    private List<Object> arrayValues(Object value) {
        if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            List<Object> values = new ArrayList<>(length);
            for (int i = 0; i < length; i++) {
                values.add(Array.get(value, i));
            }
            return values;
        }
        return List.of(value);
    }

    private AnnotationClassValue<?> annotationClassValue(Object value) {
        if (value instanceof AnnotationClassValue<?> annotationClassValue) {
            // An annotation read from a class file names its class values but carries no type:
            // the reader has only the name in the constant pool. Resolving it here is what makes
            // the member readable as a type rather than only as a string.
            return annotationClassValue.getType().isPresent()
                ? annotationClassValue
                : classValue(annotationClassValue.getName());
        }
        if (value instanceof ScalaClassValueData classValueData) {
            builder.registerAnnotationType(classValueData.annotationType());
            return classValue(classValueData.name());
        }
        if (value instanceof Class<?> type) {
            return new AnnotationClassValue<>(type);
        }
        return new AnnotationClassValue<>(String.valueOf(value));
    }

    /**
     * A class value that carries the type itself where the compilation classpath has it.
     *
     * <p>A name-only class value resolves its type through the classloader of the metadata
     * classes, which here is the plugin jar: it bundles Micronaut and nothing else. Every type an
     * annotation names in an application -- a query builder, an operations interface, a
     * converter -- is on the compilation classpath instead, so the value could not be resolved
     * and every reader saw the member as absent. Micronaut Data reads
     * {@code @RepositoryConfiguration(queryBuilder = ...)} that way and, finding nothing, built
     * its queries with the default JPA builder: a Scala repository generated
     * {@code DELETE io.micronaut.docs.data.Book AS book_} where the same repository in Java
     * generated {@code DELETE FROM `book`}. Java has no such split, because its processor path
     * carries these classes alongside the processor.</p>
     *
     * @param name The type name the annotation member names
     * @return The class value, carrying the loaded type when it can be found
     */
    private AnnotationClassValue<?> classValue(String name) {
        if (visitorContext instanceof ScalaVisitorContext scalaVisitorContext) {
            Class<?> type = scalaVisitorContext.loadClasspathType(name);
            if (type != null) {
                return new AnnotationClassValue<>(type);
            }
        }
        return new AnnotationClassValue<>(name);
    }

    private AnnotationClassValue<?>[] annotationClassValues(Class<?>[] types) {
        AnnotationClassValue<?>[] values = new AnnotationClassValue<?>[types.length];
        for (int i = 0; i < types.length; i++) {
            values[i] = new AnnotationClassValue<>(types[i]);
        }
        return values;
    }

    private String enumValue(Object value) {
        if (value instanceof Enum<?> enumValue) {
            return enumValue.name();
        }
        return String.valueOf(value);
    }

    private AnnotationValue<?> nestedAnnotationValue(
        Object originatingElement,
        String expectedTypeName,
        Object value,
        Map<String, Map<CharSequence, Object>> resolvedDefaults) {
        if (value instanceof AnnotationValue<?> annotationValue) {
            return nestedAnnotationValue(originatingElement, annotationValue, resolvedDefaults);
        }
        if (value instanceof ScalaAnnotationData annotationData) {
            return builder.readNestedAnnotation(originatingElement, annotationData, resolvedDefaults);
        }
        return AnnotationValue.builder(expectedTypeName).build();
    }
}
