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
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.inject.ast.AnnotationElement;
import io.micronaut.inject.ast.AnnotationMemberElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.ast.utils.DefaultAnnotationMemberElement;

import java.lang.annotation.ElementType;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * An annotation interface, which is always one written in another language: an annotation of
 * Scala is a class, not an interface extending {@link java.lang.annotation.Annotation}, and
 * none of what this element describes, nor an implementation of it, exists for that.
 */
final class ScalaAnnotationElement extends ScalaClassElement implements AnnotationElement {

    private final ScalaClassData classData;
    private final ScalaVisitorContext visitorContext;

    ScalaAnnotationElement(ScalaClassData classData, ScalaVisitorContext visitorContext) {
        super(classData, visitorContext);
        this.classData = classData;
        this.visitorContext = visitorContext;
    }

    ScalaAnnotationElement(
        ScalaClassData classData,
        ScalaVisitorContext visitorContext,
        ElementAnnotationMetadata elementAnnotationMetadata) {
        super(classData, visitorContext, elementAnnotationMetadata);
        this.classData = classData;
        this.visitorContext = visitorContext;
    }

    private ScalaAnnotationElement(ScalaClassData classData, ScalaTypeData typeData, ScalaVisitorContext visitorContext, AnnotationMetadata annotationMetadata) {
        super(classData, typeData, visitorContext, annotationMetadata);
        this.classData = classData;
        this.visitorContext = visitorContext;
    }

    static boolean isAnnotationInterface(ScalaClassData classData) {
        // A Scala trait can extend StaticAnnotation, and is an interface without being an annotation one
        return classData.javaType() && classData.annotationType() && classData.interfaceType();
    }

    @Override
    public boolean isInherited() {
        return classData.annotations().stream().anyMatch(annotation -> AnnotationUtil.ANN_INHERITED.equals(annotation.name()));
    }

    @Override
    public Set<ElementType> getTargets() {
        // From the declaration, as the metadata of an element can be replaced
        AnnotationMetadata declared = visitorContext.getScalaAnnotationMetadataBuilder().buildMetadata(classData);
        if (!declared.hasDeclaredAnnotation(Target.class.getName())) {
            return DEFAULT_TARGETS;
        }
        Set<ElementType> targets = EnumSet.noneOf(ElementType.class);
        Collections.addAll(targets, declared.enumValues(Target.class.getName(), ElementType.class));
        return Collections.unmodifiableSet(targets);
    }

    @Override
    public Optional<String> getRepeatableContainer() {
        return Optional.ofNullable(visitorContext.getScalaAnnotationMetadataBuilder().getRepeatableContainerNameForType(getName()));
    }

    @Override
    public RetentionPolicy getRetentionPolicy() {
        return visitorContext.getScalaAnnotationMetadataBuilder().getRetentionPolicy(getName());
    }

    @Override
    public List<? extends AnnotationMemberElement> getMembers() {
        Supplier<Map<CharSequence, Object>> defaultValues = SupplierUtil.memoized(() ->
            visitorContext.getScalaAnnotationMetadataBuilder().getAnnotationDefaultValues(getName()));
        // A member with a default is not abstract to the compiler when it is read from a Java source
        return getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared().onlyInstance()).stream()
            .map(method -> new DefaultAnnotationMemberElement(method, method.getReturnType(), defaultValues))
            .toList();
    }

    @Override
    ScalaClassElement newCopy(ScalaTypeData newTypeData, AnnotationMetadata annotationMetadata) {
        return new ScalaAnnotationElement(classData, newTypeData, visitorContext, annotationMetadata);
    }
}
