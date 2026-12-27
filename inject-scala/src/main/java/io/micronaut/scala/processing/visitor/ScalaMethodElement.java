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

import io.micronaut.context.annotation.ConfigurationReader;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.MethodElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.MutatedMethodElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;
import io.micronaut.inject.ast.beans.BeanElementBuilder;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Scala method element.
 */
public class ScalaMethodElement extends AbstractScalaMemberElement implements MethodElement {

    private static final String SCALA_OPTION = "scala.Option";
    private static final Set<String> WRAPPER_TYPES = Set.of(
        "java.lang.Boolean", "java.lang.Byte", "java.lang.Character", "java.lang.Short",
        "java.lang.Integer", "java.lang.Long", "java.lang.Float", "java.lang.Double"
    );

    protected final ScalaClassElement declaringType;
    protected final ScalaVisitorContext visitorContext;
    protected final ScalaMethodData methodData;
    private final ClassElement owningType;
    @Nullable
    private final AnnotationMetadata presetAnnotationMetadata;
    @Nullable
    private ElementAnnotationMetadata methodAnnotationMetadata;
    @Nullable
    private AnnotationMetadata annotationMetadata;
    @Nullable
    private ClassElement returnType;
    @Nullable
    private ClassElement genericReturnType;
    private ParameterElement[] parameters;

    ScalaMethodElement(ScalaClassElement declaringType, ScalaMethodData methodData, ScalaVisitorContext visitorContext) {
        this(declaringType, methodData, visitorContext, null);
    }

    ScalaMethodElement(
        ScalaClassElement declaringType,
        ScalaMethodData methodData,
        ScalaVisitorContext visitorContext,
        @Nullable
        AnnotationMetadata presetAnnotationMetadata) {
        this(declaringType, declaringType, methodData, visitorContext, presetAnnotationMetadata);
    }

    private ScalaMethodElement(
        ScalaClassElement declaringType,
        ClassElement owningType,
        ScalaMethodData methodData,
        ScalaVisitorContext visitorContext,
        @Nullable
        AnnotationMetadata presetAnnotationMetadata) {
        this(declaringType, owningType, methodData, visitorContext, presetAnnotationMetadata, null);
    }

    private ScalaMethodElement(
        ScalaClassElement declaringType,
        ClassElement owningType,
        ScalaMethodData methodData,
        ScalaVisitorContext visitorContext,
        @Nullable
        AnnotationMetadata presetAnnotationMetadata,
        @Nullable
        ElementAnnotationMetadata sharedMethodAnnotationMetadata) {
        super(
            declaringType,
            methodData.name(),
            methodData.nativeType(),
            methodData.modifiers(),
            // The owning type's view: what is added to the method through one type is not added
            // to it for the others inheriting it; see OwnerScopedAnnotationMetadata
            visitorContext.ownerScope(owningType.getName(), methodData).ownerView(),
            visitorContext.getScalaAnnotationMetadataBuilder()
        );
        this.declaringType = declaringType;
        this.owningType = owningType;
        this.visitorContext = visitorContext;
        this.methodData = methodData;
        this.presetAnnotationMetadata = presetAnnotationMetadata;
        this.methodAnnotationMetadata = sharedMethodAnnotationMetadata;
        this.parameters = methodData.parameters().stream()
            .map(parameter -> ScalaParameterElement.ofMethod(this, declaringType, parameter, visitorContext))
            .toArray(ParameterElement[]::new);
    }

    /**
     * The method with the given view of its metadata: the view of the type it is read through,
     * or of the bean property it is an accessor of; see {@link OwnerScopedAnnotationMetadata}.
     *
     * @param declaringType The type declaring the method
     * @param owningType The type the method is read through
     * @param methodData The method
     * @param visitorContext The visitor context
     * @param elementAnnotationMetadata The view the method's mutations write through
     */
    ScalaMethodElement(
        ScalaClassElement declaringType,
        ClassElement owningType,
        ScalaMethodData methodData,
        ScalaVisitorContext visitorContext,
        ElementAnnotationMetadata elementAnnotationMetadata) {
        super(
            declaringType,
            methodData.name(),
            methodData.nativeType(),
            methodData.modifiers(),
            elementAnnotationMetadata,
            visitorContext.getScalaAnnotationMetadataBuilder()
        );
        this.declaringType = declaringType;
        this.owningType = owningType;
        this.visitorContext = visitorContext;
        this.methodData = methodData;
        this.presetAnnotationMetadata = null;
        this.methodAnnotationMetadata = null;
        this.parameters = methodData.parameters().stream()
            .map(parameter -> ScalaParameterElement.ofMethod(this, declaringType, parameter, visitorContext))
            .toArray(ParameterElement[]::new);
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        if (annotationMetadata == null) {
            if (this instanceof ConstructorElement) {
                annotationMetadata = getMethodAnnotationMetadata();
            } else if (presetAnnotationMetadata instanceof AnnotationMetadataHierarchy annotationMetadataHierarchy) {
                annotationMetadata = new AnnotationMetadataHierarchy(
                    annotationMetadataHierarchy.getRootMetadata(),
                    getMethodAnnotationMetadata()
                );
            } else if (presetAnnotationMetadata != null) {
                annotationMetadata = new MutatedMethodElementAnnotationMetadata(this, getMethodAnnotationMetadata());
            } else {
                annotationMetadata = new MethodElementAnnotationMetadata(this);
            }
        }
        return annotationMetadata;
    }

    @Override
    protected MutableAnnotationMetadataDelegate<?> getAnnotationMetadataToWrite() {
        return getMethodAnnotationMetadata();
    }

    @Override
    public MutableAnnotationMetadataDelegate<AnnotationMetadata> getMethodAnnotationMetadata() {
        if (methodAnnotationMetadata == null) {
            if (presetAnnotationMetadata instanceof AnnotationMetadataHierarchy annotationMetadataHierarchy) {
                methodAnnotationMetadata = mutableAnnotationMetadata(annotationMetadataHierarchy.getDeclaredMetadata());
            } else if (presetAnnotationMetadata != null) {
                methodAnnotationMetadata = mutableAnnotationMetadata(presetAnnotationMetadata);
            } else {
                methodAnnotationMetadata = getElementAnnotationMetadata();
            }
            addOptionalConfigurationDefault(methodAnnotationMetadata);
        }
        return methodAnnotationMetadata;
    }

    /**
     * Gives an {@code Option}-returning configuration accessor an empty {@code @Bindable}
     * default, so that an absent property arrives as {@code None}.
     *
     * <p>The same core limitation {@code ScalaConstructorElement} works around, reached by the
     * other path. {@code @ConfigurationProperties} on a trait has nothing to bind into, so each
     * accessor becomes introduction advice that reads its own property, and
     * {@code ConfigurationIntroductionAdvice} decides optionality with
     * {@code ReturnType.isOptional()} -- which is {@code type == java.util.Optional}. A
     * {@code scala.Option} return therefore read as required, and an absent property threw
     * {@code PropertyNotFoundException} rather than yielding {@code None}. A {@code @Bindable}
     * default is the one branch of that resolution which avoids the throw, and the converter
     * maps the empty marker to {@code None}.</p>
     *
     * <p>Applied when the metadata is first built rather than in {@code annotate}, because core
     * annotates a configuration accessor through {@code getMethodAnnotationMetadata()} directly
     * and never passes through {@code Element.annotate}. An accessor that declares its own
     * default keeps it.</p>
     */
    private void addOptionalConfigurationDefault(MutableAnnotationMetadataDelegate<AnnotationMetadata> metadata) {
        if (!isAbstract()
            || !SCALA_OPTION.equals(getReturnType().getName())
            || !declaringType.hasStereotype(ConfigurationReader.class)
            || metadata.getAnnotationMetadata().stringValue(Bindable.class, "defaultValue").isPresent()) {
            return;
        }
        metadata.annotate(AnnotationValue.builder(Bindable.class).member("defaultValue", "").build());
    }

    private ElementAnnotationMetadata mutableAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        return visitorContext.getElementAnnotationMetadataFactory().buildMutable(annotationMetadata);
    }

    @Override
    public ClassElement getReturnType() {
        if (returnType == null) {
            returnType = visitorContext.declaredType(declaringType, owningType, methodData.nativeType(), methodData.returnType(), methodData.returnType());
        }
        return returnType;
    }

    /**
     * The return type with the declaring type's variables bound as they were where the method
     * was reached; {@link #getReturnType()} stays the declared type, the JVM signature.
     */
    @Override
    public ClassElement getGenericReturnType() {
        if (methodData.genericReturnType() == null) {
            return getReturnType();
        }
        if (genericReturnType == null) {
            genericReturnType = visitorContext.declaredType(declaringType, owningType, methodData.nativeType(), methodData.returnType(), methodData.resolvedReturnType());
        }
        return genericReturnType;
    }

    @Override
    public List<? extends GenericPlaceholderElement> getDeclaredTypeVariables() {
        return methodData.typeParameters().stream()
            .map(typeParameter -> new ScalaGenericPlaceholderElement(typeParameter, visitorContext, this))
            .map(GenericPlaceholderElement.class::cast)
            .toList();
    }

    @Override
    public Map<String, ClassElement> getDeclaredTypeArguments() {
        return getDeclaredTypeVariables().stream()
            .collect(Collectors.toMap(
                GenericPlaceholderElement::getVariableName,
                Function.identity(),
                (left, right) -> left,
                java.util.LinkedHashMap::new
            ));
    }

    @Override
    public ClassElement[] getThrownTypes() {
        return methodData.thrownTypes().stream()
            .map(visitorContext.getElementFactory()::newClassElement)
            .toArray(ClassElement[]::new);
    }

    @Override
    public ParameterElement[] getParameters() {
        return parameters;
    }

    protected final void replaceParameters(ParameterElement[] parameters) {
        this.parameters = parameters;
    }

    @Override
    public MethodElement withParameters(ParameterElement... newParameters) {
        ScalaMethodElement methodElement = new ScalaMethodElement(declaringType, owningType, methodData, visitorContext, getAnnotationMetadata());
        methodElement.replaceParameters(newParameters);
        return methodElement;
    }

    /**
     * This method as an accessor of a bean property of the given type, through which a
     * mutation made on the property belongs to that type; an element given metadata of its own
     * is already what it stands for and is answered as is.
     *
     * @param owningType The type whose property the method is an accessor of
     * @return The method as a property component
     */
    MethodElement asPropertyComponentOf(ScalaClassElement owningType) {
        return presetAnnotationMetadata != null ? this : owningType.propertyAccessorElement(declaringType, methodData);
    }

    @Override
    public MethodElement withNewOwningType(ClassElement owningType) {
        // Another owner has metadata of its own for the method, one for all the copies made for
        // that owner: Micronaut Data records the query it derived by annotating whichever copy
        // the visitor was handed, and the definition writer reads a later one. A read-only view
        // of an owner keeps its own copy, and a method read through one stays read-only. The
        // parameters are new as well: each names the method it belongs to, and they share their
        // annotations with those of this method.
        if (presetAnnotationMetadata == null
            && owningType instanceof ScalaClassElement newOwner
            && (newOwner.isIsolated() || !newOwner.getName().equals(this.owningType.getName()))
            && !(this.owningType instanceof ScalaClassElement currentOwner && currentOwner.isIsolated())) {
            return newOwner.inheritedMethodElement(declaringType, methodData);
        }
        // The copy shares this method's own mutable metadata rather than a snapshot of it, for
        // the same reason. Sharing the delegate is also what keeps the class's annotations out
        // of the method's own surface -- the composed view is built afresh on the copy, from its
        // declaring type and the shared method metadata.
        getMethodAnnotationMetadata();
        ScalaMethodElement methodElement = new ScalaMethodElement(
            declaringType, owningType, methodData, visitorContext, presetAnnotationMetadata, methodAnnotationMetadata);
        ParameterElement[] moved = new ParameterElement[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            moved[i] = parameters[i] instanceof ScalaParameterElement parameter ? parameter.ofCopy(methodElement) : parameters[i];
        }
        methodElement.replaceParameters(moved);
        return methodElement;
    }

    @Override
    public MethodElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        return new ScalaMethodElement(declaringType, owningType, methodData, visitorContext, annotationMetadata);
    }

    @Override
    public BeanElementBuilder addAssociatedBean(ClassElement type) {
        return new ScalaBeanDefinitionBuilder(
            this,
            type,
            visitorContext.getElementAnnotationMetadataFactory(),
            visitorContext
        );
    }

    @Override
    public boolean isDefault() {
        return !methodData.constructor() && declaringType.isInterface() && !isAbstract();
    }

    /**
     * The class this method was reached through.
     *
     * <p>This used to answer {@code declaringType} for a default method, which is every
     * concrete trait method, so {@code withNewOwningType} was a no-op for exactly the case it
     * exists for. Class-level AOP advice reaches a method through the owning type's metadata,
     * so a method inherited from a trait and not overridden was never advised: the bean was
     * proxied, the proxy declared the method, and the interceptor chain for it was empty --
     * {@code @Transactional} or {@code @Cacheable} on such a method did nothing, silently.</p>
     */
    @Override
    public ClassElement getOwningType() {
        return owningType;
    }

    @Override
    public boolean overrides(MethodElement overridden) {
        // `BeanDefinitionCreatorFactory` uses this to merge annotation metadata from the
        // overridden parent method, to avoid emitting a second injection point, and to make
        // interception decisions. Answering false unconditionally made an `@Inject`,
        // `@PostConstruct` or `@Executable` method overridden in a subclass look like two
        // unrelated methods.
        if (overridden == this || isStatic() || overridden.isStatic()) {
            return false;
        }
        // A private method is never virtual, so it can only ever hide.
        if (isPrivate() || overridden.isPrivate()) {
            return false;
        }
        return (overridesSignatureOf(overridden) || overridesGenericSignatureOf(overridden)) && declaringTypeIsBelow(overridden);
    }

    @Override
    public boolean hides(MethodElement hiddenMethod) {
        // Hiding is the static counterpart of overriding: same signature, but resolved on
        // the declared type rather than the runtime one.
        if (hiddenMethod == this || !isStatic() || !hiddenMethod.isStatic()) {
            return false;
        }
        if (isPrivate() || hiddenMethod.isPrivate()) {
            return false;
        }
        return overridesSignatureOf(hiddenMethod) && declaringTypeIsBelow(hiddenMethod);
    }

    /**
     * Whether the compiler resolved this method as an override of the other though the two differ
     * on the JVM: {@code findById(id: Long)} overrides the {@code findById(id: ID)} of a
     * {@code Repo[Book, Long]}, which takes an {@code Object}. Core generates the method forwarding
     * the second to the first. Comparing the types instead would also match an overload Scala keeps
     * apart, one taking a {@code Long} next to one taking a {@code java.lang.Long}.
     *
     * <p>Not for a method a trait implements. Core leaves out what such a method overrides, and
     * scalac writes the forwarding method into classes only, so a bean introduced for the trait
     * would have no implementation of the other.</p>
     */
    private boolean overridesGenericSignatureOf(MethodElement other) {
        return !isDefault() && overridesDeclaration(other);
    }

    private boolean overridesDeclaration(MethodElement other) {
        return methodData.overriddenMethods().stream().anyMatch(overridden -> declaredAs(overridden, other));
    }

    /**
     * The declarations this method overrides as a member of its owning type, least specific
     * first, each with the type arguments that type binds. For an inherited method these include
     * the methods it implements of the traits its declaring type knows nothing of.
     */
    @Override
    public Collection<MethodElement> getOverriddenMethods() {
        if (methodData.constructor() || isStatic() || isPrivate() || !(owningType instanceof ScalaClassElement owner)) {
            return List.of();
        }
        boolean inherited = !declaringType.getName().equals(owningType.getName());
        if (!inherited && methodData.overriddenMethods().isEmpty()) {
            return List.of();
        }
        List<MethodElement> overriddenMethods = new ArrayList<>();
        List<ScalaMethodElement> candidates = ScalaHierarchyWalker.inheritedDeclarations(owner, getName(), visitorContext);
        for (ScalaMethodElement candidate : candidates) {
            if (candidate.isPrivate() || candidate.isStatic() || !isVisibleToOverride(candidate, candidates)) {
                continue;
            }
            // Unlike overrides(), this includes what a method of a trait overrides with other
            // types: nothing is generated from it
            if (declaringTypeIsBelow(candidate)
                ? overridesSignatureOf(candidate) || overridesDeclaration(candidate)
                : inherited && implementsUnrelated(candidate)) {
                overriddenMethods.add(candidate);
            }
        }
        return overriddenMethods;
    }

    /**
     * Whether a method can be overridden from the package of this one. A package-private method,
     * which only Java has since a {@code private[pkg]} member of Scala is public, can only be
     * overridden from another package through an override of its own package that widens it.
     */
    private boolean isVisibleToOverride(ScalaMethodElement candidate, List<ScalaMethodElement> candidates) {
        String packageName = candidate.getDeclaringType().getPackageName();
        return !candidate.isPackagePrivate()
            || packageName.equals(declaringType.getPackageName())
            || candidates.stream().anyMatch(widened -> !widened.isPackagePrivate()
                && widened.getDeclaringType().getPackageName().equals(packageName)
                && widened.overrides(candidate)
                && overrides(widened));
    }

    /**
     * Whether this method, as the owning type inherits it, implements a method of a type that is
     * neither above nor below the declaring type: {@code run} of {@code Parent} implements that
     * of {@code Contract} in {@code class Child extends Parent with Contract}.
     */
    private boolean implementsUnrelated(ScalaMethodElement candidate) {
        if (isAbstract() || !candidate.isAbstract() || candidate.getDeclaringType().isAssignable(declaringType)) {
            return false;
        }
        List<ScalaParameterData> parameterData = methodData.parameters();
        List<ScalaParameterData> otherParameters = candidate.methodData.parameters();
        List<ScalaTypeData> typeParameters = methodData.typeParameters();
        List<ScalaTypeData> otherTypeParameters = candidate.methodData.typeParameters();
        if (parameterData.size() != otherParameters.size() || typeParameters.size() != otherTypeParameters.size()) {
            return false;
        }
        for (int i = 0; i < typeParameters.size(); i++) {
            if (!areSameTypes(typeParameters.get(i).bounds(), otherTypeParameters.get(i).bounds(), candidate)) {
                return false;
            }
        }
        for (int i = 0; i < parameterData.size(); i++) {
            // As declared first: resolving the B of def bound[B <: T] leaves what the T is bound to
            if (!isSameTypeParameter(parameterData.get(i).type(), otherParameters.get(i).type(), candidate)
                && !isSameType(parameterData.get(i).resolvedType(), otherParameters.get(i).resolvedType(), candidate)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether two parameter types are the same to Scala. Its {@code Long} is a {@code long}, or a
     * {@code java.lang.Long} where a type variable is bound to it, but it is never the
     * {@code java.lang.Long} written as such: only the compiler's symbols tell these apart.
     */
    @SuppressWarnings("ReferenceEquality")
    private boolean isSameType(ScalaTypeData type, ScalaTypeData other, ScalaMethodElement otherMethod) {
        if (type.arrayDimensions() != other.arrayDimensions()
            || type.genericPlaceholder() != other.genericPlaceholder()
            || type.wildcard() != other.wildcard()) {
            return false;
        }
        // Both of these are named for their bound
        if (type.genericPlaceholder()) {
            int index = typeParameterIndex(type);
            return index == otherMethod.typeParameterIndex(other) && (index >= 0 || type.nativeType() == other.nativeType());
        }
        if (type.wildcard()) {
            return areSameTypes(type.upperBounds(), other.upperBounds(), otherMethod)
                && areSameTypes(type.lowerBounds(), other.lowerBounds(), otherMethod);
        }
        boolean sameClass = type.nativeType() != null && type.nativeType() == other.nativeType()
            || type.name().equals(other.name()) && ClassUtils.getPrimitiveType(type.name()).isEmpty()
                && !WRAPPER_TYPES.contains(type.name());
        // A List[String] is no List[Integer], though both compile to a List; a raw type has no arguments
        return sameClass && type.typeArguments().entrySet().stream().allMatch(argument -> {
            ScalaTypeData otherArgument = other.typeArguments().get(argument.getKey());
            return otherArgument == null || isSameType(argument.getValue(), otherArgument, otherMethod);
        });
    }

    private boolean areSameTypes(List<ScalaTypeData> types, List<ScalaTypeData> others, ScalaMethodElement otherMethod) {
        if (types.size() != others.size()) {
            return false;
        }
        for (int i = 0; i < types.size(); i++) {
            if (!isSameType(types.get(i), others.get(i), otherMethod)) {
                return false;
            }
        }
        return true;
    }

    private boolean isSameTypeParameter(ScalaTypeData type, ScalaTypeData other, ScalaMethodElement otherMethod) {
        int index = type.genericPlaceholder() ? typeParameterIndex(type) : -1;
        return index >= 0 && other.genericPlaceholder() && index == otherMethod.typeParameterIndex(other)
            && type.arrayDimensions() == other.arrayDimensions();
    }

    /**
     * The position of a type variable among those this method declares, or -1 for one of a class.
     */
    @SuppressWarnings("ReferenceEquality")
    private int typeParameterIndex(ScalaTypeData variable) {
        List<ScalaTypeData> typeParameters = methodData.typeParameters();
        for (int i = 0; i < typeParameters.size(); i++) {
            if (typeParameters.get(i).nativeType() == variable.nativeType()) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Whether a method is the declaration a model describes, going by what it compiles to.
     */
    private static boolean declaredAs(ScalaMethodData method, MethodElement other) {
        ParameterElement[] otherParameters = other.getParameters();
        List<ScalaParameterData> parameters = method.parameters();
        if (!method.name().equals(other.getName()) || parameters.size() != otherParameters.length) {
            return false;
        }
        for (int i = 0; i < otherParameters.length; i++) {
            ScalaTypeData type = parameters.get(i).type();
            ClassElement otherType = otherParameters[i].getType();
            if (type.arrayDimensions() != otherType.getArrayDimensions() || !type.name().equals(otherType.getName())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Name plus erased parameter signature. Erasure is the right comparison because that is
     * what decides overriding on the JVM, and it is what the generated bytecode will use.
     */
    private boolean overridesSignatureOf(MethodElement other) {
        if (!getName().equals(other.getName())) {
            return false;
        }
        ParameterElement[] parameters = getParameters();
        ParameterElement[] otherParameters = other.getParameters();
        if (parameters.length != otherParameters.length) {
            return false;
        }
        for (int i = 0; i < parameters.length; i++) {
            ClassElement type = parameters[i].getType();
            ClassElement otherType = otherParameters[i].getType();
            if (type.getArrayDimensions() != otherType.getArrayDimensions()
                || !type.getName().equals(otherType.getName())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Overriding is directional: this method must be declared on a subtype of the other's
     * declaring type, and not on the same type, or two unrelated classes that happen to
     * share a signature would be reported as overriding each other.
     */
    private boolean declaringTypeIsBelow(MethodElement other) {
        ClassElement otherDeclaringType = other.getDeclaringType();
        if (declaringType.getName().equals(otherDeclaringType.getName())) {
            return false;
        }
        return declaringType.isAssignable(otherDeclaringType);
    }

    @Override
    protected Object equalityKey() {
        return new MethodElementKey(
            declaringType,
            methodData.name(),
            methodData.constructor(),
            methodData.parameters().stream()
                .map(parameter -> typeKey(parameter.type()))
                .toList()
        );
    }

    private static TypeKey typeKey(ScalaTypeData typeData) {
        return new TypeKey(typeData.name(), typeData.arrayDimensions());
    }

    private record MethodElementKey(
        ClassElement declaringType,
        String name,
        boolean constructor,
        List<TypeKey> parameterTypes
    ) {
    }

    private record TypeKey(String name, int arrayDimensions) {
    }
}
