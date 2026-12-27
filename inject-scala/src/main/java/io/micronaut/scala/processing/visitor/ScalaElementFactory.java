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

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.ElementFactory;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Factory for Scala Element API wrappers.
 */
public final class ScalaElementFactory implements ElementFactory<Object, ScalaClassData, ScalaMethodData, ScalaFieldData> {

    private final ScalaVisitorContext visitorContext;

    ScalaElementFactory(ScalaVisitorContext visitorContext) {
        this.visitorContext = visitorContext;
    }

    @Override
    @SuppressWarnings("ReferenceEquality")
    public ClassElement newClassElement(ScalaClassData type, ElementAnnotationMetadataFactory annotationMetadataFactory) {
        if (annotationMetadataFactory == visitorContext.getElementAnnotationMetadataFactory()) {
            return newClassElement(type);
        }
        ScalaClassElement base = newClassElementForData(type);
        ElementAnnotationMetadata metadata = annotationMetadataFactory.build(base);
        ScalaClassElement element;
        if (type.enumType()) {
            element = new ScalaEnumElement(type, visitorContext, metadata);
        } else if (ScalaAnnotationElement.isAnnotationInterface(type)) {
            element = new ScalaAnnotationElement(type, visitorContext, metadata);
        } else {
            element = new ScalaClassElement(type, visitorContext, metadata);
        }
        element.isolateMembers(annotationMetadataFactory);
        return element;
    }

    @Override
    public ClassElement newSourceClassElement(ScalaClassData type, ElementAnnotationMetadataFactory elementAnnotationMetadataFactory) {
        return newClassElement(type, elementAnnotationMetadataFactory);
    }

    ClassElement newClassElement(ScalaClassData type) {
        return visitorContext.sourceClassElement(type.name())
            .orElseGet(() -> newClassElementForData(type));
    }

    ScalaClassElement newClassElementForData(ScalaClassData type) {
        if (type.enumType()) {
            return new ScalaEnumElement(type, visitorContext);
        }
        if (ScalaAnnotationElement.isAnnotationInterface(type)) {
            return new ScalaAnnotationElement(type, visitorContext);
        }
        return new ScalaClassElement(type, visitorContext);
    }

    ClassElement newClassElement(ScalaTypeData type) {
        if (type.wildcard()) {
            return new ScalaWildcardElement(type, visitorContext);
        }
        if (type.genericPlaceholder()) {
            return new ScalaGenericPlaceholderElement(type, visitorContext);
        }
        if (type.primitive()) {
            return switch (type.name()) {
                case "boolean" -> primitiveElement(type, PrimitiveElement.BOOLEAN);
                case "byte" -> primitiveElement(type, PrimitiveElement.BYTE);
                case "char" -> primitiveElement(type, PrimitiveElement.CHAR);
                case "double" -> primitiveElement(type, PrimitiveElement.DOUBLE);
                case "float" -> primitiveElement(type, PrimitiveElement.FLOAT);
                case "int" -> primitiveElement(type, PrimitiveElement.INT);
                case "long" -> primitiveElement(type, PrimitiveElement.LONG);
                case "short" -> primitiveElement(type, PrimitiveElement.SHORT);
                case "void" -> primitiveElement(type, PrimitiveElement.VOID);
                default -> new ScalaClassElement(type, visitorContext, visitorContext.annotationMetadata(type));
            };
        }
        if (!type.annotatedTypeUse() && type.typeArguments().isEmpty()) {
            // A bare reference to a class the compiler has a model of is that class. This
            // matters most for a type argument: `CrudRepository[Book, Long]` mentions `Book` in
            // a nested position, whose type data carries no annotations by design, so a
            // reference built from it alone would say the entity is annotated with nothing.
            // A source class has always resolved here; a Scala class read from the classpath
            // has the same model and resolves the same way.
            // A classpath class is referred to from many places, and each place is an element of
            // its own: a visitor that annotates a parameter's type annotates that parameter's
            // type, not every `String` in the compilation. The reference starts from the
            // class's own metadata and goes its own way from there.
            return visitorContext.sourceClassElement(type.name())
                .or(() -> visitorContext.classpathClassElement(type.name()).map(ScalaClassElement::useSiteReference))
                .map(classElement -> type.arrayDimensions() == 0 ? classElement : classElement.withArrayDimensions(type.arrayDimensions()))
                .orElseGet(() -> new ScalaClassElement(type, visitorContext, visitorContext.annotationMetadata(type)));
        }
        OwnerScopedAnnotationMetadata.Scope typeUse = visitorContext.typeUseMetadata(type);
        if (typeUse != null && type.typeArguments().isEmpty()) {
            Optional<ScalaClassElement> declaration = visitorContext.sourceClassElement(type.name())
                .or(() -> visitorContext.classpathClassElement(type.name()));
            if (declaration.isPresent() && declaration.get() instanceof ScalaAnnotationElement annotationElement) {
                return annotationElement.usedAs(type, typeUse);
            }
        }
        return typeUse == null
            ? new ScalaClassElement(type, visitorContext, visitorContext.annotationMetadata(type))
            : new ScalaClassElement(type, visitorContext, visitorContext.annotationMetadata(type), typeUse);
    }

    /**
     * A primitive type, or an array of one.
     *
     * <p>An array is a reference, so what is written on it is kept: {@code Array[Int] | Null} is
     * a nullable {@code int[]} as {@code Array[String] | Null} is a nullable {@code String[]}.
     * The shared constant was returned for both with nothing on it, so the {@code int[]} lost
     * its nullability while the {@code String[]} kept it.</p>
     */
    private ClassElement primitiveElement(ScalaTypeData type, PrimitiveElement element) {
        int arrayDimensions = type.arrayDimensions();
        if (arrayDimensions == 0) {
            return element;
        }
        PrimitiveElement array = element.withArrayDimensions(arrayDimensions);
        return type.annotatedTypeUse() ? array.withAnnotationMetadata(visitorContext.annotationMetadata(type)) : array;
    }

    Map<String, ClassElement> typeArguments(ScalaTypeData type) {
        if (type.typeArguments().isEmpty()) {
            return Map.of();
        }
        Map<String, ClassElement> converted = new LinkedHashMap<>();
        type.typeArguments().forEach((name, typeData) -> converted.put(name, newClassElement(typeData)));
        return converted;
    }

    @Override
    public MethodElement newSourceMethodElement(ClassElement owningClass, ScalaMethodData method, ElementAnnotationMetadataFactory elementAnnotationMetadataFactory) {
        return newMethodElement(owningClass, method, elementAnnotationMetadataFactory);
    }

    @Override
    public MethodElement newMethodElement(ClassElement owningClass, ScalaMethodData method, ElementAnnotationMetadataFactory elementAnnotationMetadataFactory) {
        return ((ScalaClassElement) owningClass).methodElement(method);
    }

    @Override
    public ConstructorElement newConstructorElement(ClassElement owningClass, ScalaMethodData constructor, ElementAnnotationMetadataFactory elementAnnotationMetadataFactory) {
        return ((ScalaClassElement) owningClass).constructorElement(constructor);
    }

    @Override
    public io.micronaut.inject.ast.EnumConstantElement newEnumConstantElement(ClassElement owningClass, ScalaFieldData enumConstant, ElementAnnotationMetadataFactory elementAnnotationMetadataFactory) {
        if (owningClass instanceof ScalaEnumElement scalaEnumElement) {
            return scalaEnumElement.enumConstantElement(enumConstant);
        }
        throw new IllegalArgumentException("Declaring class must be a ScalaEnumElement");
    }

    @Override
    public FieldElement newFieldElement(ClassElement owningClass, ScalaFieldData field, ElementAnnotationMetadataFactory elementAnnotationMetadataFactory) {
        if (field.enumConstant()) {
            return newEnumConstantElement(owningClass, field, elementAnnotationMetadataFactory);
        }
        return ((ScalaClassElement) owningClass).fieldElement(field);
    }
}
