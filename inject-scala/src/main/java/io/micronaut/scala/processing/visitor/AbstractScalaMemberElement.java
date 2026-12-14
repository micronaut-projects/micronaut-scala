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

import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementModifier;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.core.annotation.NullMarked;
import io.micronaut.inject.ast.MemberElement;

import java.util.Set;

abstract class AbstractScalaMemberElement extends AbstractScalaElement implements MemberElement {

    static final String NULL_UNMARKED = "org.jspecify.annotations.NullUnmarked";

    private final ScalaClassElement declaringType;

    AbstractScalaMemberElement(
        ScalaClassElement declaringType,
        String name,
        Object nativeType,
        Set<ElementModifier> modifiers,
        MutableAnnotationMetadata annotationMetadata,
        ScalaAnnotationMetadataBuilder annotationMetadataBuilder) {
        super(name, nativeType, modifiers, annotationMetadata, annotationMetadataBuilder);
        this.declaringType = declaringType;
    }

    AbstractScalaMemberElement(
        ScalaClassElement declaringType,
        String name,
        Object nativeType,
        Set<ElementModifier> modifiers,
        ElementAnnotationMetadata elementAnnotationMetadata,
        ScalaAnnotationMetadataBuilder annotationMetadataBuilder) {
        super(name, nativeType, modifiers, elementAnnotationMetadata, annotationMetadataBuilder);
        this.declaringType = declaringType;
    }

    @Override
    public ClassElement getDeclaringType() {
        return declaringType;
    }

    @Override
    protected Object equalityKey() {
        return new MemberElementKey(declaringType, getName());
    }

    /**
     * Whether an absent nullability annotation on this member means non-null.
     *
     * <p>`@NullMarked` annotates nothing itself: it changes what saying nothing means for
     * everything inside it. Core leaves that to the language module -- `isNonNull()` on the
     * shared `AnnotatedElement` only asks whether the stereotype is present -- and the Java
     * module implements it by walking from the member out to its owning type. Without the same
     * walk here, every unannotated member of a `@NullMarked` Scala class reported neither
     * nullable nor non-null, so binding and validation treated it as unconstrained.</p>
     *
     * <p>The walk starts from the type that declares the member, not the one it was looked up
     * through: javac walks out from the declaration. A method inherited from a class in a
     * `@NullMarked` package keeps its non-null defaults when a subclass in an unmarked package
     * is asked for it.</p>
     *
     * @return true when this member, or the type declaring it, is null-marked
     */
    protected boolean hasNullMarked() {
        if (hasDeclaredAnnotation(NULL_UNMARKED)) {
            return false;
        }
        if (hasStereotype(NullMarked.class)) {
            return true;
        }
        ClassElement declaring = getDeclaringType();
        if (declaring instanceof ScalaClassElement scalaDeclaring) {
            return scalaDeclaring.hasNullMarked();
        }
        return declaring.hasStereotype(NullMarked.class) && !declaring.hasAnnotation(NULL_UNMARKED);
    }

    @Override
    public boolean isNonNull() {
        return MemberElement.super.isNonNull() || (hasNullMarked() && !isNullable());
    }

    private record MemberElementKey(ClassElement declaringType, String name) {
    }
}
