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

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Applies type-variable substitutions across reduced Scala compiler model records.
 *
 * <p>A type's model carries its supertypes, their arguments and the bounds of its variables, and
 * the models of a library's types share those parts: every collection type of the Scala library
 * reaches {@code IterableOps[A, CC, C]} many times over. Each substitution therefore remembers
 * what it made of a part it has seen, by identity, and answers it again rather than walking it
 * again. Without that the walk followed every path through the shared parts, which is exponential
 * in their depth, and a class extending {@code AbstractIterable[String]} took minutes and
 * gigabytes to compile.</p>
 */
final class ScalaTypeSubstitutor {

    private ScalaTypeSubstitutor() {
    }

    /**
     * Resolves a supertype's declared property against that supertype's type arguments, so a
     * property declared as {@code T} on a generic parent is reported with the argument the subclass
     * supplies. As for any method, that is in the generic types of its accessors, whose declared
     * types stay what the JVM has.
     *
     * @param property The inherited property
     * @param substitutions The supertype's type arguments
     * @return The resolved property
     */
    static ScalaPropertyData substitute(ScalaPropertyData property, Map<String, ScalaTypeData> substitutions) {
        return substitute(property, substitutions, new Memo());
    }

    private static ScalaPropertyData substitute(ScalaPropertyData property, Map<String, ScalaTypeData> substitutions, Memo memo) {
        ScalaTypeData resolvedType = substitute(property.type(), substitutions, memo);
        if (substitutions.isEmpty() || resolvedType == null || resolvedType.equals(property.type())) {
            return property;
        }
        return new ScalaPropertyData(
            property.name(),
            resolvedType,
            property.readMethod() == null ? null : substitute(property.readMethod(), substitutions, memo),
            property.writeMethod() == null ? null : substitute(property.writeMethod(), substitutions, memo),
            property.field(),
            property.annotations(),
            property.modifiers(),
            property.nativeType()
        );
    }

    /**
     * A method with a parameterisation applied.
     *
     * <p>The declared types stay what they are, and the bindings go into the generic types.
     * {@code getType()} is the JVM signature -- what a proxy or adapter that overrides the
     * method has to declare -- and {@code getGenericType()} is what the caller means by it.
     * Substituting the declared type made an {@code @Adapter} for
     * {@code ApplicationEventListener[StartupEvent]} implement
     * {@code onApplicationEvent(StartupEvent)} and leave the interface's own
     * {@code onApplicationEvent(Object)} abstract.</p>
     *
     * @param method The method model
     * @param substitutions The type-variable bindings
     * @return The method model with bindings applied
     */
    static ScalaMethodData substitute(ScalaMethodData method, Map<String, ScalaTypeData> substitutions) {
        return substitute(method, substitutions, new Memo());
    }

    private static ScalaMethodData substitute(ScalaMethodData method, Map<String, ScalaTypeData> classSubstitutions, Memo memo) {
        if (classSubstitutions.isEmpty()) {
            return method;
        }
        Map<String, ScalaTypeData> substitutions = withoutTypeParametersOf(method, classSubstitutions);
        if (substitutions.isEmpty()) {
            return method;
        }
        return new ScalaMethodData(
            method.name(),
            method.returnType(),
            method.parameters().stream()
                .map(parameter -> substitute(parameter, substitutions, memo))
                .toList(),
            method.typeParameters().stream()
                .map(typeParameter -> substituteBounds(typeParameter, substitutions, memo))
                .toList(),
            method.thrownTypes().stream()
                .map(thrownType -> substitute(thrownType, substitutions, memo))
                .toList(),
            method.annotations(),
            method.modifiers(),
            method.constructor(),
            method.nativeType(),
            method.overriddenMethods(),
            substitute(method.resolvedReturnType(), substitutions, memo)
        );
    }

    /**
     * The bindings a method sees: the {@code T} of {@code def echo[T](value: T): T} is its own,
     * whatever the {@code T} of the type declaring it is bound to.
     */
    private static Map<String, ScalaTypeData> withoutTypeParametersOf(ScalaMethodData method, Map<String, ScalaTypeData> substitutions) {
        if (method.typeParameters().stream().noneMatch(typeParameter -> substitutions.containsKey(typeParameter.variableName()))) {
            return substitutions;
        }
        Map<String, ScalaTypeData> visible = new LinkedHashMap<>(substitutions);
        method.typeParameters().forEach(typeParameter -> visible.remove(typeParameter.variableName()));
        return visible;
    }

    /**
     * A method's own type variable with the parameterisation applied to its bounds only. The
     * variable stays a variable -- it is what the method declares -- but {@code S <: E} is bounded
     * by {@code String} once {@code E} is, and is named for it, as the erasure the JVM sees.
     *
     * @param typeParameter The method type-parameter model
     * @param substitutions The enclosing type-variable bindings
     * @return The type-parameter model with substituted bounds
     */
    static ScalaTypeData substituteBounds(ScalaTypeData typeParameter, Map<String, ScalaTypeData> substitutions) {
        return substituteBounds(typeParameter, substitutions, new Memo());
    }

    private static ScalaTypeData substituteBounds(ScalaTypeData typeParameter, Map<String, ScalaTypeData> substitutions, Memo memo) {
        if (!typeParameter.genericPlaceholder() || substitutions.isEmpty()) {
            return typeParameter;
        }
        List<ScalaTypeData> bounds = substitute(typeParameter.bounds(), substitutions, memo);
        if (bounds.equals(typeParameter.bounds())) {
            return typeParameter;
        }
        ScalaTypeData primary = bounds.isEmpty() ? typeParameter : bounds.get(0);
        return new ScalaTypeData(
            primary.name(),
            typeParameter.primitive(),
            typeParameter.arrayDimensions(),
            primary.interfaceType(),
            primary.typeArguments(),
            primary.superType(),
            primary.interfaces(),
            typeParameter.annotations(),
            typeParameter.annotatedTypeUse(),
            typeParameter.nativeType(),
            true,
            typeParameter.variableName(),
            bounds,
            typeParameter.wildcard(),
            typeParameter.upperBounds(),
            typeParameter.lowerBounds(),
            typeParameter.boundAnnotations(),
            typeParameter.componentType()
        );
    }

    static ScalaParameterData substitute(ScalaParameterData parameter, Map<String, ScalaTypeData> substitutions) {
        return substitute(parameter, substitutions, new Memo());
    }

    private static ScalaParameterData substitute(ScalaParameterData parameter, Map<String, ScalaTypeData> substitutions, Memo memo) {
        return new ScalaParameterData(
            parameter.name(),
            parameter.type(),
            parameter.annotations(),
            parameter.defaultAccessor(),
            parameter.defaultAccessorStatic(),
            parameter.nativeType(),
            parameter.overriddenParameters(),
            substitute(parameter.resolvedType(), substitutions, memo)
        );
    }

    /**
     * A copy of a class's data with its type variables resolved against a parameterisation,
     * so an inherited {@code @Inject} field of type {@code T} reports the concrete type at the
     * injection point, and a method inherited from {@code Repo[E, ID]} through
     * {@code Repo[Book, Long]} returns {@code Book}.
     *
     * @param data The class model
     * @param substitutions The type-variable bindings
     * @return The class model with bindings applied
     */
    static ScalaClassData substitute(ScalaClassData data, Map<String, ScalaTypeData> substitutions) {
        if (substitutions.isEmpty()) {
            return data;
        }
        Memo memo = new Memo();
        return new ScalaClassData(
            data.name(),
            data.annotations(),
            data.modifiers(),
            data.annotationType(),
            data.interfaceType(),
            data.enumType(),
            data.typeParameters(),
            substitute(data.superType(), substitutions, memo),
            substitute(data.interfaces(), substitutions, memo),
            data.constructors().stream().map(constructor -> substitute(constructor, substitutions, memo)).toList(),
            data.methods().stream().map(method -> substitute(method, substitutions, memo)).toList(),
            data.fields().stream().map(field -> substitute(field, substitutions, memo)).toList(),
            data.properties().stream().map(property -> substitute(property, substitutions, memo)).toList(),
            data.enclosingTypeName(),
            data.nativeType(),
            data.nestedTypeNames(),
            data.permittedTypeNames(),
            data.permittedObjects(),
            data.javaType()
        );
    }

    static ScalaFieldData substitute(ScalaFieldData field, Map<String, ScalaTypeData> substitutions) {
        return substitute(field, substitutions, new Memo());
    }

    private static ScalaFieldData substitute(ScalaFieldData field, Map<String, ScalaTypeData> substitutions, Memo memo) {
        return new ScalaFieldData(
            field.name(),
            field.type(),
            field.annotations(),
            field.modifiers(),
            field.enumConstant(),
            field.constantValue(),
            field.nativeType(),
            substitute(field.resolvedType(), substitutions, memo)
        );
    }

    static @Nullable ScalaTypeData substitute(@Nullable ScalaTypeData type, Map<String, ScalaTypeData> substitutions) {
        return substitute(type, substitutions, new Memo());
    }

    private static @Nullable ScalaTypeData substitute(@Nullable ScalaTypeData type, Map<String, ScalaTypeData> substitutions, Memo memo) {
        if (type == null || substitutions.isEmpty()) {
            return type;
        }
        ScalaTypeData known = memo.get(type);
        if (known != null) {
            return known;
        }
        ScalaTypeData substituted = substituteUncached(type, substitutions, memo);
        memo.put(type, substituted);
        return substituted;
    }

    private static ScalaTypeData substituteUncached(ScalaTypeData type, Map<String, ScalaTypeData> substitutions, Memo memo) {
        if (type.componentType() != null) {
            // An array is what its elements are, and has annotations of its own
            ScalaTypeData component = substitute(type.componentType(), substitutions, memo);
            return component == null || component.equals(type.componentType()) ? type
                : ScalaTypeData.arrayOf(component, type.annotations(), type.annotatedTypeUse());
        }
        if (type.genericPlaceholder() && type.variableName() != null) {
            ScalaTypeData replacement = substitutions.get(type.variableName());
            if (replacement != null) {
                return asUsed(replacement, type);
            }
            // A variable bound by another -- `<S extends E> S save(S)` -- is not itself in the
            // substitutions, but once E is Book there is nothing S can be but a Book. Only when
            // following the bound reaches something that was actually bound: a variable of a type
            // used raw is genuinely unbound, and collapsing it to its bound would rewrite the
            // signature an adapter is generated against.
            if (!type.bounds().isEmpty()) {
                ScalaTypeData bound = type.bounds().get(0);
                ScalaTypeData resolved = substitute(bound, substitutions, memo);
                if (resolved != null && !resolved.equals(bound)) {
                    return asUsed(resolved, type);
                }
            }
        }
        if (type.wildcard() && !type.upperBounds().isEmpty()) {
            // `? extends E` is an E once E is known. The bound is what every caller reads --
            // what the collection holds -- so the resolved bound stands in for the wildcard.
            ScalaTypeData bound = type.upperBounds().get(0);
            ScalaTypeData resolved = substitute(bound, substitutions, memo);
            if (resolved != null && !resolved.equals(bound)) {
                return resolved;
            }
        }
        Map<String, ScalaTypeData> typeArguments = substitute(type.typeArguments(), substitutions, memo);
        ScalaTypeData superType = substitute(type.superType(), substitutions, memo);
        List<ScalaTypeData> interfaces = substitute(type.interfaces(), substitutions, memo);
        List<ScalaTypeData> bounds = substitute(type.bounds(), substitutions, memo);
        List<ScalaTypeData> upperBounds = substitute(type.upperBounds(), substitutions, memo);
        List<ScalaTypeData> lowerBounds = substitute(type.lowerBounds(), substitutions, memo);
        if (typeArguments.equals(type.typeArguments())
            && Objects.equals(superType, type.superType())
            && interfaces.equals(type.interfaces())
            && bounds.equals(type.bounds())
            && upperBounds.equals(type.upperBounds())
            && lowerBounds.equals(type.lowerBounds())) {
            return type;
        }
        return new ScalaTypeData(
            type.name(),
            type.primitive(),
            type.arrayDimensions(),
            type.interfaceType(),
            typeArguments,
            superType,
            interfaces,
            type.annotations(),
            type.annotatedTypeUse(),
            type.nativeType(),
            type.genericPlaceholder(),
            type.variableName(),
            bounds,
            type.wildcard(),
            upperBounds,
            lowerBounds,
            type.boundAnnotations(),
            type.componentType()
        );
    }

    private static Map<String, ScalaTypeData> substitute(Map<String, ScalaTypeData> types, Map<String, ScalaTypeData> substitutions, Memo memo) {
        if (types.isEmpty()) {
            return types;
        }
        Map<String, ScalaTypeData> substituted = new LinkedHashMap<>(types.size());
        boolean changed = false;
        for (Map.Entry<String, ScalaTypeData> entry : types.entrySet()) {
            ScalaTypeData original = entry.getValue();
            ScalaTypeData replacement = substitute(original, substitutions, memo);
            substituted.put(entry.getKey(), replacement);
            changed |= !Objects.equals(replacement, original);
        }
        return changed ? substituted : types;
    }

    static List<ScalaTypeData> substitute(List<ScalaTypeData> types, Map<String, ScalaTypeData> substitutions) {
        return substitute(types, substitutions, new Memo());
    }

    private static List<ScalaTypeData> substitute(List<ScalaTypeData> types, Map<String, ScalaTypeData> substitutions, Memo memo) {
        if (types.isEmpty()) {
            return types;
        }
        List<ScalaTypeData> substituted = new ArrayList<>(types.size());
        boolean changed = false;
        for (ScalaTypeData type : types) {
            ScalaTypeData replacement = substitute(type, substitutions, memo);
            substituted.add(replacement);
            changed |= !Objects.equals(replacement, type);
        }
        return changed ? substituted : types;
    }

    /**
     * A type variable's replacement, as the variable was used: {@code T} where {@code T} is
     * {@code Array[String]} is {@code String[]}, and {@code Array[T]} is {@code String[][]}.
     * The dimensions add up, as they do for javac's {@code Box<String[]>}. Taking the use
     * site's dimensions alone stripped the array from {@code T} and lost one from
     * {@code Array[T]}.
     */
    private static ScalaTypeData withAddedArrayDimensions(ScalaTypeData replacement, int useSiteDimensions) {
        return useSiteDimensions == 0
            ? replacement
            : replacement.withArrayDimensions(replacement.arrayDimensions() + useSiteDimensions);
    }

    /**
     * A type variable's replacement with what is written on the use of the variable: its array
     * dimensions, and its annotations. {@code List[T @NotNull]} is a
     * {@code List[String @NotNull]} once {@code T} is {@code String}. When both have the same
     * annotation, a repeatable one is there twice, and of another that of the use counts.
     */
    private static ScalaTypeData asUsed(ScalaTypeData replacement, ScalaTypeData use) {
        ScalaTypeData type = withAddedArrayDimensions(replacement, use.arrayDimensions());
        if (!use.annotatedTypeUse() || use.annotations().isEmpty()) {
            return type;
        }
        List<ScalaAnnotationData> annotations = new ArrayList<>();
        type.annotations().stream()
            .filter(annotation -> isRepeatable(annotation)
                || use.annotations().stream().noneMatch(written -> written.name().equals(annotation.name())))
            .forEach(annotations::add);
        annotations.addAll(use.annotations());
        return new ScalaTypeData(
            type.name(),
            type.primitive(),
            type.arrayDimensions(),
            type.interfaceType(),
            type.typeArguments(),
            type.superType(),
            type.interfaces(),
            annotations,
            true,
            type.nativeType(),
            type.genericPlaceholder(),
            type.variableName(),
            type.bounds(),
            type.wildcard(),
            type.upperBounds(),
            type.lowerBounds(),
            type.annotations(),
            type.componentType()
        );
    }

    private static boolean isRepeatable(ScalaAnnotationData annotation) {
        ScalaAnnotationTypeData annotationType = annotation.annotationType();
        return annotationType != null && annotationType.repeatableContainerName() != null;
    }

    /**
     * What one substitution made of each type part it has seen, keyed by identity.
     */
    private static final class Memo {
        private final IdentityHashMap<ScalaTypeData, ScalaTypeData> substituted = new IdentityHashMap<>();

        @Nullable ScalaTypeData get(ScalaTypeData type) {
            return substituted.get(type);
        }

        void put(ScalaTypeData type, ScalaTypeData result) {
            substituted.put(type, result);
        }
    }
}
