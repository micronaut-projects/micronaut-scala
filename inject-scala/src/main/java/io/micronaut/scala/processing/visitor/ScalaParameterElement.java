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
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementModifier;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.Set;

/**
 * Scala parameter element.
 */
public final class ScalaParameterElement extends AbstractScalaElement implements ParameterElement {

    private final MethodElement methodElement;
    private final ScalaParameterData parameterData;
    private final ScalaVisitorContext visitorContext;
    @Nullable
    private ClassElement type;
    @Nullable
    private ClassElement genericType;

    ScalaParameterElement(MethodElement methodElement, ScalaParameterData parameterData, ScalaVisitorContext visitorContext) {
        this(methodElement, parameterData, visitorContext, visitorContext.annotationMetadata(parameterData));
    }

    /**
     * A parameter which shares its annotations with every other copy of its method: a method is
     * read through a fresh element for each type inheriting it, and what a visitor adds to a
     * parameter has to reach the element the bean definition is written from.
     */
    private ScalaParameterElement(
        MethodElement methodElement,
        ScalaParameterData parameterData,
        ScalaVisitorContext visitorContext,
        ElementAnnotationMetadata sharedAnnotationMetadata) {
        super(
            parameterData.name(),
            parameterData.nativeType(),
            Set.of(ElementModifier.PUBLIC),
            sharedAnnotationMetadata,
            visitorContext.getScalaAnnotationMetadataBuilder()
        );
        this.methodElement = methodElement;
        this.parameterData = parameterData;
        this.visitorContext = visitorContext;
    }

    private ScalaParameterElement(
        MethodElement methodElement,
        ScalaParameterData parameterData,
        ScalaVisitorContext visitorContext,
        AnnotationMetadata annotationMetadata) {
        super(
            parameterData.name(),
            parameterData.nativeType(),
            Set.of(ElementModifier.PUBLIC),
            MutableAnnotationMetadata.of(annotationMetadata),
            visitorContext.getScalaAnnotationMetadataBuilder()
        );
        this.methodElement = methodElement;
        this.parameterData = parameterData;
        this.visitorContext = visitorContext;
    }

    /**
     * The parameter of a method, whichever type the method is read through.
     *
     * @param methodElement The method
     * @param declaringType The type declaring the method
     * @param parameterData The parameter
     * @param visitorContext The visitor context
     * @return The parameter
     */
    static ScalaParameterElement ofMethod(
        MethodElement methodElement,
        ScalaClassElement declaringType,
        ScalaParameterData parameterData,
        ScalaVisitorContext visitorContext) {
        if (methodElement instanceof ConstructorElement) {
            return new ScalaParameterElement(methodElement, parameterData, visitorContext);
        }
        return new ScalaParameterElement(methodElement, parameterData, visitorContext,
            visitorContext.ownerScope(declaringType.getName(), parameterData).sharedView());
    }

    /**
     * This parameter as the one of a copy of its method, with the same annotations: what is added
     * to the one is there on the other.
     *
     * @param methodElement The copy of the method
     * @return The parameter of the copy
     */
    ScalaParameterElement ofCopy(MethodElement methodElement) {
        return new ScalaParameterElement(methodElement, parameterData, visitorContext, getAnnotationMetadataToWrite());
    }

    /**
     * Whether this parameter declares a default value that a caller can supply.
     *
     * <p>Reports a default only when the generated accessor is reachable from a call site;
     * see {@code defaultAccessor} in the extractor. Core pairs this with a
     * {@link io.micronaut.inject.writer.ParameterDefaultValueProvider}, which
     * {@link ScalaParameterDefaultValueProvider} supplies.</p>
     */
    @Override
    public boolean hasDefault() {
        return parameterData.defaultAccessor() != null;
    }

    /**
     * The generated accessor supplying this parameter's default, for the provider to call.
     *
     * @return the accessor name, or {@code null} when there is no reachable default
     */
    @Nullable
    String defaultAccessor() {
        return parameterData.defaultAccessor();
    }

    /**
     * Whether the generated default accessor is static on the declaring class.
     *
     * @return whether {@link #defaultAccessor()} is static on the declaring class
     */
    boolean isDefaultAccessorStatic() {
        return parameterData.defaultAccessorStatic();
    }

    /**
     * The method or constructor that declares this parameter.
     *
     * @return the method or constructor this parameter belongs to
     */
    MethodElement declaringMethod() {
        return methodElement;
    }

    /**
     * The documentation of this parameter, which is a tag on whatever declares it.
     *
     * <p>A parameter carries no comment of its own in any language Micronaut supports; it is
     * documented by a {@code @param} tag on its method. Scala adds a second place to look, and
     * it is the one that matters most here: the parameters of a case class are its properties,
     * so a {@code @ConfigurationProperties} case class documents each property as a
     * {@code @param} tag on the class. That is where the description in the generated
     * configuration metadata comes from, and it is the same rule Java applies to records.</p>
     *
     * <p>Absent when {@code parse} is false, because a tag's text is only reachable by parsing
     * the comment that contains it -- the same answer the Java implementation gives.</p>
     *
     * @param parse Whether the comment may be parsed
     * @return The documentation for this parameter, if its declaration gives any
     */
    @Override
    public Optional<String> getDocumentation(boolean parse) {
        if (!parse) {
            return Optional.empty();
        }
        Optional<String> fromMethod = documentationOf(methodElement)
            .flatMap(raw -> ScalaDocParser.parameter(raw, getName()));
        if (fromMethod.isPresent()) {
            return fromMethod;
        }
        if (methodElement instanceof ConstructorElement) {
            return documentationOf(methodElement.getDeclaringType())
                .flatMap(raw -> ScalaDocParser.parameter(raw, getName()));
        }
        return Optional.empty();
    }

    private Optional<String> documentationOf(@Nullable Element element) {
        if (element instanceof AbstractScalaElement scalaElement) {
            return scalaElement.rawDocumentation();
        }
        return Optional.empty();
    }

    @Override
    public boolean isPrimitive() {
        return getType().isPrimitive();
    }

    @Override
    public ClassElement getType() {
        if (type == null) {
            type = declaredType(parameterData.type());
        }
        return type;
    }

    private ClassElement declaredType(ScalaTypeData parameterType) {
        return visitorContext.declaredType(
            methodElement.getDeclaringType(), methodElement.getOwningType(), parameterData.nativeType(), parameterData.type(), parameterType);
    }

    /**
     * The type with the declaring type's variables bound as they were where the method was
     * reached: {@code Book} for the {@code E} of a method inherited through
     * {@code Repo[Book, Long]}. {@link #getType()} stays the declared type -- the JVM signature
     * an override has to be declared with.
     */
    @Override
    public ClassElement getGenericType() {
        if (parameterData.genericType() == null) {
            return getType();
        }
        if (genericType == null) {
            genericType = declaredType(parameterData.resolvedType());
        }
        return genericType;
    }

    @Override
    public MethodElement getMethodElement() {
        return methodElement;
    }

    @Override
    public ParameterElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        return new ScalaParameterElement(methodElement, parameterData, visitorContext, annotationMetadata);
    }

    @Override
    protected Object equalityKey() {
        return new ParameterElementKey(methodElement, parameterData.name());
    }

    /**
     * A parameter is null-marked when the method that declares it is: `@NullMarked` on a class
     * reaches a parameter only through the method, the same route the Java module takes.
     */
    @Override
    public boolean isNonNull() {
        return ParameterElement.super.isNonNull()
            || (!hasAnnotation(AbstractScalaMemberElement.NULL_UNMARKED)
                && methodElement instanceof AbstractScalaMemberElement member
                && member.hasNullMarked()
                && !isNullable());
    }

    private record ParameterElementKey(MethodElement methodElement, String name) {
    }

}
