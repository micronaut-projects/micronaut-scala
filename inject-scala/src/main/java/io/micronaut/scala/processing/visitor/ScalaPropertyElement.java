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
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;
import io.micronaut.inject.ast.annotation.PropertyElementAnnotationMetadata;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.Set;

/**
 * Scala property element.
 */
public final class ScalaPropertyElement extends AbstractScalaMemberElement implements PropertyElement {

    private static final String VALUE_ANNOTATION = "io.micronaut.context.annotation.Value";

    private final ScalaClassElement declaringType;
    private final ScalaClassElement owningType;
    private final ScalaVisitorContext visitorContext;
    @Nullable
    private final ScalaPropertyData propertyData;
    private final ScalaClassElement writeDeclaringType;
    private final ClassElement type;
    @Nullable
    private final MethodElement readMethod;
    @Nullable
    private final MethodElement writeMethod;
    @Nullable
    private final FieldElement field;
    private final AccessKind readAccessKind;
    private final AccessKind writeAccessKind;
    private final boolean excluded;
    private final ElementAnnotationMetadata annotationMetadata;
    private boolean fieldLeftOut;

    ScalaPropertyElement(ScalaClassElement declaringType, ScalaPropertyData propertyData, ScalaVisitorContext visitorContext) {
        this(declaringType, declaringType, declaringType, propertyData, visitorContext, null);
    }

    /**
     * A property as read through the type that inherits it.
     *
     * <p>A bean property is resolved for the type it is read through, as its accessors are, so
     * annotating the property of a super type must not annotate the same property read through
     * a subclass, nor the other way round. The accessors and the field of an inherited property
     * are therefore the owning type's own views of the declaring type's members, which start
     * from the shared metadata and keep the owning type's mutations to themselves; see
     * {@link OwnerScopedAnnotationMetadata}.</p>
     *
     * @param declaringType The type declaring the property
     * @param owningType The type the property is read through
     * @param propertyData The property
     * @param visitorContext The visitor context
     */
    ScalaPropertyElement(
        ScalaClassElement declaringType,
        ScalaClassElement owningType,
        ScalaPropertyData propertyData,
        ScalaVisitorContext visitorContext) {
        this(declaringType, declaringType, owningType, propertyData, visitorContext, null);
    }

    @SuppressWarnings("checkstyle:ParameterNumber")
    private ScalaPropertyElement(
        ScalaClassElement declaringType,
        ScalaClassElement writeDeclaringType,
        ScalaClassElement owningType,
        ScalaPropertyData propertyData,
        ScalaVisitorContext visitorContext,
        @Nullable
        AnnotationMetadata annotationMetadata) {
        this(
            declaringType,
            writeDeclaringType,
            owningType,
            propertyData,
            propertyType(declaringType, owningType, propertyData, visitorContext),
            propertyData.name(),
            propertyData.readMethod() == null ? null : owningType.propertyAccessorElement(declaringType, propertyData.readMethod()),
            propertyData.writeMethod() == null ? null : owningType.propertyAccessorElement(writeDeclaringType, propertyData.writeMethod()),
            propertyData.field() == null ? null : owningType.propertyFieldElement(declaringType, propertyData.field()),
            AccessKind.METHOD,
            AccessKind.METHOD,
            false,
            propertyData.nativeType(),
            propertyData.modifiers(),
            visitorContext.annotationMetadata(propertyData),
            annotationMetadata,
            visitorContext
        );
    }

    ScalaPropertyElement(
        ScalaClassElement declaringType,
        ClassElement type,
        String name,
        @Nullable MethodElement readMethod,
        @Nullable MethodElement writeMethod,
        @Nullable FieldElement field,
        AccessKind readAccessKind,
        AccessKind writeAccessKind,
        boolean excluded,
        ScalaVisitorContext visitorContext) {
        this(
            declaringType,
            declaringType,
            declaringType,
            null,
            type,
            name,
            readMethod,
            writeMethod,
            field,
            readAccessKind,
            writeAccessKind,
            excluded,
            selectNativeType(readMethod, writeMethod, field),
            selectModifiers(readMethod, writeMethod, field),
            AnnotationMetadata.EMPTY_METADATA,
            null,
            visitorContext
        );
    }

    @SuppressWarnings("checkstyle:ParameterNumber")
    private ScalaPropertyElement(
        ScalaClassElement declaringType,
        ScalaClassElement writeDeclaringType,
        ScalaClassElement owningType,
        @Nullable ScalaPropertyData propertyData,
        ClassElement type,
        String name,
        @Nullable MethodElement readMethod,
        @Nullable MethodElement writeMethod,
        @Nullable FieldElement field,
        AccessKind readAccessKind,
        AccessKind writeAccessKind,
        boolean excluded,
        Object nativeType,
        Set<io.micronaut.inject.ast.ElementModifier> modifiers,
        AnnotationMetadata baseAnnotationMetadata,
        @Nullable AnnotationMetadata presetAnnotationMetadata,
        ScalaVisitorContext visitorContext) {
        super(
            declaringType,
            name,
            nativeType,
            modifiers,
            MutableAnnotationMetadata.of(baseAnnotationMetadata),
            visitorContext.getScalaAnnotationMetadataBuilder()
        );
        this.declaringType = declaringType;
        this.writeDeclaringType = writeDeclaringType;
        this.owningType = owningType;
        this.visitorContext = visitorContext;
        this.propertyData = propertyData;
        this.type = type;
        this.readMethod = readMethod;
        this.writeMethod = writeMethod;
        this.field = field;
        this.readAccessKind = readAccessKind;
        this.writeAccessKind = writeAccessKind;
        this.excluded = excluded;
        this.annotationMetadata = presetAnnotationMetadata == null
            ? new PropertyElementAnnotationMetadata(
                this,
                readMethod,
                writeMethod,
                field,
                null,
                baseAnnotationMetadata,
                true
            )
            : new SimpleElementAnnotationMetadata(MutableAnnotationMetadata.of(presetAnnotationMetadata), visitorContext.getScalaAnnotationMetadataBuilder());
    }

    /**
     * The type of a declared property: the one of the field or accessor it is made of, which is
     * what visitors are given and annotate.
     */
    private static ClassElement propertyType(
        ScalaClassElement declaringType,
        ScalaClassElement owningType,
        ScalaPropertyData propertyData,
        ScalaVisitorContext visitorContext) {
        ScalaFieldData field = propertyData.field();
        ScalaMethodData readMethod = propertyData.readMethod();
        if (field != null) {
            return visitorContext.declaredType(declaringType, owningType, field.nativeType(), field.type(), propertyData.type());
        }
        if (readMethod != null) {
            return visitorContext.declaredType(declaringType, owningType, readMethod.nativeType(), readMethod.returnType(), propertyData.type());
        }
        return visitorContext.getElementFactory().newClassElement(propertyData.type());
    }

    @Override
    public boolean isPrimitive() {
        return getType().isPrimitive();
    }

    @Override
    public ClassElement getType() {
        return type;
    }

    @Override
    public ClassElement getOwningType() {
        return owningType;
    }

    @Override
    public Optional<FieldElement> getField() {
        return fieldLeftOut ? Optional.empty() : Optional.ofNullable(field);
    }

    /**
     * This property as its accessors alone, which are still annotated as the field is.
     *
     * @return The property
     */
    ScalaPropertyElement withoutField() {
        if (propertyData == null) {
            throw new IllegalStateException("Only a declared property can leave out its field");
        }
        ScalaPropertyElement property = new ScalaPropertyElement(declaringType, writeDeclaringType, owningType, propertyData, visitorContext, null);
        property.fieldLeftOut = true;
        return property;
    }

    /**
     * Whether the setter of this property takes the type of another, which one that is only
     * named for the property does not have to.
     */
    boolean isWrittenWithTypeOf(ScalaPropertyElement other) {
        return propertyData != null && other.propertyData != null
            && propertyData.writeMethod() != null
            && propertyData.writeMethod().parameters().size() == 1
            && propertyData.writeMethod().parameters().get(0).resolvedType().isSameType(other.propertyData.type());
    }

    /**
     * A property with a single accessor, of a method which overrides that of a property on its
     * own: such a method is no property where it is declared.
     *
     * @param accessor The getter or setter
     * @param propertyName The name of the property
     * @param owningType The type the property is read through
     * @return The property
     */
    static ScalaPropertyElement ofAccessor(ScalaMethodElement accessor, String propertyName, ScalaClassElement owningType, ScalaVisitorContext visitorContext) {
        ScalaMethodData method = accessor.methodData;
        boolean getter = method.parameters().isEmpty();
        return new ScalaPropertyElement(
            (ScalaClassElement) accessor.getDeclaringType(),
            owningType,
            new ScalaPropertyData(
                propertyName,
                getter ? method.resolvedReturnType() : method.parameters().get(0).resolvedType(),
                getter ? method : null,
                getter ? null : method,
                null,
                method.annotations(),
                method.modifiers(),
                method.nativeType()
            ),
            visitorContext
        );
    }

    /**
     * This property, written with the setter of one it overrides.
     *
     * @param overridden The overridden property, as read through the same type
     * @return The property
     */
    ScalaPropertyElement withWriteMethodOf(ScalaPropertyElement overridden) {
        if (propertyData == null || overridden.propertyData == null) {
            throw new IllegalStateException("Only a declared property can be written with another setter");
        }
        ScalaPropertyData written = new ScalaPropertyData(
            propertyData.name(),
            propertyData.type(),
            propertyData.readMethod(),
            overridden.propertyData.writeMethod(),
            propertyData.field(),
            propertyData.annotations(),
            propertyData.modifiers(),
            propertyData.nativeType()
        );
        return new ScalaPropertyElement(declaringType, overridden.writeDeclaringType, owningType, written, visitorContext, null);
    }

    @Override
    public Optional<MethodElement> getWriteMethod() {
        return Optional.ofNullable(writeMethod);
    }

    @Override
    public Optional<MethodElement> getReadMethod() {
        return Optional.ofNullable(readMethod);
    }

    @Override
    public Optional<? extends MemberElement> getReadMember() {
        if (readAccessKind == AccessKind.FIELD) {
            return getField();
        }
        return getReadMethod()
            .map(methodElement -> methodElement.withAnnotationMetadata(readMemberAnnotationMetadata()));
    }

    @Override
    public Optional<? extends MemberElement> getWriteMember() {
        if (writeAccessKind == AccessKind.FIELD) {
            return getField().filter(fieldElement -> !fieldElement.isFinal());
        }
        if (writeMethod != null) {
            return getWriteMethod()
                .map(this::writeMember);
        }
        return PropertyElement.super.getWriteMember();
    }

    private MethodElement writeMember(MethodElement methodElement) {
        MethodElement writeMember = methodElement.withAnnotationMetadata(writeMemberAnnotationMetadata());
        return writeMemberParameters(writeMember)
            .map(writeMember::withParameters)
            .orElse(writeMember);
    }

    private Optional<ParameterElement[]> writeMemberParameters(MethodElement methodElement) {
        ParameterElement[] parameters = methodElement.getParameters();
        if (parameters.length != 1 || field == null) {
            return Optional.empty();
        }
        AnnotationMetadata fieldAnnotationMetadata = injectionArgumentAnnotationMetadata(field.getAnnotationMetadata());
        if (fieldAnnotationMetadata.isEmpty()) {
            return Optional.empty();
        }
        ParameterElement[] newParameters = parameters.clone();
        ParameterElement parameter = parameters[0];
        AnnotationMetadata annotationMetadata = new AnnotationMetadataHierarchy(
            parameter,
            fieldAnnotationMetadata
        ).merge();
        newParameters[0] = parameter.withAnnotationMetadata(annotationMetadata);
        return Optional.of(newParameters);
    }

    /**
     * A Scala var is injected through its setter, so the argument must carry the field's
     * injection metadata, including annotations such as {@code @Client} that are not qualifiers.
     * Optional injection still resolves a bean rather than a required {@code @Value} expression.
     */
    private AnnotationMetadata injectionArgumentAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        boolean optionalInjection = !annotationMetadata.booleanValue(AnnotationUtil.INJECT, AnnotationUtil.MEMBER_REQUIRED)
            .orElse(true);
        if (optionalInjection && annotationMetadata.hasAnnotation(VALUE_ANNOTATION)) {
            MutableAnnotationMetadata metadata = MutableAnnotationMetadata.of(annotationMetadata);
            metadata.removeAnnotation(VALUE_ANNOTATION);
            return metadata;
        }
        return annotationMetadata;
    }

    /**
     * The metadata of the accessor a read or write member is built from: the accessor's own
     * when it declares annotations, read through this property's view of it so that a
     * mutation made on the property through the owning type is kept; otherwise the field's,
     * and otherwise the property's.
     */
    private AnnotationMetadata readMemberAnnotationMetadata() {
        if (propertyData != null && propertyData.readMethod() != null && !propertyData.readMethod().annotations().isEmpty() && readMethod != null) {
            return readMethod.getMethodAnnotationMetadata().getAnnotationMetadata();
        }
        if (field != null) {
            return field.getAnnotationMetadata();
        }
        return getAnnotationMetadata();
    }

    private AnnotationMetadata writeMemberAnnotationMetadata() {
        if (propertyData != null && propertyData.writeMethod() != null && !propertyData.writeMethod().annotations().isEmpty() && writeMethod != null) {
            return writeMethod.getMethodAnnotationMetadata().getAnnotationMetadata();
        }
        if (field != null) {
            return field.getAnnotationMetadata();
        }
        return getAnnotationMetadata();
    }

    /**
     * The documentation of this property, falling back to the declaring class's tag for it.
     *
     * <p>The inherited resolution looks where a property is documented in Java: on the field,
     * or on the accessor. A Scala class parameter is documented in neither -- {@code class
     * Engine(val manufacturer: String)} declares a property whose description belongs to the
     * class, as a {@code @param} tag, because that is the only place the author can write it.
     * Without this a configuration class written the ordinary Scala way produces metadata with
     * no descriptions at all, which is the whole reason to read documentation.</p>
     *
     * @param parse Whether the comment may be parsed
     * @return The documentation for this property, if anything documents it
     */
    @Override
    public Optional<String> getDocumentation(boolean parse) {
        Optional<String> declared = PropertyElement.super.getDocumentation(parse);
        if (declared.isPresent() || !parse) {
            return declared;
        }
        return declaringType.rawDocumentation()
            .flatMap(raw -> ScalaDocParser.parameter(raw, getName()));
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        return annotationMetadata.getAnnotationMetadata();
    }

    @Override
    protected MutableAnnotationMetadataDelegate<?> getAnnotationMetadataToWrite() {
        return annotationMetadata;
    }

    @Override
    public PropertyElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        if (propertyData != null) {
            ScalaPropertyElement property = new ScalaPropertyElement(declaringType, writeDeclaringType, owningType, propertyData, visitorContext, annotationMetadata);
            property.fieldLeftOut = fieldLeftOut;
            return property;
        }
        return new ScalaPropertyElement(
            declaringType,
            writeDeclaringType,
            owningType,
            propertyData,
            type,
            getName(),
            readMethod,
            writeMethod,
            field,
            readAccessKind,
            writeAccessKind,
            excluded,
            getNativeType(),
            getModifiers(),
            annotationMetadata,
            annotationMetadata,
            visitorContext
        );
    }

    @Override
    public AccessKind getReadAccessKind() {
        return readAccessKind;
    }

    @Override
    public AccessKind getWriteAccessKind() {
        return writeAccessKind;
    }

    @Override
    public boolean isExcluded() {
        return excluded;
    }

    @Override
    public boolean isReadOnly() {
        return switch (writeAccessKind) {
            case METHOD -> writeMethod == null;
            case FIELD -> field == null || field.isFinal();
        };
    }

    @Override
    public boolean isWriteOnly() {
        return switch (readAccessKind) {
            case METHOD -> readMethod == null;
            case FIELD -> field == null;
        };
    }

    private static Object selectNativeType(@Nullable MethodElement readMethod, @Nullable MethodElement writeMethod, @Nullable FieldElement field) {
        if (readMethod != null) {
            return readMethod.getNativeType();
        }
        if (writeMethod != null) {
            return writeMethod.getNativeType();
        }
        if (field != null) {
            return field.getNativeType();
        }
        throw new IllegalStateException("A Scala property requires a backing field or method");
    }

    private static Set<io.micronaut.inject.ast.ElementModifier> selectModifiers(
        @Nullable MethodElement readMethod,
        @Nullable MethodElement writeMethod,
        @Nullable FieldElement field) {
        if (readMethod != null) {
            return readMethod.getModifiers();
        }
        if (writeMethod != null) {
            return writeMethod.getModifiers();
        }
        if (field != null) {
            return field.getModifiers();
        }
        return Set.of();
    }
}
