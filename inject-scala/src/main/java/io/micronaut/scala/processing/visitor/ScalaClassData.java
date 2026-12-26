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
 * A Scala class observed by the compiler plugin.
 *
 * @param name The class name
 * @param annotations The annotations
 * @param modifiers The modifiers
 * @param annotationType Whether this class is an annotation type
 * @param interfaceType Whether this class is an interface or trait
 * @param enumType Whether this class is an enum
 * @param typeParameters The declared generic placeholders
 * @param superType The super type
 * @param interfaces The interface types
 * @param constructors The constructors
 * @param methods The methods
 * @param fields The fields
 * @param properties The properties
 * @param enclosingTypeName The enclosing type name for inner classes
 * @param nativeType The native Scala compiler object
 * @param nestedTypeNames The binary names of the classes declared inside this one, for a class
 *     read from the classpath; a source class's are extracted as classes of their own
 * @param permittedTypeNames The binary names of the direct subtypes of a sealed class
 * @param permittedObjects The models of those of its direct subtypes which are an {@code object},
 *     as the class it compiles to and not as the factory of its beans
 * @param javaType Whether the class is declared in Java
 */
public record ScalaClassData(
    String name,
    List<ScalaAnnotationData> annotations,
    Set<ElementModifier> modifiers,
    boolean annotationType,
    boolean interfaceType,
    boolean enumType,
    List<ScalaTypeData> typeParameters,
    @Nullable ScalaTypeData superType,
    List<ScalaTypeData> interfaces,
    List<ScalaMethodData> constructors,
    List<ScalaMethodData> methods,
    List<ScalaFieldData> fields,
    List<ScalaPropertyData> properties,
    @Nullable String enclosingTypeName,
    Object nativeType,
    List<String> nestedTypeNames,
    List<String> permittedTypeNames,
    List<ScalaClassData> permittedObjects,
    boolean javaType
) implements ScalaAnnotatedElementData {

    /**
     * A Scala class that is not sealed, and whose nested types, if any, are found elsewhere -- a
     * source class, whose nested classes are extracted as classes of their own.
     *
     * @param name The class name
     * @param annotations The annotations
     * @param modifiers The modifiers
     * @param annotationType Whether this is an annotation type
     * @param interfaceType Whether this is an interface
     * @param enumType Whether this is an enum
     * @param typeParameters The type parameters
     * @param superType The superclass
     * @param interfaces The interfaces
     * @param constructors The constructors
     * @param methods The methods
     * @param fields The fields
     * @param properties The properties
     * @param enclosingTypeName The enclosing type name for inner classes
     * @param nativeType The native Scala compiler object
     */
    @SuppressWarnings("checkstyle:ParameterNumber")
    public ScalaClassData(
        String name,
        List<ScalaAnnotationData> annotations,
        Set<ElementModifier> modifiers,
        boolean annotationType,
        boolean interfaceType,
        boolean enumType,
        List<ScalaTypeData> typeParameters,
        @Nullable ScalaTypeData superType,
        List<ScalaTypeData> interfaces,
        List<ScalaMethodData> constructors,
        List<ScalaMethodData> methods,
        List<ScalaFieldData> fields,
        List<ScalaPropertyData> properties,
        @Nullable String enclosingTypeName,
        Object nativeType) {
        this(name, annotations, modifiers, annotationType, interfaceType, enumType, typeParameters, superType,
            interfaces, constructors, methods, fields, properties, enclosingTypeName, nativeType, List.of(), List.of(), List.of(), false);
    }

    public ScalaClassData {
        annotations = annotations == null ? Collections.emptyList() : List.copyOf(annotations);
        modifiers = modifiers == null ? Collections.emptySet() : Set.copyOf(modifiers);
        typeParameters = typeParameters == null ? Collections.emptyList() : List.copyOf(typeParameters);
        interfaces = interfaces == null ? Collections.emptyList() : List.copyOf(interfaces);
        constructors = constructors == null ? Collections.emptyList() : List.copyOf(constructors);
        methods = methods == null ? Collections.emptyList() : List.copyOf(methods);
        fields = fields == null ? Collections.emptyList() : List.copyOf(fields);
        properties = properties == null ? Collections.emptyList() : List.copyOf(properties);
        permittedTypeNames = permittedTypeNames == null ? Collections.emptyList() : List.copyOf(permittedTypeNames);
        permittedObjects = permittedObjects == null ? Collections.emptyList() : List.copyOf(permittedObjects);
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
