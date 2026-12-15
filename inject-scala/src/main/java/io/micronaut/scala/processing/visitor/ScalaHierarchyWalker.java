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
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.PropertyElementQuery;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Traverses type hierarchies across source and classpath Scala/Java classes for assignability and
 * inherited member resolution.
 */
final class ScalaHierarchyWalker {

    /**
     * Supertypes every Scala or Java class has, whose members the source path never produces
     * and which can carry no Micronaut metadata.
     */
    private static final Set<String> UNIVERSAL_SUPERTYPES = Set.of(
        Object.class.getName(),
        Enum.class.getName(),
        "java.io.Serializable",
        "scala.Any",
        "scala.AnyRef",
        "scala.Equals",
        "scala.Product",
        "scala.Serializable"
    );

    private ScalaHierarchyWalker() {
    }

    static boolean isNameAssignable(
        String name,
        @Nullable ScalaClassData classData,
        ScalaTypeData typeData,
        String targetType,
        ScalaVisitorContext visitorContext) {
        if (name.equals(targetType) || Object.class.getName().equals(targetType)) {
            return true;
        }
        // Whether one class is assignable to another is a fact about the two types for the
        // run, not about the element asking, and Micronaut asks it constantly -- for every
        // container check, every injection point, every bean type. Walking the hierarchy each
        // time was the single largest cost in the plugin once the model itself was cached.
        return visitorContext.assignable(name, targetType, () -> {
            if (classData != null) {
                return isAssignableTo(targetType, classData, Set.of(name), visitorContext);
            }
            return isTypeAssignable(targetType, typeData, Set.of(), visitorContext);
        });
    }

    private static boolean isAssignableTo(
        String type,
        ScalaClassData data,
        Set<String> visited,
        ScalaVisitorContext visitorContext) {
        if (data.superType() != null && isTypeAssignable(type, data.superType(), visited, visitorContext)) {
            return true;
        }
        for (ScalaTypeData interfaceType : data.interfaces()) {
            if (isTypeAssignable(type, interfaceType, visited, visitorContext)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTypeAssignable(
        String type,
        ScalaTypeData candidate,
        Set<String> visited,
        ScalaVisitorContext visitorContext) {
        if (type.equals(candidate.name()) || Object.class.getName().equals(type)) {
            return true;
        }
        if (!visited.contains(candidate.name())) {
            Set<String> nextVisited = new HashSet<>(visited);
            nextVisited.add(candidate.name());
            Optional<ScalaClassElement> sourceElement = visitorContext.sourceClassElement(candidate.name());
            if (sourceElement.isPresent() && sourceElement.get().classData() != null) {
                return isAssignableTo(type, sourceElement.get().classData(), nextVisited, visitorContext);
            }
            if (sourceElement.isPresent()) {
                return false;
            }
            if (candidate.superType() != null && isTypeAssignable(type, candidate.superType(), nextVisited, visitorContext)) {
                return true;
            }
            for (ScalaTypeData interfaceType : candidate.interfaces()) {
                if (isTypeAssignable(type, interfaceType, nextVisited, visitorContext)) {
                    return true;
                }
            }
        }
        return false;
    }

    static void collectInheritedProperties(
        ScalaClassElement owner,
        PropertyElementQuery propertyElementQuery,
        Map<String, PropertyElement> properties,
        Set<String> visited,
        ScalaVisitorContext visitorContext) {
        collectInheritedProperties(
            owner,
            propertyElement -> ScalaElementQueryMatcher.matches(propertyElementQuery, propertyElement),
            properties,
            visited,
            owner,
            Map.of(),
            visitorContext);
    }

    /**
     * Collects inherited properties while applying the type arguments bound along the hierarchy.
     *
     * @param owner The queried element that will own the inherited property views
     * @param filter Which inherited properties to collect
     * @param properties The properties collected so far, keyed by name
     * @param visited Guards against cycles in the type hierarchy
     * @param element The element whose supertypes are walked
     * @param substitutions The type arguments bound so far on the way down to {@code element}, so
     *     that a property {@code Base[T]} declares is reported as {@code String} through
     *     {@code Mid[T] extends Base[T]} and {@code Child extends Mid[String]}, not only when
     *     {@code Base} is the immediate parent
     * @param visitorContext The visitor context
     */
    static void collectInheritedProperties(
        ScalaClassElement owner,
        Predicate<PropertyElement> filter,
        Map<String, PropertyElement> properties,
        Set<String> visited,
        ScalaClassElement element,
        Map<String, ScalaTypeData> substitutions,
        ScalaVisitorContext visitorContext) {
        ScalaClassData data = element.data();
        if (data == null) {
            return;
        }
        List<ScalaTypeData> supertypes = new ArrayList<>();
        if (data.superType() != null) {
            supertypes.add(ScalaTypeSubstitutor.substitute(data.superType(), substitutions));
        }
        for (ScalaTypeData interfaceType : data.interfaces()) {
            supertypes.add(ScalaTypeSubstitutor.substitute(interfaceType, substitutions));
        }
        for (ScalaTypeData supertype : supertypes) {
            if (supertype == null || !visited.add(supertype.name())) {
                continue;
            }
            Optional<ScalaClassElement> supertypeElement = visitorContext.sourceClassElement(supertype.name())
                .or(() -> classpathElement(supertype.name(), visitorContext)
                    .filter(ScalaClassElement.class::isInstance)
                    .map(ScalaClassElement.class::cast));
            if (supertypeElement.isEmpty()) {
                continue;
            }
            ScalaClassElement inherited = supertypeElement.get();
            ScalaClassData inheritedData = inherited.classData();
            if (inheritedData == null) {
                continue;
            }
            Map<String, ScalaTypeData> inheritedSubstitutions = supertype.typeArguments();
            inheritedData.properties().stream()
                .map(property -> owner.inheritedPropertyElement(inherited, ScalaTypeSubstitutor.substitute(property, inheritedSubstitutions)))
                .filter(filter)
                .forEach(propertyElement -> properties.putIfAbsent(propertyElement.getName(), propertyElement));
            collectInheritedProperties(owner, filter, properties, visited, inherited, inheritedSubstitutions, visitorContext);
        }
    }

    static void collectInheritedConstructors(
        @Nullable ScalaTypeData type,
        List<Element> elements,
        Set<String> visited,
        ScalaVisitorContext visitorContext) {
        if (type == null || !visited.add(type.name())) {
            return;
        }
        Optional<ScalaClassElement> sourceElement = visitorContext.sourceClassElement(type.name());
        if (sourceElement.isEmpty()) {
            classpathElement(type.name(), visitorContext).ifPresent(classpathElement ->
                elements.addAll(classpathElement.getEnclosedElements(ElementQuery.CONSTRUCTORS)));
            return;
        }
        ScalaClassElement inheritedElement = sourceElement.get();
        ScalaClassData inheritedData = inheritedElement.classData();
        if (inheritedData == null) {
            return;
        }
        inheritedData.constructors().forEach(constructor -> elements.add(inheritedElement.constructorElement(constructor)));
        collectInheritedConstructors(inheritedData.superType(), elements, visited, visitorContext);
    }

    static void collectInheritedMethods(
        ScalaClassElement owner,
        List<ScalaTypeData> roots,
        Set<MethodSignature> signatures,
        List<Element> elements,
        ScalaVisitorContext visitorContext) {
        // Level order, not depth first. A signature is recorded the first time the walk meets
        // it, so the order decides which declaration of an overridden method is reported. Depth
        // first descends one parent to the top before looking at the next, so in
        // `C extends P1, P2` where P2 narrows a method P1 inherits, it reached the base
        // declaration through P1 before ever reaching P2's override, and reported the widened
        // return type. Walking by distance instead meets every direct parent before any
        // grandparent, and an override always sits nearer the queried class than what it
        // overrides.
        ArrayDeque<ScalaTypeData> queue = new ArrayDeque<>(roots);
        Set<String> visited = new HashSet<>();
        while (!queue.isEmpty()) {
            ScalaTypeData type = queue.poll();
            if (type == null || !visited.add(type.name())) {
                continue;
            }
            Optional<ScalaClassElement> sourceElement = visitorContext.sourceClassElement(type.name());
            if (sourceElement.isEmpty()) {
                collectClasspathMethods(owner, type, signatures, elements, visitorContext);
                continue;
            }
            ScalaClassElement inheritedElement = sourceElement.get();
            ScalaClassData inheritedData = inheritedElement.classData();
            if (inheritedData == null) {
                continue;
            }
            Map<String, ScalaTypeData> substitutions = type.typeArguments();
            inheritedData.methods().forEach(method ->
                owner.addMethodElement(ScalaTypeSubstitutor.substitute(method, substitutions), inheritedElement, signatures, elements));
            ScalaTypeData superType = ScalaTypeSubstitutor.substitute(inheritedData.superType(), substitutions);
            if (superType != null) {
                queue.add(superType);
            }
            inheritedData.interfaces().forEach(interfaceType -> {
                ScalaTypeData substituted = ScalaTypeSubstitutor.substitute(interfaceType, substitutions);
                if (substituted != null) {
                    queue.add(substituted);
                }
            });
        }
    }

    /**
     * Inherited methods of a classpath supertype, with the supertype's type variables bound.
     *
     * <p>A supertype read from the classpath used to contribute nothing at all, so a class
     * extending a Java or already-compiled Scala base inherited none of its injectable
     * members -- no inherited {@code @Inject} method, no inherited bean property. The
     * classpath element walks its own hierarchy, so this does not recurse further. Universal
     * supertypes are skipped because the source path never produces their members and neither can
     * carry Micronaut metadata.</p>
     *
     * <p>Only the name used to be passed, so the element was built from the declaration alone and
     * every inherited signature came back at its erasure: a repository extending
     * {@code CrudRepository[Book, java.lang.Long]} reported {@code findAll} as
     * {@code List<Object>}. The source-supertype walk beside this one already substitutes; this
     * is the same step for a supertype compiled earlier, which is the common case, since the
     * interfaces worth inheriting from are the ones a library published.</p>
     *
     * @param owner The queried class element
     * @param type The supertype reference, carrying whatever it was parameterized with
     * @param signatures The signatures already collected
     * @param elements The collected elements
     * @param visitorContext The visitor context
     */
    static void collectClasspathMethods(
        ScalaClassElement owner,
        ScalaTypeData type,
        Set<MethodSignature> signatures,
        List<Element> elements,
        ScalaVisitorContext visitorContext) {
        classpathElement(type.name(), visitorContext)
            .map(element -> bindTypeArguments(element, type, visitorContext))
            .ifPresent(classpathElement -> {
                for (MethodElement method : classpathElement.getEnclosedElements(ElementQuery.ALL_METHODS)) {
                    if (universalSupertype(method.getDeclaringType().getName())) {
                        continue;
                    }
                    if (signatures.add(signature(method))) {
                        elements.add(owned(owner, method));
                    }
                }
            });
    }

    /**
     * Fields of a classpath supertype, with the reference's type arguments bound as they are
     * for its methods: an inherited {@code @Inject var item: T} through {@code Holder[String]}
     * is an injection point for a {@code String}, not for a {@code T}.
     *
     * @param type The supertype reference
     * @param fieldNames Field names collected so far (for shadowing)
     * @param elements The collected elements
     * @param visitorContext The visitor context
     */
    static void collectClasspathFields(
        ScalaTypeData type,
        Set<String> fieldNames,
        List<Element> elements,
        ScalaVisitorContext visitorContext) {
        classpathElement(type.name(), visitorContext)
            .map(element -> bindTypeArguments(element, type, visitorContext))
            .ifPresent(classpathElement -> {
                for (FieldElement field : classpathElement.getEnclosedElements(ElementQuery.ALL_FIELDS)) {
                    if (universalSupertype(field.getDeclaringType().getName())) {
                        continue;
                    }
                    if (fieldNames.add(field.getName())) {
                        elements.add(field);
                    }
                }
            });
    }

    static <T extends Element> void collectInheritedFields(
        ScalaClassElement owner,
        @Nullable ScalaTypeData type,
        ElementQuery.Result<T> result,
        Set<String> fieldNames,
        List<Element> elements,
        Set<String> visited,
        ScalaVisitorContext visitorContext) {
        if (type == null || !visited.add(type.name())) {
            return;
        }
        Optional<ScalaClassElement> sourceElement = visitorContext.sourceClassElement(type.name());
        if (sourceElement.isEmpty()) {
            collectClasspathFields(type, fieldNames, elements, visitorContext);
            return;
        }
        ScalaClassElement inheritedElement = sourceElement.get();
        ScalaClassData inheritedData = inheritedElement.classData();
        if (inheritedData == null) {
            return;
        }
        Map<String, ScalaTypeData> substitutions = type.typeArguments();
        owner.addDeclaredFieldElements(inheritedElement, ScalaTypeSubstitutor.substitute(inheritedData, substitutions), result, fieldNames, elements);
        collectInheritedFields(owner, ScalaTypeSubstitutor.substitute(inheritedData.superType(), substitutions), result, fieldNames, elements, visited, visitorContext);
        inheritedData.interfaces().forEach(interfaceType ->
            collectInheritedFields(owner, ScalaTypeSubstitutor.substitute(interfaceType, substitutions), result, fieldNames, elements, visited, visitorContext));
    }

    /**
     * Applies a supertype reference's arguments to the element resolved for its declaration.
     *
     * @param element The declaration element
     * @param type The reference, whose arguments are keyed by the declared parameter names
     * @param visitorContext The visitor context
     * @return The element with its type variables bound, or unchanged when the reference is raw
     */
    static ClassElement bindTypeArguments(
        ClassElement element,
        ScalaTypeData type,
        ScalaVisitorContext visitorContext) {
        Map<String, ScalaTypeData> arguments = type.typeArguments();
        if (arguments.isEmpty()) {
            return element;
        }
        Map<String, ClassElement> resolved = new LinkedHashMap<>(arguments.size());
        arguments.forEach((name, argument) ->
            resolved.put(name, visitorContext.getElementFactory().newClassElement(argument)));
        return element.withTypeArguments(resolved);
    }

    static Optional<ClassElement> classpathElement(String name, ScalaVisitorContext visitorContext) {
        if (universalSupertype(name)) {
            return Optional.empty();
        }
        return visitorContext.getClassElement(name);
    }

    static MethodSignature signature(ScalaMethodData method) {
        return new MethodSignature(
            method.name(),
            method.parameters().stream()
                .map(parameter -> new TypeSignature(parameter.resolvedType().name(), parameter.resolvedType().arrayDimensions()))
                .toList()
        );
    }

    private static boolean universalSupertype(String name) {
        return UNIVERSAL_SUPERTYPES.contains(name);
    }

    private static MethodSignature signature(MethodElement method) {
        return new MethodSignature(
            method.getName(),
            Arrays.stream(method.getParameters())
                .map(parameter -> new TypeSignature(
                    parameter.getGenericType().getName(),
                    parameter.getGenericType().getArrayDimensions()))
                .toList()
        );
    }

    private static MethodElement owned(ScalaClassElement owner, MethodElement method) {
        return method.getOwningType().getName().equals(owner.getName()) ? method : method.withNewOwningType(owner);
    }

    record MethodSignature(String name, List<TypeSignature> parameterTypes) {
    }

    record TypeSignature(String name, int arrayDimensions) {
    }
}
