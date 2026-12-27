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

import io.micronaut.inject.ast.ElementModifier;

import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * A Scala property backed by an accessor method and, optionally, a setter and field.
 *
 * @param name The property name
 * @param type The property type
 * @param readMethod The read method
 * @param writeMethod The write method
 * @param field The backing field
 * @param annotations The annotations
 * @param modifiers The modifiers
 * @param nativeType The native Scala compiler object
 */
public record ScalaPropertyData(
    String name,
    ScalaTypeData type,
    @Nullable ScalaMethodData readMethod,
    @Nullable ScalaMethodData writeMethod,
    @Nullable ScalaFieldData field,
    List<ScalaAnnotationData> annotations,
    Set<ElementModifier> modifiers,
    Object nativeType
) implements ScalaAnnotatedElementData {

    public ScalaPropertyData {
        annotations = annotations == null ? Collections.emptyList() : List.copyOf(annotations);
        modifiers = modifiers == null ? Collections.emptySet() : Set.copyOf(modifiers);
    }

    /**
     * A declaration is itself: two are equal only when they are the same object. Record
     * equality would compare every member, type and annotation beneath, and core keeps these
     * as keys of a hash map -- so every lookup was hashing the whole model of the class.
     */
    @Override
    public boolean equals(Object other) {
        return this == other;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }
}
