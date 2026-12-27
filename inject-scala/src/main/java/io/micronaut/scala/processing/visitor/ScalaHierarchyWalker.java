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
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.PropertyElementQuery;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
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

    /**
     * Those of {@link #UNIVERSAL_SUPERTYPES} whose methods are not reported as overridden, as
     * those of {@code Object} are not for Java. The others declare methods such as
     * {@code Equals.canEqual} which a class can implement.
     */
    private static final Set<String> ROOT_TYPES = Set.of(Object.class.getName(), "scala.Any", "scala.AnyRef");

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
                .forEach(propertyElement -> properties.merge(propertyElement.getName(), propertyElement,
                    (known, other) -> owner.isMemberInsteadOf(other, known) ? other : known));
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
        @Nullable Map<MethodSignature, Integer> signatures,
        List<Element> elements,
        ScalaVisitorContext visitorContext) {
        // Level order, not depth first. A signature is recorded the first time the walk meets
        // it, so the order decides which declaration of an overridden method is reported. Depth
        // first descends one parent to the top before looking at the next, so in
        // `C extends P1, P2` where P2 narrows a method P1 inherits, it reached the base
        // declaration through P1 before ever reaching P2's override, and reported the widened
        // return type. Distance alone is not enough either: in `C extends Base with P`, where P
        // extends Base, both are direct parents, so a type also waits for every other type of
        // the hierarchy which extends it. Between types that do not extend each other the
        // compiler decides, see addMethodElement.
        Map<String, InheritedType> types = inheritedTypes(owner, roots, UNIVERSAL_SUPERTYPES, visitorContext);
        ArrayDeque<InheritedType> queue = new ArrayDeque<>();
        release(roots, types, queue);
        while (!queue.isEmpty()) {
            InheritedType inherited = queue.poll();
            Map<String, ScalaTypeData> substitutions = inherited.type.typeArguments();
            ScalaClassElement declaringElement = inherited.element.parameterizedAs(inherited.type);
            // Without signatures to hide, a type reports its declarations whatever the others declare
            Map<MethodSignature, Integer> hidden = signatures == null ? new HashMap<>() : signatures;
            inherited.data.methods().forEach(method ->
                owner.addMethodElement(ScalaTypeSubstitutor.substitute(method, substitutions), declaringElement, hidden, elements));
            release(inherited.parents, types, queue);
        }
    }

    /**
     * The methods the supertypes of a class declare, by name. They include the accessors of a
     * {@code val} or {@code var}, which a class lists as a property only.
     *
     * @param owner The class the methods are read through, which is not searched itself
     * @param visitorContext The visitor context
     * @return The declarations as their types have them, without the type arguments of the class
     */
    static Map<String, List<InheritedMethod>> inheritedDeclarations(ScalaClassElement owner, ScalaVisitorContext visitorContext) {
        ScalaClassData data = owner.data();
        if (data == null) {
            return Map.of();
        }
        List<ScalaTypeData> roots = new ArrayList<>();
        if (data.superType() != null) {
            roots.add(data.superType());
        }
        roots.addAll(data.interfaces());
        Map<String, List<InheritedMethod>> declarations = new HashMap<>();
        for (InheritedType inherited : inheritedTypes(owner, roots, ROOT_TYPES, visitorContext).values()) {
            // By declaration: a pair of methods written as an accessor and its setter is among both
            Map<Object, ScalaMethodData> methods = new LinkedHashMap<>();
            inherited.data.methods().forEach(method -> methods.put(method.nativeType(), method));
            inherited.data.properties().forEach(property -> {
                if (property.readMethod() != null) {
                    methods.putIfAbsent(property.readMethod().nativeType(), property.readMethod());
                }
                if (property.writeMethod() != null) {
                    methods.putIfAbsent(property.writeMethod().nativeType(), property.writeMethod());
                }
            });
            ScalaClassElement declaringElement = inherited.element.parameterizedAs(inherited.type);
            for (ScalaMethodData method : methods.values()) {
                declarations.computeIfAbsent(method.name(), ignored -> new ArrayList<>())
                    .add(new InheritedMethod(declaringElement, method, inherited.type.typeArguments()));
            }
        }
        return declarations;
    }

    /**
     * The types of a hierarchy by name, each with the number of times others name it as a parent.
     */
    private static Map<String, InheritedType> inheritedTypes(
        ScalaClassElement owner,
        List<ScalaTypeData> roots,
        Set<String> excluded,
        ScalaVisitorContext visitorContext) {
        Map<String, InheritedType> types = new HashMap<>();
        ArrayDeque<ScalaTypeData> queue = new ArrayDeque<>(roots);
        Set<String> skipped = new HashSet<>();
        skipped.add(owner.getName());
        while (!queue.isEmpty()) {
            ScalaTypeData type = queue.poll();
            if (type == null || excluded.contains(type.name()) || skipped.contains(type.name())) {
                continue;
            }
            InheritedType known = types.get(type.name());
            if (known != null) {
                known.children++;
                continue;
            }
            ScalaClassElement element = visitorContext.sourceClassElement(type.name())
                .or(() -> visitorContext.classpathClassElement(type.name()))
                .orElse(null);
            ScalaClassData data = element == null ? null : element.classData();
            if (element == null || data == null) {
                skipped.add(type.name());
                continue;
            }
            List<ScalaTypeData> parents = new ArrayList<>();
            ScalaTypeData superType = ScalaTypeSubstitutor.substitute(data.superType(), type.typeArguments());
            if (superType != null) {
                parents.add(superType);
            }
            data.interfaces().forEach(interfaceType -> {
                ScalaTypeData substituted = ScalaTypeSubstitutor.substitute(interfaceType, type.typeArguments());
                if (substituted != null) {
                    parents.add(substituted);
                }
            });
            types.put(type.name(), new InheritedType(type, element, data, parents));
            queue.addAll(parents);
        }
        return types;
    }

    private static void release(List<ScalaTypeData> parents, Map<String, InheritedType> types, ArrayDeque<InheritedType> queue) {
        for (ScalaTypeData parent : parents) {
            InheritedType inherited = types.get(parent.name());
            if (inherited != null && --inherited.children == 0) {
                queue.add(inherited);
            }
        }
    }

    static <T extends Element> void collectInheritedFields(
        ScalaClassElement owner,
        @Nullable ScalaTypeData type,
        ElementQuery.Result<T> result,
        Set<String> fieldNames,
        List<Element> elements,
        Set<String> visited,
        ScalaVisitorContext visitorContext) {
        if (type == null || universalSupertype(type.name()) || !visited.add(type.name())) {
            return;
        }
        Optional<ScalaClassElement> resolvedElement = visitorContext.sourceClassElement(type.name())
            .or(() -> visitorContext.classpathClassElement(type.name()));
        if (resolvedElement.isEmpty()) {
            return;
        }
        ScalaClassElement inheritedElement = resolvedElement.get();
        ScalaClassData inheritedData = inheritedElement.classData();
        if (inheritedData == null) {
            return;
        }
        Map<String, ScalaTypeData> substitutions = type.typeArguments();
        List<ScalaFieldData> fields = substitutions.isEmpty()
            ? inheritedData.fields()
            : inheritedData.fields().stream()
                .map(field -> ScalaTypeSubstitutor.substitute(field, substitutions))
                .toList();
        owner.addDeclaredFieldElements(inheritedElement.parameterizedAs(type), fields, result, fieldNames, elements);
        collectInheritedFields(owner, ScalaTypeSubstitutor.substitute(inheritedData.superType(), substitutions), result, fieldNames, elements, visited, visitorContext);
        inheritedData.interfaces().forEach(interfaceType ->
            collectInheritedFields(owner, ScalaTypeSubstitutor.substitute(interfaceType, substitutions), result, fieldNames, elements, visited, visitorContext));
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

    /**
     * A method a supertype declares.
     *
     * @param declaringElement The type declaring it, with its type arguments
     * @param method The method as declared
     * @param typeArguments The type arguments the inheriting class binds for the declaring type
     */
    record InheritedMethod(ScalaClassElement declaringElement, ScalaMethodData method, Map<String, ScalaTypeData> typeArguments) {
    }

    record MethodSignature(String name, List<TypeSignature> parameterTypes) {
    }

    record TypeSignature(String name, int arrayDimensions) {
    }

    /**
     * A type of a hierarchy, and how many of the types naming it as a parent are still to be read.
     */
    private static final class InheritedType {
        private final ScalaTypeData type;
        private final ScalaClassElement element;
        private final ScalaClassData data;
        private final List<ScalaTypeData> parents;
        private int children = 1;

        private InheritedType(ScalaTypeData type, ScalaClassElement element, ScalaClassData data, List<ScalaTypeData> parents) {
            this.type = type;
            this.element = element;
            this.data = data;
            this.parents = parents;
        }
    }
}
