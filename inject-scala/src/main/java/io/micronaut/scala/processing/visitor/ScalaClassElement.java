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

import io.micronaut.context.annotation.BeanProperties;
import io.micronaut.context.annotation.Executable;
import io.micronaut.context.annotation.Property;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Creator;
import io.micronaut.core.annotation.NullMarked;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.ArrayableClassElement;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementModifier;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.PackageElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.ProxyRestriction;
import io.micronaut.inject.ast.PropertyElementQuery;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;
import io.micronaut.inject.ast.beans.BeanElementBuilder;
import io.micronaut.inject.ast.utils.AstBeanPropertiesUtils;
import org.jspecify.annotations.Nullable;

import java.io.Serializable;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Scala class element backed by compiler plugin model data.
 */
public class ScalaClassElement extends AbstractScalaElement implements ArrayableClassElement {

    private final ScalaVisitorContext visitorContext;
    private final ScalaTypeData typeData;
    private final @Nullable ScalaClassData classData;
    private final ScalaElementFactory elementFactory;
    /**
     * {@link #classData} with this element's type arguments applied to every member and
     * supertype; see {@link #data()}.
     */
    private @Nullable ScalaClassData substitutedData;
    /** Resolved once by {@link #declaration()}; {@code this} means "no declaration to find". */
    private @Nullable ClassElement declarationElement;

    private final IdentityHashMap<ScalaMethodData, ScalaConstructorElement> constructorElements = new IdentityHashMap<>();
    private final IdentityHashMap<ScalaMethodData, ScalaMethodElement> methodElements = new IdentityHashMap<>();
    private final IdentityHashMap<ScalaFieldData, ScalaFieldElement> fieldElements = new IdentityHashMap<>();
    private final IdentityHashMap<ScalaFieldData, ScalaEnumConstantElement> enumConstantElements = new IdentityHashMap<>();
    private final IdentityHashMap<ScalaPropertyData, ScalaPropertyElement> propertyElements = new IdentityHashMap<>();
    private final IdentityHashMap<ScalaPropertyElement, IdentityHashMap<ScalaPropertyElement, ScalaPropertyElement>> effectiveProperties = new IdentityHashMap<>();
    /** The properties with the accessors that are overridden on their own; see {@link #withOverriddenAccessors}. */
    private final IdentityHashMap<PropertyElement, PropertyElement> overriddenAccessors = new IdentityHashMap<>();
    /** The methods that can be an accessor, by name; read once a property is inherited. */
    private @Nullable Map<String, List<ScalaMethodElement>> accessorMethods;
    // Read for every method that is asked what it overrides
    private @Nullable Map<String, List<ScalaHierarchyWalker.InheritedMethod>> inheritedDeclarations;
    private final IdentityHashMap<ElementQuery<?>, List<?>> enclosedElementCache = new IdentityHashMap<>();
    private int enclosedElementCacheVersion = -1;
    private @Nullable Map<String, ClassElement> typeArgumentElements;
    // Both hold use-site references, which copy the metadata of a classpath declaration when
    // made; they are made again once a visitor has annotated anything since, as the bean
    // properties are, so a later lookup sees what was added to the declaration.
    private int superTypeVersion = -1;
    private @Nullable ClassElement resolvedSuperType;
    private int interfacesVersion = -1;
    private @Nullable Collection<ClassElement> interfaceElements;
    private @Nullable List<? extends GenericPlaceholderElement> declaredGenericPlaceholders;
    private @Nullable List<PropertyElement> defaultBeanProperties;
    private int defaultBeanPropertiesVersion = -1;
    // Set on the type of an object's MODULE$ field only; see withExecutableMethodsOnly.
    private boolean executableMethodsOnly;
    // Set on a type built through a factory other than the context's, such as a read-only one;
    // see isolateMembers.
    private @Nullable ElementAnnotationMetadataFactory memberMetadataFactory;
    // The annotations of this use of the type, or null for one without an annotated type use
    private @Nullable OwnerScopedAnnotationMetadata typeUseMetadata;
    // The class this is an annotated use of, if this has its members; see usedAs
    private @Nullable ScalaClassElement usedDeclaration;
    private @Nullable AnnotationMetadata classAnnotations;
    private int classAnnotationsVersion = -1;
    // Whether the annotations were given to withAnnotationMetadata, and so are all this has
    private boolean presetAnnotationMetadata;
    // The type of the elements of an array, one for all who ask, as visitors can annotate it
    private @Nullable ScalaClassElement arrayComponent;

    ScalaClassElement(ScalaClassData classData, ScalaVisitorContext visitorContext) {
        this(classData, visitorContext, visitorContext.annotationMetadata(classData));
    }

    ScalaClassElement(
        ScalaClassData classData,
        ScalaVisitorContext visitorContext,
        ElementAnnotationMetadata elementAnnotationMetadata) {
        super(
            classData.name(),
            classData.nativeType(),
            classData.modifiers(),
            elementAnnotationMetadata,
            visitorContext.getScalaAnnotationMetadataBuilder()
        );
        this.visitorContext = visitorContext;
        this.classData = classData;
        this.typeData = new ScalaTypeData(classData.name(), false, 0, classData.interfaceType(), Map.of());
        this.elementFactory = visitorContext.getElementFactory();
    }

    ScalaClassElement(ScalaClassData classData, ScalaVisitorContext visitorContext, AnnotationMetadata annotationMetadata) {
        super(
            classData.name(),
            classData.nativeType(),
            classData.modifiers(),
            MutableAnnotationMetadata.of(annotationMetadata),
            visitorContext.getScalaAnnotationMetadataBuilder()
        );
        this.visitorContext = visitorContext;
        this.classData = classData;
        this.typeData = new ScalaTypeData(classData.name(), false, 0, classData.interfaceType(), Map.of());
        this.elementFactory = visitorContext.getElementFactory();
    }

    /**
     * A source class element re-parameterised, or re-dimensioned, without losing its
     * members. Copying through the {@code typeData}-only constructor drops
     * {@code classData}, and with it every method, field and property.
     */
    ScalaClassElement(
        ScalaClassData classData,
        ScalaTypeData typeData,
        ScalaVisitorContext visitorContext,
        AnnotationMetadata annotationMetadata) {
        super(
            classData.name(),
            classData.nativeType(),
            classData.modifiers(),
            MutableAnnotationMetadata.of(annotationMetadata),
            visitorContext.getScalaAnnotationMetadataBuilder()
        );
        this.visitorContext = visitorContext;
        this.classData = classData;
        this.typeData = typeData;
        this.elementFactory = visitorContext.getElementFactory();
    }

    /**
     * A use of a type which is annotated or has an annotated type argument; see
     * {@link ScalaVisitorContext#typeUseMetadata}.
     */
    ScalaClassElement(
        ScalaTypeData typeData,
        ScalaVisitorContext visitorContext,
        AnnotationMetadata annotationMetadata,
        OwnerScopedAnnotationMetadata.Scope typeUse) {
        this(typeData, visitorContext, annotationMetadata);
        this.typeUseMetadata = typeUse.sharedView();
    }

    ScalaClassElement(ScalaTypeData typeData, ScalaVisitorContext visitorContext, AnnotationMetadata annotationMetadata) {
        super(
            typeData.name(),
            typeData.name(),
            Set.of(ElementModifier.PUBLIC),
            MutableAnnotationMetadata.of(annotationMetadata),
            visitorContext.getScalaAnnotationMetadataBuilder()
        );
        this.visitorContext = visitorContext;
        this.typeData = typeData;
        this.classData = null;
        this.elementFactory = visitorContext.getElementFactory();
    }

    /**
     * The class data as seen through this element's parameterisation.
     *
     * <p>An element for {@code Repo[Book, Long]} is the declaration of {@code Repo[E, ID]}
     * with {@code E} and {@code ID} bound, and everything it reports has to say so: the
     * methods, the fields, the properties, the constructors, and the supertypes its own walk
     * continues into. The declaration's data is substituted once, by the names of its type
     * parameters, and every member is produced from the result. Before this the bindings were
     * applied only while walking a <em>source</em> supertype from the subtype's side; a
     * classpath supertype bound the same way answered with its variables still in place, so a
     * repository extending a library trait reported {@code find} as returning {@code E}.</p>
     *
     * @return The data, substituted where this element is parameterised
     */
    @Nullable ScalaClassData data() {
        if (classData == null || typeData.typeArguments().isEmpty()) {
            return classData;
        }
        if (substitutedData == null) {
            substitutedData = ScalaTypeSubstitutor.substitute(classData, typeData.typeArguments());
        }
        return substitutedData;
    }

    /** {@link #data()} where the caller has already established this element declares a class. */
    private ScalaClassData requiredData() {
        return Objects.requireNonNull(data(), "Not a class declaration: " + getName());
    }

    @Override
    public boolean isInterface() {
        return classData == null ? typeData.interfaceType() : classData.interfaceType();
    }

    @Override
    public boolean isEnum() {
        return classData != null && classData.enumType();
    }

    /**
     * A Java record, which is the one kind of class that extends {@code java.lang.Record}:
     * the language allows no other, and the compiler recognises a record the same way. Scala
     * has no records, so this is only ever true of a class read from the classpath.
     */
    @Override
    public boolean isRecord() {
        return classData != null && classData.superType() != null
            && "java.lang.Record".equals(classData.superType().name());
    }

    /**
     * A sealed class, trait or Java interface. An enum is one only when it has a case that is a
     * class: the other cases are its constants, as they are for a Java enum, which is not sealed.
     */
    @Override
    public boolean isSealed() {
        if (classData == null) {
            ClassElement declaration = declaration();
            return declaration != null && declaration.isSealed();
        }
        return classData.modifiers().contains(ElementModifier.SEALED)
            && !(classData.enumType() && classData.permittedTypeNames().isEmpty());
    }

    /**
     * The direct subtypes of a sealed type. A {@code case object} is among them, as the class it
     * compiles to; a constant of an enum is not, since it has no class of its own. Each is built
     * through the factory this type was built through; see {@link #isolateMembers}.
     */
    @Override
    public Collection<ClassElement> getPermittedSubclasses() {
        if (classData == null) {
            ClassElement declaration = declaration();
            return declaration == null ? List.of() : declaration.getPermittedSubclasses();
        }
        ElementAnnotationMetadataFactory factory = memberMetadataFactory == null
            ? visitorContext.getElementAnnotationMetadataFactory()
            : memberMetadataFactory;
        Map<String, ScalaClassData> objects = new HashMap<>();
        classData.permittedObjects().forEach(object -> objects.put(object.name(), object));
        List<ClassElement> permitted = new ArrayList<>();
        for (String name : classData.permittedTypeNames()) {
            ScalaClassData object = objects.get(name);
            if (object == null) {
                visitorContext.getClassElement(name, factory).ifPresent(permitted::add);
            } else if (memberMetadataFactory == null) {
                // Not through the element factory, which answers with the factory of a source object
                permitted.add(new ScalaClassElement(object, visitorContext));
            } else {
                permitted.add(elementFactory.newClassElement(object, factory));
            }
        }
        return Collections.unmodifiableList(permitted);
    }

    /**
     * Only a sealed Java type refuses a proxy: its class file lists the subtypes the JVM accepts.
     * Scala's compiler enforces {@code sealed} itself and writes no such list, so a proxy of a
     * sealed Scala type loads and works.
     */
    @Override
    public Optional<ProxyRestriction> getProxyRestriction() {
        return ArrayableClassElement.super.getProxyRestriction()
            .filter(restriction -> restriction != ProxyRestriction.SEALED || isJavaType());
    }

    private boolean isJavaType() {
        if (classData == null) {
            return !(declaration() instanceof ScalaClassElement declared) || declared.isJavaType();
        }
        return classData.javaType();
    }

    /**
     * Has this use of a type and its type arguments read the annotations of another element of
     * the same type, until they are changed here; see {@link ScalaVisitorContext#declaredType}.
     *
     * @param declared The type as the declaring type has it
     */
    final void startTypeUsesFrom(ScalaClassElement declared) {
        if (typeUseMetadata == null) {
            return;
        }
        ScalaAnnotationMetadataBuilder builder = visitorContext.getScalaAnnotationMetadataBuilder();
        OwnerScopedAnnotationMetadata declaredTypeUse = declared.typeUseMetadata;
        if (declaredTypeUse != null) {
            if (declared.isTypeVariable() && !declared.typeData.annotatedTypeUse() && typeData.annotatedTypeUse()) {
                // A type variable without annotations, bound here to a type with some. It has those,
                // and what visitors add to the variable
                typeUseMetadata = new OwnerScopedAnnotationMetadata.Scope(
                    () -> visitorContext.withAnnotations(declaredTypeUse.getAnnotationMetadata(), typeData.annotations()), builder
                ).ownerView();
            } else if (declaredTypeUse.getAnnotationMetadata() instanceof MutableAnnotationMetadata shared) {
                typeUseMetadata = new OwnerScopedAnnotationMetadata.Scope(shared, declaredTypeUse.removals(), builder).ownerView();
            }
        } else if (declared.typeData.annotatedTypeUse()) {
            // A type variable, bound here. It has what the variable has at the time, which visitors
            // can change, and the annotations of the type it is bound to.
            typeUseMetadata = new OwnerScopedAnnotationMetadata.Scope(
                () -> visitorContext.withAnnotations(declared.getElementAnnotationMetadata().getAnnotationMetadata(), typeData.boundAnnotations()), builder
            ).ownerView();
        }
        if (isArray() && getArrayDimensions() == declared.getArrayDimensions()) {
            // Which has the type arguments
            arrayComponent().startTypeUsesFrom(declared.arrayComponent());
            return;
        }
        Map<String, ClassElement> declaredArguments = declared.getTypeArguments();
        getTypeArguments().forEach((name, argument) -> {
            if (argument instanceof ScalaClassElement scalaArgument
                && declaredArguments.get(name) instanceof ScalaClassElement declaredArgument) {
                scalaArgument.startTypeUsesFrom(declaredArgument);
            }
        });
    }

    /**
     * An annotated use of this class.
     *
     * @param type The type as it is used
     * @param typeUse The annotations of the use
     * @return The element
     */
    final ScalaClassElement usedAs(ScalaTypeData type, OwnerScopedAnnotationMetadata.Scope typeUse) {
        ScalaClassElement use = newCopy(type, getAnnotationMetadata());
        use.typeUseMetadata = typeUse.sharedView();
        use.usedDeclaration = this;
        return use;
    }

    /**
     * The annotations of the class with those of this use of it.
     */
    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        if (typeUseMetadata == null || presetAnnotationMetadata) {
            return super.getAnnotationMetadata();
        }
        AnnotationMetadata annotationMetadata = annotationsApartFromTypeUse();
        if (annotationMetadata.isEmpty()) {
            return typeUseMetadata.getAnnotationMetadata();
        }
        return typeUseMetadata.isEmpty() ? annotationMetadata : new AnnotationMetadataHierarchy(true, annotationMetadata, typeUseMetadata);
    }

    /**
     * The annotations of an annotated use of a type which are not its own.
     */
    private AnnotationMetadata annotationsApartFromTypeUse() {
        AnnotationMetadata annotationMetadata = super.getAnnotationMetadata();
        if (isArray()) {
            return withoutRemoved(annotationMetadata);
        }
        // What the model of a type argument has is written on it alone: the `Book @Valid` of a
        // `CrudRepository[Book @Valid, Long]` is as much an entity as a `Book` is
        return typeData.annotatedTypeUse() || annotationMetadata.isEmpty() ? classAnnotations() : withoutRemoved(annotationMetadata);
    }

    /**
     * The annotations of the class this is a use of, without those that were removed from it.
     */
    private AnnotationMetadata classAnnotations() {
        int currentVersion = visitorContext.mutationVersion();
        if (classAnnotations == null || classAnnotationsVersion != currentVersion) {
            // Whatever its type arguments are, which would all be resolved for the declaration with them
            AnnotationMetadata declared = AnnotationMetadata.EMPTY_METADATA;
            if (usedDeclaration != null) {
                declared = usedDeclaration.getAnnotationMetadata();
            } else if (classData != null) {
                declared = super.getAnnotationMetadata();
            } else {
                ClassElement declaration = typeDeclaration();
                if (declaration != null) {
                    declared = declaration.getAnnotationMetadata();
                }
            }
            classAnnotations = withoutRemoved(declared);
            classAnnotationsVersion = currentVersion;
        }
        return classAnnotations;
    }

    private AnnotationMetadata withoutRemoved(AnnotationMetadata annotationMetadata) {
        if (typeUseMetadata == null || typeUseMetadata.removals().isEmpty() || annotationMetadata.isEmpty()) {
            return annotationMetadata;
        }
        AnnotationMetadata remaining = MutableAnnotationMetadata.of(annotationMetadata);
        for (UnaryOperator<AnnotationMetadata> removal : typeUseMetadata.removals()) {
            remaining = removal.apply(remaining);
        }
        return remaining;
    }

    @Override
    public Element removeAnnotation(String annotationType) {
        removeFromTypeUse(metadata -> visitorContext.getScalaAnnotationMetadataBuilder().removeAnnotation(metadata, annotationType));
        return super.removeAnnotation(annotationType);
    }

    @Override
    public <T extends Annotation> Element removeAnnotationIf(Predicate<AnnotationValue<T>> predicate) {
        if (typeUseMetadata != null && !presetAnnotationMetadata) {
            // The predicate is the visitor's, and can answer differently later
            ScalaAnnotationMetadataBuilder builder = visitorContext.getScalaAnnotationMetadataBuilder();
            Set<String> removed = new HashSet<>();
            builder.<T>removeAnnotationIf(MutableAnnotationMetadata.of(annotationsApartFromTypeUse()), value -> {
                boolean matches = predicate.test(value);
                if (matches) {
                    removed.add(value.getAnnotationName());
                }
                return matches;
            });
            if (!removed.isEmpty()) {
                removeFromTypeUse(metadata -> builder.removeAnnotationIf(metadata, value -> removed.contains(value.getAnnotationName())));
            }
        }
        return super.removeAnnotationIf(predicate);
    }

    @Override
    public Element removeStereotype(String annotationType) {
        removeFromTypeUse(metadata -> visitorContext.getScalaAnnotationMetadataBuilder().removeStereotype(metadata, annotationType));
        return super.removeStereotype(annotationType);
    }

    private void removeFromTypeUse(UnaryOperator<AnnotationMetadata> removal) {
        if (typeUseMetadata != null && !presetAnnotationMetadata) {
            typeUseMetadata.addRemoval(removal);
            classAnnotations = null;
        }
    }

    @Override
    protected MutableAnnotationMetadataDelegate<?> getAnnotationMetadataToWrite() {
        return typeUseMetadata == null || presetAnnotationMetadata ? super.getAnnotationMetadataToWrite() : typeUseMetadata;
    }

    @Override
    @SuppressWarnings("unchecked")
    public MutableAnnotationMetadataDelegate<AnnotationMetadata> getTypeAnnotationMetadata() {
        if (typeUseMetadata != null) {
            return typeUseMetadata;
        }
        if (typeData.annotatedTypeUse()) {
            return getElementAnnotationMetadata();
        }
        return (MutableAnnotationMetadataDelegate<AnnotationMetadata>) MutableAnnotationMetadataDelegate.EMPTY;
    }

    /**
     * Whether this element is assignable to the named type.
     *
     * <p>A type name carries no array dimensions -- an element for {@code Array[String]} is
     * named {@code java.lang.String} and reports one dimension separately -- so this used to
     * answer for the component type and call {@code Array[String]} assignable to
     * {@code String}, and {@code Array[Array[String]]} assignable to {@code Array[String]}.
     * Micronaut matches bean types, {@code @Requires} conditions and executable handlers
     * through this method, so an array bean satisfied an injection point for its component
     * type. An array is assignable by name only to the three types every array really is.</p>
     */
    @Override
    public boolean isAssignable(String type) {
        if (getArrayDimensions() > 0) {
            return Object.class.getName().equals(type)
                || Cloneable.class.getName().equals(type)
                || Serializable.class.getName().equals(type);
        }
        if (ScalaContainerTypes.isAssignableToIterable(this, type)) {
            return true;
        }
        return isNameAssignable(type);
    }

    /**
     * Whether this element is assignable to the given element, which unlike a name can be an
     * array. Core's default delegates to {@link #isAssignable(String)}, which discards the
     * dimensions of both sides.
     */
    @Override
    public boolean isAssignable(ClassElement type) {
        int dimensions = type.getArrayDimensions();
        if (dimensions == 0) {
            return isAssignable(type.getName());
        }
        return dimensions == getArrayDimensions() && isNameAssignable(type.getName());
    }

    private boolean isNameAssignable(String type) {
        return ScalaHierarchyWalker.isNameAssignable(getName(), classData, typeData, type, visitorContext);
    }

    @Override
    public Optional<ClassElement> getSuperType() {
        int currentVersion = visitorContext.mutationVersion();
        if (superTypeVersion != currentVersion) {
            ScalaTypeData superType = classData == null ? typeData.superType() : requiredData().superType();
            resolvedSuperType = superType == null ? null : elementFactory.newClassElement(superType);
            superTypeVersion = currentVersion;
        }
        return Optional.ofNullable(resolvedSuperType);
    }

    @Override
    public Collection<ClassElement> getInterfaces() {
        int currentVersion = visitorContext.mutationVersion();
        if (interfaceElements == null || interfacesVersion != currentVersion) {
            Collection<ScalaTypeData> interfaces = classData == null ? typeData.interfaces() : requiredData().interfaces();
            interfaceElements = interfaces.stream()
                .map(elementFactory::newClassElement)
                .toList();
            interfacesVersion = currentVersion;
        }
        return interfaceElements;
    }

    @Override
    public boolean isInner() {
        return classData != null && classData.enclosingTypeName() != null;
    }

    @Override
    public Optional<ClassElement> getEnclosingType() {
        if (classData == null || classData.enclosingTypeName() == null) {
            return Optional.empty();
        }
        // Through the context, not only the compilation's own classes: a classpath inner class
        // answered isInner() and then had no enclosing type.
        return visitorContext.getClassElement(classData.enclosingTypeName());
    }

    @Override
    public BeanElementBuilder addAssociatedBean(ClassElement type) {
        if (classData == null) {
            throw new UnsupportedOperationException("Element of type [" + getClass() + "] does not support adding associated beans at compilation time");
        }
        return new ScalaBeanDefinitionBuilder(
            this,
            type,
            visitorContext.getElementAnnotationMetadataFactory(),
            visitorContext
        );
    }

    @Override
    public Map<String, ClassElement> getTypeArguments() {
        if (arrayComponent != null) {
            // One use of each argument, whichever dimension it is reached through
            return arrayComponent.getTypeArguments();
        }
        if (typeArgumentElements != null) {
            return typeArgumentElements;
        }
        if (classData != null && typeData.typeArguments().isEmpty() && !classData.typeParameters().isEmpty()) {
            Map<String, ClassElement> declaredTypeArguments = new LinkedHashMap<>();
            for (ScalaTypeData typeParameter : classData.typeParameters()) {
                ScalaGenericPlaceholderElement placeholderElement = new ScalaGenericPlaceholderElement(typeParameter, visitorContext, this);
                declaredTypeArguments.put(placeholderElement.getVariableName(), placeholderElement);
            }
            typeArgumentElements = declaredTypeArguments;
        } else {
            typeArgumentElements = elementFactory.typeArguments(typeData);
        }
        return typeArgumentElements;
    }

    @Override
    public List<? extends GenericPlaceholderElement> getDeclaredGenericPlaceholders() {
        if (declaredGenericPlaceholders == null) {
            if (classData == null) {
                declaredGenericPlaceholders = List.of();
            } else {
                declaredGenericPlaceholders = classData.typeParameters().stream()
                    .map(typeParameter -> new ScalaGenericPlaceholderElement(typeParameter, visitorContext, this))
                    .map(GenericPlaceholderElement.class::cast)
                    .toList();
            }
        }
        return declaredGenericPlaceholders;
    }

    @Override
    public List<PropertyElement> getBeanProperties() {
        int currentVersion = visitorContext.mutationVersion();
        // The cache keeps a snapshot and every caller, first or not, gets a mutable list of its
        // own: a visitor removing a property from a shared list removed it for every visitor
        // after, and whether it could do so at all depended on which visitor asked first.
        if (defaultBeanProperties != null && defaultBeanPropertiesVersion == currentVersion) {
            return new ArrayList<>(defaultBeanProperties);
        }
        List<PropertyElement> resolved = getBeanProperties(PropertyElementQuery.of(getAnnotationMetadata()));
        if (visitorContext.mutationVersion() == currentVersion) {
            defaultBeanProperties = List.copyOf(resolved);
            defaultBeanPropertiesVersion = currentVersion;
        }
        return new ArrayList<>(resolved);
    }

    @Override
    public List<PropertyElement> getSyntheticBeanProperties() {
        if (classData == null) {
            ClassElement declaration = declaration();
            return declaration == null ? List.of() : declaration.getSyntheticBeanProperties();
        }
        return requiredData().properties().stream()
            .map(this::propertyElement)
            .map(property -> isInjectedOnlyThroughField(property) ? property.withoutField() : property)
            .map(PropertyElement.class::cast)
            .toList();
    }

    /**
     * Whether a property is a {@code var} which core injects through its field alone: one with
     * {@code @Property}, which unlike {@code @Inject} and {@code @Value} does not make an injection
     * point of the setter. Core visits the field of a property only if it has no use for the
     * accessors, so those of an executable or advised class kept the field from being injected.
     * Without its field in the property, core visits it with the other fields of the class.
     */
    private static boolean isInjectedOnlyThroughField(PropertyElement property) {
        return property.getField().filter(field -> !field.isFinal() && field.hasStereotype(Property.class)).isPresent()
            && property.getWriteMember()
                .filter(MethodElement.class::isInstance)
                .map(member -> ((MethodElement) member).getMethodAnnotationMetadata())
                .filter(metadata -> metadata.hasStereotype(AnnotationUtil.INJECT) || metadata.hasStereotype(AnnotationUtil.QUALIFIER))
                .isEmpty();
    }

    /**
     * Compiler data extracted for this class during the current compilation.
     *
     * @return The extracted compiler data for this class, or {@code null} when it is a
     *     classpath type rather than one being compiled
     */
    @Nullable
    ScalaClassData classData() {
        return classData;
    }

    @Override
    public List<PropertyElement> getBeanProperties(PropertyElementQuery propertyElementQuery) {
        if (classData == null) {
            ClassElement declaration = declaration();
            return declaration == null ? List.of() : declaration.getBeanProperties(propertyElementQuery);
        }
        if (isRecord()) {
            // As the Java model does: a record's properties are its components, read through
            // their accessors, and nothing else the record declares. The components are not in
            // the model -- the compiler does not read the `Record` attribute -- but a record's
            // instance fields are exactly its components, and an accessor is the zero-argument
            // method named for one.
            return AstBeanPropertiesUtils.resolveBeanProperties(
                propertyElementQuery,
                this,
                this::recordAccessors,
                this::recordFields,
                true,
                Collections.emptySet(),
                methodElement -> Optional.empty(),
                methodElement -> Optional.empty(),
                this::mapBeanPropertyElement
            );
        }
        Set<BeanProperties.AccessKind> accessKinds = propertyElementQuery.getAccessKinds();
        if (accessKinds.contains(BeanProperties.AccessKind.FIELD) && !accessKinds.contains(BeanProperties.AccessKind.METHOD)) {
            return AstBeanPropertiesUtils.resolveBeanProperties(
                propertyElementQuery,
                this,
                () -> List.of(),
                () -> getEnclosedElements(ElementQuery.ALL_FIELDS),
                false,
                Collections.emptySet(),
                methodElement -> Optional.empty(),
                methodElement -> Optional.empty(),
                this::mapBeanPropertyElement
            );
        }
        Map<String, PropertyElement> properties = new LinkedHashMap<>();
        requiredData().properties().stream()
            .map(this::propertyElement)
            .forEach(propertyElement -> properties.put(propertyElement.getName(), propertyElement));
        ScalaHierarchyWalker.collectInheritedProperties(this, properties, new HashSet<>(), this, Map.of(), visitorContext);
        properties.replaceAll((name, property) -> withOverriddenAccessors(property));
        properties.values().removeIf(propertyElement -> !ScalaElementQueryMatcher.matches(propertyElementQuery, propertyElement));
        AstBeanPropertiesUtils.resolveBeanProperties(
            propertyElementQuery,
            this,
            () -> getEnclosedElements(ElementQuery.ALL_METHODS),
            this::beanPropertyFields,
            false,
            nativePropertyNames(),
            methodElement -> Optional.empty(),
            methodElement -> Optional.empty(),
            this::mapBeanPropertyElement
        ).forEach(propertyElement -> properties.putIfAbsent(propertyElement.getName(), propertyElement));
        return List.copyOf(properties.values());
    }

    private List<FieldElement> recordFields() {
        return getEnclosedElements(ElementQuery.ALL_FIELDS.onlyDeclared().onlyInstance());
    }

    private List<MethodElement> recordAccessors() {
        Set<String> components = recordFields().stream().map(FieldElement::getName).collect(Collectors.toSet());
        return getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared().onlyInstance()).stream()
            .filter(method -> method.getParameters().length == 0 && components.contains(method.getName()))
            .toList();
    }

    /**
     * The names of the fields that are Scala properties in their own right.
     *
     * <p>A {@code val} or {@code var} is one declaration that the compiler expands into a private
     * field and a pair of accessors, so the field is never reachable and the accessors are not in
     * the extracted method list -- they are re-attached as {@link ScalaPropertyData} instead. To
     * core, reading only what we hand it, such a field looks like a private field nothing can get
     * at, which is what {@code @Introspected.Property} on a plain {@code var} was rejected for.
     * Naming them is how the Groovy implementation says the same thing about its own property
     * nodes: the field carries generated accessors, so it can be read and written after all.</p>
     *
     * @return The declared property names
     */
    private Set<String> nativePropertyNames() {
        ScalaClassData data = data();
        if (data == null || data.properties().isEmpty()) {
            return new LinkedHashSet<>();
        }
        return data.properties().stream()
            .map(ScalaPropertyData::name)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * The fields handed to {@link AstBeanPropertiesUtils}, which is every field.
     *
     * <p>Withholding them unless the query asked for field access looked like an optimisation and
     * was a behaviour change: core decides for itself whether a field can back a property, and it
     * also validates the ones carrying {@code @Introspected.Property} on the way past. A field the
     * introspection cannot reach was therefore dropped in silence rather than reported, where Java
     * -- which passes every field and lets core filter -- says the field is not accessible.</p>
     *
     * @return every declared and inherited field
     */
    private List<FieldElement> beanPropertyFields() {
        return getEnclosedElements(ElementQuery.ALL_FIELDS);
    }

    private @Nullable PropertyElement mapBeanPropertyElement(AstBeanPropertiesUtils.BeanPropertyData value) {
        if (value.isExcluded) {
            return null;
        }
        return new ScalaPropertyElement(
            this,
            value.type,
            value.propertyName,
            // An accessor without an access kind is one that cannot be called, such as the package-private
            // `Throwable.setCause`: core names it, and leaves dropping it to the property, as the Java model does
            value.readAccessKind == null ? null : propertyComponent(value.getter),
            value.writeAccessKind == null ? null : propertyComponent(value.setter),
            propertyComponent(value.field),
            accessKind(value.readAccessKind),
            accessKind(value.writeAccessKind),
            false,
            visitorContext
        );
    }

    /**
     * An accessor found by Java's conventions as a component of the property it makes up,
     * so that annotating the property annotates the accessor for this class alone, as it does
     * for a property Scala declares; see {@link #propertyAccessorElement}.
     */
    @Nullable
    private MethodElement propertyComponent(@Nullable MethodElement accessor) {
        return accessor instanceof ScalaMethodElement scalaMethodElement ? scalaMethodElement.asPropertyComponentOf(this) : accessor;
    }

    @Nullable
    private FieldElement propertyComponent(@Nullable FieldElement field) {
        return field instanceof ScalaFieldElement scalaFieldElement ? scalaFieldElement.asPropertyComponentOf(this) : field;
    }

    private static PropertyElement.AccessKind accessKind(BeanProperties.AccessKind accessKind) {
        if (accessKind == BeanProperties.AccessKind.FIELD) {
            return PropertyElement.AccessKind.FIELD;
        }
        return PropertyElement.AccessKind.METHOD;
    }

    @Override
    public Optional<MethodElement> getPrimaryConstructor() {
        if (classData == null) {
            ClassElement declaration = declaration();
            return declaration == null ? Optional.empty() : declaration.getPrimaryConstructor();
        }
        if (classData.enumType()) {
            return requiredData().constructors().isEmpty() ? Optional.empty() : enumValueOfMethod();
        }
        // As in core's own default: a static `@Creator` wins over any constructor, and is asked
        // for first -- a trait declares no constructor at all and is still created through its
        // companion's. For Scala that is the companion object's factory method, surfaced as a
        // static method of this class because the backend emits a static forwarder for it.
        Optional<MethodElement> staticCreator = findStaticCreator();
        if (staticCreator.isPresent()) {
            return staticCreator;
        }
        // Accessible constructors only, as core's default has it, when there are any: a private
        // primary constructor behind a public auxiliary one is not the one to call. A class whose
        // constructors are all private keeps the earlier answer, so that what is reported about
        // it is still the constructor it declares.
        List<ScalaMethodData> declaredConstructors = requiredData().constructors();
        if (declaredConstructors.isEmpty()) {
            return Optional.empty();
        }
        List<ScalaMethodData> accessible = declaredConstructors.stream()
            .filter(constructor -> !constructor.modifiers().contains(ElementModifier.PRIVATE))
            .toList();
        List<ScalaMethodData> constructors = accessible.isEmpty() ? declaredConstructors : accessible;
        if (constructors.size() == 1) {
            return Optional.of(constructorElement(constructors.get(0)));
        }
        // Scala's primary constructor is first, but it is not automatically the one Micronaut
        // should call: an `@Inject` or `@Creator` secondary constructor wins, as it does in
        // core's own default. Taking the first unconditionally meant such an annotation was
        // read into the model and then ignored, and a bean or introspection was built through
        // the wrong constructor.
        return constructors.stream()
            .map(this::constructorElement)
            .filter(constructor -> constructor.hasStereotype(AnnotationUtil.INJECT)
                || constructor.hasStereotype(Creator.class))
            .findFirst()
            .map(MethodElement.class::cast)
            .or(() -> Optional.of(constructorElement(constructors.get(0))));
    }

    /**
     * The enum's value lookup method, validated the way Core's {@code BeanIntrospectionWriter}
     * validates it: static, non-private, exactly one {@code String}/{@code CharSequence} parameter,
     * and a return type assignable to the enum. Core turns an ill-formed method into a
     * ProcessingException raised from deep inside the introspection writer, so rejecting it here
     * instead means such a method is simply not a candidate.
     *
     * @return The lookup method, if the enum declares a valid one
     */
    final Optional<MethodElement> enumValueOfMethod() {
        if (classData == null) {
            return Optional.empty();
        }
        return requiredData().methods().stream()
            .filter(method -> "valueOf".equals(method.name()))
            .filter(method -> method.modifiers().contains(ElementModifier.STATIC))
            .filter(method -> !method.modifiers().contains(ElementModifier.PRIVATE))
            .filter(method -> method.parameters().size() == 1)
            .filter(method -> {
                String parameterType = method.parameters().get(0).type().name();
                return String.class.getName().equals(parameterType)
                    || CharSequence.class.getName().equals(parameterType);
            })
            .map(this::methodElement)
            .filter(method -> method.getReturnType().isAssignable(this))
            .findFirst()
            .map(MethodElement.class::cast);
    }

    @Override
    public Optional<MethodElement> getDefaultConstructor() {
        if (classData == null) {
            ClassElement declaration = declaration();
            return declaration == null ? Optional.empty() : declaration.getDefaultConstructor();
        }
        Optional<MethodElement> staticCreator = findDefaultStaticCreator();
        if (staticCreator.isPresent()) {
            return staticCreator;
        }
        if (classData.enumType()) {
            return Optional.empty();
        }
        return requiredData().constructors().stream()
            .filter(constructor -> constructor.parameters().isEmpty())
            .findFirst()
            .map(this::constructorElement);
    }

    /**
     * The element that carries this type's declaration, when this one does not.
     *
     * <p>A {@code ScalaClassElement} is built either from a declaration or from a *reference*
     * to a type -- a method return type, a parameter type, a field type, a type argument. A
     * reference has no {@code classData}, and every member query answered empty for one: the
     * element for the return type of {@code def stream(): Stream[String]} reported no methods,
     * no properties and no constructors, so walking from a method to its return type and on to
     * that type's members -- which is how core resolves introduction, validation and AOP
     * targets -- stopped dead at the first step.</p>
     *
     * <p>Resolved by name, source first and then the classpath, and cached. Neither kind can
     * come back here, since both carry their own declarations.</p>
     */
    private @Nullable ClassElement declaration() {
        if (classData != null) {
            return this;
        }
        if (declarationElement == null) {
            declarationElement = resolveDeclaration();
        }
        return declarationElement == this ? null : declarationElement;
    }

    /**
     * The class this is a reference to, as it is declared: without the type arguments of the reference.
     */
    private @Nullable ClassElement typeDeclaration() {
        if (typeData.primitive() || typeData.arrayDimensions() > 0 || typeData.genericPlaceholder()) {
            return null;
        }
        ClassElement resolved = visitorContext.sourceClassElement(typeData.name())
            .map(ClassElement.class::cast)
            .orElseGet(() -> visitorContext.getClassElement(typeData.name()).orElse(null));
        return resolved == this ? null : resolved;
    }

    private ClassElement resolveDeclaration() {
        ClassElement resolved = typeDeclaration();
        if (resolved == null) {
            return this;
        }
        // The reference knows what the type was used at; the declaration only knows how it was
        // declared. Reflection reads `Function.apply` as `Object apply(Object)` however the
        // `Function` was parameterized, so delegating without carrying the arguments over lost
        // them for every member of a classpath type.
        Map<String, ClassElement> arguments = elementFactory.typeArguments(typeData);
        if (arguments.isEmpty()) {
            return resolved;
        }
        Map<String, ClassElement> declared = resolved.getTypeArguments();
        if (declared.isEmpty()) {
            return resolved;
        }
        Map<String, ClassElement> substituted = new LinkedHashMap<>(declared.size());
        declared.forEach((name, value) -> substituted.put(name, arguments.getOrDefault(name, value)));
        return resolved.withTypeArguments(substituted);
    }

    @Override
    public <T extends Element> List<T> getEnclosedElements(ElementQuery<T> query) {
        if (classData == null) {
            ClassElement declaration = declaration();
            return declaration == null ? List.of() : declaration.getEnclosedElements(query);
        }
        boolean cacheable = isCacheableQuery(query);
        int currentVersion = visitorContext.mutationVersion();
        if (cacheable) {
            if (enclosedElementCacheVersion != currentVersion) {
                enclosedElementCache.clear();
                enclosedElementCacheVersion = currentVersion;
            }
            @SuppressWarnings("unchecked")
            List<T> cached = (List<T>) enclosedElementCache.get(query);
            if (cached != null) {
                return cached;
            }
        }
        ElementQuery.Result<T> result = query.result();
        List<Element> elements = new ArrayList<>();
        Class<T> elementType = result.getElementType();
        if (elementType == ConstructorElement.class) {
            requiredData().constructors().forEach(constructor -> elements.add(constructorElement(constructor)));
            if (!result.isOnlyDeclared()) {
                // A constructor is not inherited by the JVM, but `ElementQuery.CONSTRUCTORS` is
                // defined as `of(ConstructorElement).onlyDeclared()`, so the query without that
                // flag is asking for the superclass's too. Ignoring the flag made the two
                // queries answer identically.
                ScalaHierarchyWalker.collectInheritedConstructors(requiredData().superType(), elements, new HashSet<>(Set.of(getName())), visitorContext);
            }
        } else if (elementType == MethodElement.class) {
            addMethodElements(result, elements);
        } else if (elementType == FieldElement.class) {
            addFieldElements(result, elements);
        } else if (elementType == PropertyElement.class) {
            elements.addAll(propertyElements(result));
        } else if (elementType == ClassElement.class) {
            // A source nested class is both enclosed by this one in the compilation and named
            // among its nested types, and was listed once for each.
            Set<String> nestedNames = new HashSet<>();
            for (ScalaClassElement nested : visitorContext.sourceClassElementsEnclosedBy(getName())) {
                if (nestedNames.add(nested.getName())) {
                    elements.add(nested);
                }
            }
            for (String nested : requiredData().nestedTypeNames()) {
                if (nestedNames.add(nested)) {
                    visitorContext.getClassElement(nested).ifPresent(elements::add);
                }
            }
        } else if (elementType == MemberElement.class) {
            addFieldElements(result, elements);
            addMethodElements(result, elements);
            if (!result.isExcludePropertyElements()) {
                elements.addAll(propertyElements(result));
            }
        }
        boolean onlyExecutable = executableMethodsOnly && result.getNamePredicates().isEmpty();
        List<T> computed = elements.stream()
            .filter(element -> ScalaElementQueryMatcher.matches(this, result, element))
            .filter(element -> !onlyExecutable
                || !(element instanceof MethodElement method)
                || element instanceof ConstructorElement
                // The method's own metadata: its full metadata reads through to its type's, and
                // this type's carries the producing field's @Executable. Not only what it
                // declares either: an override without @Get serves the @Get of the trait method
                // it implements, as a class's does.
                || method.getMethodAnnotationMetadata().hasStereotype(Executable.class))
            .map(elementType::cast)
            .toList();
        if (cacheable && visitorContext.mutationVersion() == currentVersion) {
            enclosedElementCache.put(query, computed);
        }
        return computed;
    }

    @SuppressWarnings("ReferenceEquality")
    private static boolean isCacheableQuery(ElementQuery<?> query) {
        return query == ElementQuery.ALL_METHODS
            || query == ElementQuery.ALL_FIELDS
            || query == ElementQuery.CONSTRUCTORS
            || query == ElementQuery.ALL_FIELD_AND_METHODS;
    }

    /**
     * This type as the bean an {@code object}'s {@code MODULE$} field produces, listing of its
     * methods only those that are executable themselves; see {@link ScalaModuleInstance}. A
     * method asked for by name is still found, as core asks for a {@code preDestroy} method.
     *
     * @return The view
     */
    ScalaClassElement withExecutableMethodsOnly() {
        ScalaClassElement view = (ScalaClassElement) copy(typeData, copiedAnnotationMetadata());
        view.executableMethodsOnly = true;
        return view;
    }

    /**
     * The properties a query for {@code PropertyElement} answers with.
     *
     * <p>A Scala class declares its properties, and those come first. What Java's conventions
     * make of the members -- getters and setters, which is all a Java class has -- is merged
     * in after them, as core's own model answers. Only the declared ones of each when only
     * the declared ones are asked for.</p>
     *
     * @param result The query
     * @return The properties
     */
    private List<PropertyElement> propertyElements(ElementQuery.Result<?> result) {
        Map<String, PropertyElement> properties = new LinkedHashMap<>();
        requiredData().properties().stream()
            .map(this::propertyElement)
            .forEach(propertyElement -> properties.put(propertyElement.getName(), propertyElement));
        if (!result.isOnlyDeclared()) {
            // As KotlinClassElement answers the same query: the properties of every supertype
            // too, unless only the declared ones are asked for. The members of a supertype
            // were already listed by a method or field query; its properties were not.
            ScalaHierarchyWalker.collectInheritedProperties(this, properties, new HashSet<>(), this, Map.of(), visitorContext);
            properties.replaceAll((name, property) -> withOverriddenAccessors(property));
        }
        // And what Java's conventions make of the members, merged rather than used only when
        // there is nothing else: a `getNickname()` beside an inherited `var` is a property too.
        for (PropertyElement beanProperty : getBeanProperties()) {
            if (!result.isOnlyDeclared() || declaredHere(beanProperty)) {
                properties.putIfAbsent(beanProperty.getName(), beanProperty);
            }
        }
        return List.copyOf(properties.values());
    }

    /**
     * Whether this class declares a property, judged by its accessors and field. A property
     * {@code getBeanProperties} derives from an inherited getter reports this class as its
     * declaring type, since that is the type it was resolved for; the getter itself still
     * names the parent.
     *
     * @param propertyElement The property
     * @return Whether one of its members is declared by this class
     */
    private boolean declaredHere(PropertyElement propertyElement) {
        List<MemberElement> members = new ArrayList<>(3);
        propertyElement.getReadMethod().ifPresent(members::add);
        propertyElement.getWriteMethod().ifPresent(members::add);
        propertyElement.getField().ifPresent(members::add);
        if (members.isEmpty()) {
            return propertyElement.getDeclaringType().getName().equals(getName());
        }
        return members.stream().anyMatch(member -> member.getDeclaringType().getName().equals(getName()));
    }

    private <T extends Element> void addMethodElements(ElementQuery.Result<T> result, List<Element> elements) {
        ScalaClassData data = data();
        if (data == null) {
            return;
        }
        // `includeOverriddenMethods` asks for every declaration rather than the one that wins,
        // so the signature set that normally hides a supertype's declaration is not given to
        // the walk. The visited-type set still stops a type being read twice.
        Map<ScalaHierarchyWalker.MethodSignature, Integer> signatures = new HashMap<>();
        int first = elements.size();
        data.methods().forEach(method -> addMethodElement(method, this, signatures, elements));
        if (!result.isOnlyDeclared()) {
            Map<ScalaHierarchyWalker.MethodSignature, Integer> inheritedSignatures =
                result.isIncludeOverriddenMethods() ? null : signatures;
            List<ScalaTypeData> roots = new ArrayList<>();
            if (data.superType() != null) {
                roots.add(data.superType());
            }
            roots.addAll(data.interfaces());
            ScalaHierarchyWalker.collectInheritedMethods(this, roots, inheritedSignatures, elements, visitorContext);
            if (result.isIncludeOverriddenMethods()) {
                supertypesFirst(elements.subList(first, elements.size()));
            }
        }
    }

    /**
     * Orders the declarations of overridden methods as the other languages do, those of the
     * supertypes before those overriding them: the creator of introduction advice reads the list
     * backwards and implements the first declaration it meets.
     */
    private void supertypesFirst(List<Element> methods) {
        Map<String, List<Element>> byDeclaringType = new LinkedHashMap<>();
        for (Element method : methods) {
            byDeclaringType.computeIfAbsent(((MethodElement) method).getDeclaringType().getName(), ignored -> new ArrayList<>()).add(method);
        }
        // The walk reads a type after every type which extends it
        List<List<Element>> types = new ArrayList<>(byDeclaringType.values());
        Collections.reverse(types);
        int index = 0;
        for (List<Element> type : types) {
            for (Element method : type) {
                methods.set(index++, method);
            }
        }
        // Of types that do not extend each other, the one whose method Scala calls comes last
        Map<ScalaHierarchyWalker.MethodSignature, Integer> last = new HashMap<>();
        for (int i = 0; i < methods.size(); i++) {
            if (methods.get(i) instanceof ScalaMethodElement method) {
                Integer previous = last.put(ScalaHierarchyWalker.signature(method.methodData), i);
                if (previous != null && isMemberInsteadOf((MethodElement) methods.get(previous), method)) {
                    Collections.swap(methods, previous, i);
                }
            }
        }
    }

    /**
     * Whether a call on this class reaches one of two methods it inherits and not the other.
     */
    private boolean isMemberInsteadOf(MethodElement method, MethodElement other) {
        return classData != null
            && method instanceof ScalaMethodElement first
            && other instanceof ScalaMethodElement second
            && visitorContext.overrideResolver().isMemberInsteadOf(
                classData.nativeType(), method.getName(), first.methodData.nativeType(), second.methodData.nativeType());
    }

    private boolean overridesInThisClass(ScalaMethodElement method, MethodElement other) {
        return classData != null
            && other instanceof ScalaMethodElement overridden
            && visitorContext.overrideResolver().overrides(
                classData.nativeType(), method.getName(), method.methodData.nativeType(), overridden.methodData.nativeType());
    }

    private boolean isMemberInsteadOf(Optional<MethodElement> method, Optional<MethodElement> other) {
        return method.isPresent() && other.isPresent() && isMemberInsteadOf(method.get(), other.get());
    }

    /**
     * What two properties of the same name are for this class: the one it reads, with the setter
     * of the other when that is the one it writes with. An override of the getter alone leaves
     * the setter of the supertype in place.
     *
     * @param known A property of this class
     * @param other Another, of a supertype
     * @return The property of this class
     */
    final PropertyElement effectiveProperty(PropertyElement known, PropertyElement other) {
        boolean readsOther = isMemberInsteadOf(other.getReadMethod(), known.getReadMethod());
        ScalaPropertyElement read = (ScalaPropertyElement) (readsOther ? other : known);
        ScalaPropertyElement overridden = (ScalaPropertyElement) (readsOther ? known : other);
        boolean writesOverridden = overridden.getWriteMethod().filter(method -> !method.isPrivate()).isPresent()
            && (read.getWriteMethod().isEmpty() || isMemberInsteadOf(overridden.getWriteMethod(), read.getWriteMethod()));
        if (!writesOverridden || !overridden.isWrittenWithTypeOf(read)) {
            return read;
        }
        // One element for each pair, as visitors annotate it
        return effectiveProperties.computeIfAbsent(read, ignored -> new IdentityHashMap<>())
            .computeIfAbsent(overridden, ignored -> read.withWriteMethodOf(overridden));
    }

    /**
     * A property with the accessors this class calls. A getter alone, {@code def label}, is no
     * property where it is declared, but it can override that of one.
     */
    private PropertyElement withOverriddenAccessors(PropertyElement property) {
        if (!(property instanceof ScalaPropertyElement scalaProperty)
            || Stream.of(property.getReadMethod(), property.getWriteMethod()).flatMap(Optional::stream)
                .allMatch(accessor -> accessor.getDeclaringType().getName().equals(getName()))) {
            return property;
        }
        PropertyElement known = overriddenAccessors.get(property);
        if (known != null) {
            return known;
        }
        ScalaPropertyElement effective = scalaProperty;
        Optional<ScalaPropertyElement> getter = overridingAccessor(property.getName(), property.getReadMethod());
        if (getter.isPresent()) {
            effective = (ScalaPropertyElement) effectiveProperty(getter.get(), effective);
        }
        Optional<ScalaPropertyElement> setter = overridingAccessor(property.getName(), effective.getWriteMethod());
        if (setter.isPresent()) {
            effective = effective.withWriteMethodOf(setter.get());
        }
        overriddenAccessors.put(property, effective);
        return effective;
    }

    private Optional<ScalaPropertyElement> overridingAccessor(String propertyName, Optional<MethodElement> accessor) {
        return accessor.flatMap(overridden -> accessorMethods().getOrDefault(overridden.getName(), List.of()).stream()
            // An overload of a setter is a member as well
            .filter(method -> isMemberInsteadOf(method, overridden) && overridesInThisClass(method, overridden))
            .findFirst()
            .map(method -> ScalaPropertyElement.ofAccessor(method, propertyName, this, visitorContext)));
    }

    private Map<String, List<ScalaMethodElement>> accessorMethods() {
        if (accessorMethods == null) {
            Map<String, List<ScalaMethodElement>> methods = new HashMap<>();
            // Asked for by name, all are answered, also by the type of an object which has the executable ones only
            for (MethodElement method : getEnclosedElements(ElementQuery.ALL_METHODS.named(name -> true))) {
                if (method instanceof ScalaMethodElement scalaMethod
                    && scalaMethod.getDeclaringType() instanceof ScalaClassElement
                    && scalaMethod.methodData.parameters().size() <= 1) {
                    methods.computeIfAbsent(method.getName(), ignored -> new ArrayList<>()).add(scalaMethod);
                }
            }
            accessorMethods = methods;
        }
        return accessorMethods;
    }

    final void addMethodElement(
        ScalaMethodData method,
        ScalaClassElement declaringElement,
        Map<ScalaHierarchyWalker.MethodSignature, Integer> signatures,
        List<Element> elements) {
        Integer known = signatures.putIfAbsent(ScalaHierarchyWalker.signature(method), elements.size());
        if (known == null) {
            elements.add(declares(declaringElement) ? methodElement(method) : inheritedMethodElement(declaringElement, method));
        } else if (!declares(declaringElement)) {
            MethodElement other = inheritedMethodElement(declaringElement, method);
            if (isMemberInsteadOf(other, (MethodElement) elements.get(known))) {
                elements.set(known, other);
            }
        }
    }

    /**
     * Whether a member declared by the given element is this class's own: the element that
     * declares it is this very element, not a supertype's and not another copy of this class,
     * whose caches are its own.
     */
    @SuppressWarnings("ReferenceEquality")
    private boolean declares(ScalaClassElement declaringElement) {
        return declaringElement == this;
    }

    private <T extends Element> void addFieldElements(ElementQuery.Result<T> result, List<Element> elements) {
        ScalaClassData data = data();
        if (data == null) {
            return;
        }
        // Fields are de-duplicated by name, not signature: a subclass field shadows a
        // superclass field of the same name rather than overloading it.
        Set<String> fieldNames = new HashSet<>();
        addDeclaredFieldElements(this, data, result, fieldNames, elements);
        if (!result.isOnlyDeclared()) {
            // This walk did not exist, so inherited @Inject and @Value fields and inherited
            // @ConfigurationProperties state were always missed.
            Set<String> visited = new HashSet<>();
            visited.add(getName());
            ScalaHierarchyWalker.collectInheritedFields(this, data.superType(), result, fieldNames, elements, visited, visitorContext);
            data.interfaces().forEach(interfaceType ->
                ScalaHierarchyWalker.collectInheritedFields(this, interfaceType, result, fieldNames, elements, visited, visitorContext));
        }
    }

    final <T extends Element> void addDeclaredFieldElements(
        ScalaClassElement declaringElement,
        ScalaClassData data,
        ElementQuery.Result<T> result,
        Set<String> fieldNames,
        List<Element> elements) {
        addDeclaredFieldElements(declaringElement, data.fields(), result, fieldNames, elements);
    }

    final <T extends Element> void addDeclaredFieldElements(
        ScalaClassElement declaringElement,
        List<ScalaFieldData> fields,
        ElementQuery.Result<T> result,
        Set<String> fieldNames,
        List<Element> elements) {
        fields.forEach(field -> {
            if (!fieldNames.add(field.name())) {
                return;
            }
            if (field.enumConstant()) {
                if (result.isIncludeEnumConstants() && declaringElement instanceof ScalaEnumElement enumElement) {
                    elements.add(enumElement.enumConstantElement(field));
                }
            } else {
                elements.add(declares(declaringElement) ? fieldElement(field) : inheritedFieldElement(declaringElement, field));
            }
        });
    }

    /**
     * Builds this type's members through the factory it was built through, when that is not the
     * context's. An element built through a read-only factory accepts annotation changes and
     * keeps them to itself, out of the metadata shared with every other lookup, and its members
     * have to as well: through the shared view a visitor annotating
     * {@code readOnlyClass.findMethod(...).get()} changed what every later visitor saw.
     *
     * @param factory The factory this type was built through
     */
    final void isolateMembers(ElementAnnotationMetadataFactory factory) {
        this.memberMetadataFactory = factory;
    }

    /**
     * Whether the members of this type keep annotation changes to themselves; see
     * {@link #isolateMembers}.
     */
    final boolean isIsolated() {
        return memberMetadataFactory != null;
    }

    /**
     * A member's view of its metadata as this type hands it out: the shared view, or a copy built
     * by the factory this type was built through; see {@link #isolateMembers}.
     */
    private ElementAnnotationMetadata isolated(ElementAnnotationMetadata shared) {
        ElementAnnotationMetadataFactory factory = memberMetadataFactory;
        return factory == null ? shared : factory.buildMutable(shared.getAnnotationMetadata());
    }

    /**
     * The method or constructor, with its parameters read through the factory this type was
     * built through as well; see {@link #isolateMembers}.
     */
    private <M extends ScalaMethodElement> M withIsolatedParameters(M method) {
        ElementAnnotationMetadataFactory factory = memberMetadataFactory;
        if (factory != null) {
            for (ParameterElement parameter : method.getParameters()) {
                if (parameter instanceof AbstractScalaElement scalaParameter) {
                    scalaParameter.readThrough(factory);
                }
            }
        }
        return method;
    }

    final ScalaConstructorElement constructorElement(ScalaMethodData constructor) {
        if (memberMetadataFactory != null) {
            return constructorElements.computeIfAbsent(constructor, ignored -> withIsolatedParameters(new ScalaConstructorElement(
                this, constructor, visitorContext, isolated(visitorContext.ownerScope(getName(), constructor).ownerView()))));
        }
        return constructorElements.computeIfAbsent(constructor, ignored -> new ScalaConstructorElement(this, constructor, visitorContext));
    }

    final ScalaMethodElement methodElement(ScalaMethodData method) {
        if (memberMetadataFactory != null) {
            return methodElements.computeIfAbsent(method, ignored -> withIsolatedParameters(new ScalaMethodElement(
                this, this, method, visitorContext, isolated(visitorContext.ownerScope(getName(), method).ownerView()))));
        }
        return methodElements.computeIfAbsent(method, ignored -> new ScalaMethodElement(this, method, visitorContext));
    }

    final ScalaFieldElement fieldElement(ScalaFieldData field) {
        if (memberMetadataFactory != null) {
            return fieldElements.computeIfAbsent(field, ignored -> new ScalaFieldElement(
                this, this, field, visitorContext, isolated(visitorContext.ownerScope(getName(), field).sharedView())));
        }
        return fieldElements.computeIfAbsent(field, ignored -> new ScalaFieldElement(this, field, visitorContext));
    }

    final ScalaEnumConstantElement enumConstantElement(ScalaFieldData field) {
        if (this instanceof ScalaEnumElement enumElement) {
            return enumConstantElements.computeIfAbsent(field, ignored -> new ScalaEnumConstantElement(enumElement, field, visitorContext));
        }
        throw new IllegalStateException("Declaring class must be a ScalaEnumElement");
    }

    final ScalaPropertyElement propertyElement(ScalaPropertyData property) {
        return propertyElements.computeIfAbsent(property, ignored -> new ScalaPropertyElement(this, property, visitorContext));
    }

    /**
     * A property this class inherits, read through this class.
     *
     * <p>Not the declaring type's element: a bean property is resolved for the type it is read
     * through, so annotating the property of a super type must not annotate the same property
     * read through a subclass, nor the other way round -- micronaut-serialization annotates the
     * properties each type names in its own {@code @JsonIgnoreProperties}, and one type's
     * choice leaked into every other type in the hierarchy.</p>
     *
     * @param declaringElement The type declaring the property
     * @param property The property as it is declared, which is what tells it from another
     * @param typeArguments The type arguments this class gives the declaring type
     * @return The property as read through this class
     */
    final ScalaPropertyElement inheritedPropertyElement(
        ScalaClassElement declaringElement, ScalaPropertyData property, Map<String, ScalaTypeData> typeArguments) {
        if (declares(declaringElement)) {
            return propertyElement(property);
        }
        return propertyElements.computeIfAbsent(property, ignored ->
            new ScalaPropertyElement(declaringElement, this, ScalaTypeSubstitutor.substitute(property, typeArguments), visitorContext));
    }

    /**
     * A method this class inherits, read through this class: owned by this class, which its
     * mutations belong to, and not to the declaration or to another class inheriting it.
     *
     * @param declaringElement The type declaring the method
     * @param method The method, with this class's type arguments applied
     * @return The method as read through this class
     */
    final ScalaMethodElement inheritedMethodElement(ScalaClassElement declaringElement, ScalaMethodData method) {
        return withIsolatedParameters(new ScalaMethodElement(declaringElement, this, method, visitorContext, isolated(visitorContext.ownerScope(getName(), method).ownerView())));
    }

    /**
     * The declarations of the methods with a name in the supertypes of this class.
     *
     * @param name The method name
     * @return The methods as read through this class, whether this class inherits or overrides them
     */
    final List<ScalaMethodElement> inheritedDeclarations(String name) {
        if (inheritedDeclarations == null) {
            inheritedDeclarations = ScalaHierarchyWalker.inheritedDeclarations(this, visitorContext);
        }
        return inheritedDeclarations.getOrDefault(name, List.of()).stream()
            .map(inherited -> inheritedMethodElement(
                inherited.declaringElement(), ScalaTypeSubstitutor.substitute(inherited.method(), inherited.typeArguments())))
            .toList();
    }

    /**
     * A field this class inherits, read through this class: owned by this class, and with its
     * mutations shared with the declaration until a bean property of this class mutates it.
     *
     * @param declaringElement The type declaring the field
     * @param field The field, with this class's type arguments applied
     * @return The field as read through this class
     */
    final ScalaFieldElement inheritedFieldElement(ScalaClassElement declaringElement, ScalaFieldData field) {
        return new ScalaFieldElement(declaringElement, this, field, visitorContext, isolated(visitorContext.ownerScope(getName(), field).sharedView()));
    }

    /**
     * An accessor of a property read through this class: this class's view of the accessor,
     * through which a mutation made on the property belongs to this class alone -- for a
     * property this class declares as for one it inherits, since the declaring type's own
     * choice must not reach the subclasses either.
     *
     * @param declaringElement The type declaring the accessor
     * @param method The accessor
     * @return The accessor as a component of the property
     */
    final ScalaMethodElement propertyAccessorElement(ScalaClassElement declaringElement, ScalaMethodData method) {
        return withIsolatedParameters(new ScalaMethodElement(declaringElement, this, method, visitorContext, isolated(visitorContext.ownerScope(getName(), method).ownerView())));
    }

    /**
     * The field of a property read through this class; see {@link #propertyAccessorElement}.
     *
     * @param declaringElement The type declaring the field
     * @param field The field
     * @return The field as a component of the property
     */
    final ScalaFieldElement propertyFieldElement(ScalaClassElement declaringElement, ScalaFieldData field) {
        return new ScalaFieldElement(declaringElement, this, field, visitorContext, isolated(visitorContext.ownerScope(getName(), field).ownerView()));
    }

    @Override
    public String getPackageName() {
        return NameUtils.getPackageName(getName());
    }

    /**
     * The source-level name of the type, with nested types separated by a dot.
     *
     * <p>Core's default returns {@link #getName()}, which is the binary name -- {@code
     * nest.Outer$Inner}. The Java module answers with the qualified name,
     * {@code nest.Outer.Inner}, and this is what reaches users in diagnostics and in
     * introspection naming.</p>
     */
    @Override
    public String getCanonicalName() {
        if (classData == null && getName().indexOf('$') > 0 && typeData.arrayDimensions() == 0 && !typeData.primitive()) {
            // A reference -- `Outer.Box[String]` -- has no class data of its own, and fell back
            // to the binary name. It names the declaration, so it has the declaration's name.
            ClassElement declaration = declaration();
            if (declaration != null && declaration != this) {
                return declaration.getCanonicalName();
            }
        }
        String enclosingTypeName = classData == null ? null : classData.enclosingTypeName();
        if (enclosingTypeName == null) {
            return defaultCanonicalName();
        }
        String enclosing = visitorContext.sourceClassElement(enclosingTypeName)
            .map(ClassElement.class::cast)
            .or(() -> ScalaHierarchyWalker.classpathElement(enclosingTypeName, visitorContext))
            .map(ClassElement::getCanonicalName)
            .orElse(enclosingTypeName);
        return enclosing + "." + nestedSimpleName(getName());
    }

    private String defaultCanonicalName() {
        // Core's default, which cannot be reached with `super` from here because it is declared
        // on ClassElement rather than on a supertype of this class.
        if (isOptional()) {
            return getFirstTypeArgument().map(ClassElement::getName).orElse(Object.class.getName());
        }
        return getName();
    }

    private static String nestedSimpleName(String name) {
        int index = name.lastIndexOf('$');
        return index > -1 ? name.substring(index + 1) : name;
    }

    @Override
    public PackageElement getPackage() {
        return visitorContext.packageElement(getPackageName());
    }

    final boolean hasNullMarked() {
        if (hasDeclaredAnnotation(AbstractScalaMemberElement.NULL_UNMARKED)) {
            return false;
        }
        if (hasStereotype(NullMarked.class)) {
            return true;
        }
        Optional<ClassElement> enclosing = getEnclosingType();
        if (enclosing.isPresent()) {
            return enclosing.get() instanceof ScalaClassElement scalaEnclosing
                ? scalaEnclosing.hasNullMarked()
                : enclosing.get().hasStereotype(NullMarked.class)
                    && !enclosing.get().hasAnnotation(AbstractScalaMemberElement.NULL_UNMARKED);
        }
        PackageElement pkg = getPackage();
        return pkg.hasStereotype(NullMarked.class)
            && !pkg.hasAnnotation(AbstractScalaMemberElement.NULL_UNMARKED);
    }

    @Override
    public boolean isNonNull() {
        return ArrayableClassElement.super.isNonNull()
            || (!isPrimitive() && !isVoid() && hasNullMarked() && !isNullable());
    }

    @Override
    public ClassElement withArrayDimensions(int arrayDimensions) {
        if (arrayDimensions == getArrayDimensions()) {
            return this;
        }
        if (arrayDimensions < getArrayDimensions()) {
            return arrayComponent().withArrayDimensions(arrayDimensions);
        }
        return arrayOfThis(ScalaTypeData.arrayOf(typeData, List.of(), false)).withArrayDimensions(arrayDimensions);
    }

    /**
     * An array of this type, with the annotations of the array apart from those of this type.
     *
     * @param arrayType The type of the array
     * @return The array
     */
    final ScalaClassElement arrayOfThis(ScalaTypeData arrayType) {
        ScalaClassElement array = newCopy(arrayType, visitorContext.withoutNullability(getAnnotationMetadata()));
        array.executableMethodsOnly = executableMethodsOnly;
        array.memberMetadataFactory = memberMetadataFactory;
        array.typeUseMetadata = new OwnerScopedAnnotationMetadata.Scope(
            arrayType.annotatedTypeUse()
                ? MutableAnnotationMetadata.of(visitorContext.annotationMetadata(arrayType)) : new MutableAnnotationMetadata(),
            visitorContext.getScalaAnnotationMetadataBuilder()).sharedView();
        array.arrayComponent = isArray() || typeUseMetadata != null || typeData.annotatedTypeUse() ? this : asTypeUse();
        if (memberMetadataFactory != null) {
            array.readThrough(memberMetadataFactory);
        }
        return array;
    }

    /**
     * A use of this type to annotate: the element of a class is its declaration.
     */
    private ScalaClassElement asTypeUse() {
        ScalaClassElement use = (ScalaClassElement) copy(typeData, copiedAnnotationMetadata());
        use.typeUseMetadata = new OwnerScopedAnnotationMetadata.Scope(
            new MutableAnnotationMetadata(), visitorContext.getScalaAnnotationMetadataBuilder()).sharedView();
        return use;
    }

    private ScalaClassElement arrayComponent() {
        if (arrayComponent == null) {
            // Known by its dimensions only, as the bound of a type parameter is
            ScalaClassElement component = (ScalaClassElement) copy(typeData.withArrayDimensions(getArrayDimensions() - 1), copiedAnnotationMetadata());
            component.typeArgumentElements = typeArgumentElements;
            arrayComponent = component;
        }
        return arrayComponent;
    }

    @Override
    public int getArrayDimensions() {
        return typeData.arrayDimensions();
    }

    @Override
    public boolean isPrimitive() {
        return typeData.primitive();
    }

    @Override
    public boolean isContainerType() {
        return ScalaContainerTypes.isContainerType(this);
    }

    @Override
    public Map<String, Map<String, ClassElement>> getAllTypeArguments() {
        return ScalaContainerTypes.withIterableTypeArguments(
            this, ArrayableClassElement.super.getAllTypeArguments());
    }

    @Override
    public ClassElement withTypeArguments(Map<String, ClassElement> typeArguments) {
        if (typeArguments == null || typeArguments.isEmpty()) {
            return this;
        }
        // Micronaut calls this wherever it resolves generics -- `foldBoundGenericTypes`,
        // factory return types, `AstBeanPropertiesUtils`. Returning `this` handed the
        // caller back the unsubstituted type with no way to tell that nothing happened.
        Map<String, ScalaTypeData> resolved = new LinkedHashMap<>();
        typeArguments.forEach((name, element) -> resolved.put(name, typeDataOf(element)));
        ScalaTypeData newTypeData = typeData.withTypeArguments(resolved);
        ClassElement copied = copy(newTypeData, copiedAnnotationMetadata());
        if (copied instanceof ScalaClassElement scalaCopy && ScalaVisitorContext.hasAnnotatedTypeUse(newTypeData)) {
            // The arguments as given, with what visitors have added to them
            Map<String, ClassElement> arguments = new LinkedHashMap<>(elementFactory.typeArguments(newTypeData));
            typeArguments.forEach((name, element) -> {
                if (element instanceof ScalaClassElement scalaElement && scalaElement.typeUseMetadata != null) {
                    arguments.put(name, element);
                }
            });
            scalaCopy.typeArgumentElements = arguments;
        }
        if (arrayComponent != null && copied instanceof ScalaClassElement scalaCopy) {
            scalaCopy.arrayComponent = (ScalaClassElement) arrayComponent.withTypeArguments(typeArguments);
        }
        return copied;
    }

    /**
     * This declaration as a supertype reference names it: {@code Base[String]} rather than
     * {@code Base[T]}. The members inherited through the reference are substituted, and the
     * type they report as declaring them has to be as well, or
     * {@code method.getDeclaringType().getTypeArguments()} answered {@code T} for a method whose
     * own signature already said {@code String}.
     *
     * @param reference The supertype reference
     * @return This element with the reference's type arguments, or this element when it has none
     */
    final ScalaClassElement parameterizedAs(ScalaTypeData reference) {
        Map<String, ScalaTypeData> arguments = reference.typeArguments();
        if (arguments.isEmpty() || classData == null) {
            return this;
        }
        return (ScalaClassElement) copy(typeData.withTypeArguments(arguments), copiedAnnotationMetadata());
    }

    /**
     * This element with other type data or other metadata, and otherwise the same: the same
     * declaration, and the same kind -- an enum's copy is an enum, so that its constants are
     * still produced. Every {@code with...} goes through here.
     */
    ClassElement copy(ScalaTypeData newTypeData, AnnotationMetadata annotationMetadata) {
        ScalaClassElement copied = newCopy(newTypeData, annotationMetadata);
        // Core re-annotates the produced type of a factory before reading its methods.
        copied.executableMethodsOnly = executableMethodsOnly;
        // And a read-only type's copies, such as its parameterised views, stay read-only.
        copied.memberMetadataFactory = memberMetadataFactory;
        if (newTypeData.arrayDimensions() == getArrayDimensions()) {
            copied.arrayComponent = arrayComponent;
        }
        if (typeUseMetadata != null) {
            // What visitors have added to this use of the type, and to its arguments
            copied.usedDeclaration = usedDeclaration;
            copied.typeUseMetadata = new OwnerScopedAnnotationMetadata.Scope(
                MutableAnnotationMetadata.of(typeUseMetadata.getAnnotationMetadata()),
                new ArrayList<>(typeUseMetadata.removals()),
                visitorContext.getScalaAnnotationMetadataBuilder()).sharedView();
            copied.presetAnnotationMetadata = presetAnnotationMetadata;
            if (newTypeData.typeArguments().equals(typeData.typeArguments())) {
                copied.typeArgumentElements = getTypeArguments();
            }
        }
        if (memberMetadataFactory != null) {
            copied.readThrough(memberMetadataFactory);
        }
        return copied;
    }

    /**
     * The annotations for a {@link #copy}, which is given those of the use of the type apart.
     */
    private AnnotationMetadata copiedAnnotationMetadata() {
        return typeUseMetadata == null ? getAnnotationMetadata() : super.getAnnotationMetadata();
    }

    /**
     * A new element of this kind for {@link #copy}, which sets what every copy shares.
     *
     * @param newTypeData The type data of the copy
     * @param annotationMetadata The metadata of the copy
     * @return The copy
     */
    ScalaClassElement newCopy(ScalaTypeData newTypeData, AnnotationMetadata annotationMetadata) {
        return classData == null
            ? new ScalaClassElement(newTypeData, visitorContext, annotationMetadata)
            : new ScalaClassElement(classData, newTypeData, visitorContext, annotationMetadata);
    }

    /**
     * The {@link ScalaTypeData} behind a class element. Elements from outside this
     * compilation carry no Scala type data, so a minimal one is built from the Element API
     * itself; their native type is deliberately not borrowed, since only a dotty tree or
     * symbol is usable as one.
     */
    private static ScalaTypeData typeDataOf(ClassElement element) {
        if (element instanceof ScalaClassElement scalaClassElement) {
            return scalaClassElement.typeData;
        }
        return new ScalaTypeData(
            element.getName(),
            element.isPrimitive(),
            element.getArrayDimensions(),
            element.isInterface(),
            Map.of(),
            null,
            List.of(),
            List.of(),
            false,
            null
        );
    }

    /**
     * This declaration as referred to from one place, with metadata of its own.
     *
     * <p>The element for a classpath class is cached, so that the same type reached twice is
     * one element. A reference to it from a parameter, a return type or a type argument is
     * not the declaration, though: a visitor that annotates the parameter's type means that
     * parameter, and writing into the shared element made every use of {@code String} in the
     * compilation carry the last such annotation. The reference starts from the declaration's
     * metadata -- so {@code @MappedEntity} on the class is visible on the reference -- and is
     * mutated on its own from there, which is also how javac's model behaves.</p>
     *
     * @return A reference element for this declaration
     */
    ScalaClassElement useSiteReference() {
        return (ScalaClassElement) copy(typeData, MutableAnnotationMetadata.of(copiedAnnotationMetadata()));
    }

    @Override
    public ClassElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        // Both forms keep the type data. Rebuilding a declaration from its class data alone
        // dropped the array dimensions and the type arguments the element had been given, and
        // the introspection visitor calls this on every property type: `Array[Inner]` was
        // written as `Inner`, and a bound `Repo[Book, Long]` went back to `Repo[E, ID]`.
        ClassElement copied = copy(typeData, annotationMetadata);
        if (copied instanceof ScalaClassElement scalaCopy) {
            scalaCopy.presetAnnotationMetadata = true;
        }
        return copied;
    }

    @Override
    protected Class<?> equalityType() {
        return ScalaClassElement.class;
    }

    @Override
    protected Object equalityKey() {
        return new ClassElementKey(getName(), getArrayDimensions());
    }

    /**
     * The identity of a class element: the type it names, not the compiler structure it was
     * read from.
     *
     * <p>Shared by every element kind so that a type read from source and the
     * same type read from the classpath are one element as far as Micronaut's element caches
     * are concerned. Placeholders and wildcards deliberately do not use it -- their identity
     * is the variable or the bounds, not the erasure.</p>
     *
     * @param name The type name
     * @param arrayDimensions The number of array dimensions
     */
    record ClassElementKey(String name, int arrayDimensions) {
    }
}
