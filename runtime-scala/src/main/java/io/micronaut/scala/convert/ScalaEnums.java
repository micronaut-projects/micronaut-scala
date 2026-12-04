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
package io.micronaut.scala.convert;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The cases of a Scala 3 {@code enum}, looked up once per enum.
 *
 * <p>An enum whose cases all take no parameters gets a static {@code values()} and
 * {@code valueOf(String)} from the compiler; one with a parameterised case -- an algebraic data
 * type written as an enum -- gets neither, and its cases are ordinary case classes. Only the
 * first kind is a set of names, so only it has constants here.</p>
 */
@Internal
public final class ScalaEnums {

    private static final ClassValue<Optional<Constants>> CONSTANTS = new ClassValue<>() {
        @Override
        protected Optional<Constants> computeValue(Class<?> type) {
            return Optional.ofNullable(resolve(type));
        }
    };

    private ScalaEnums() {
    }

    /**
     * The cases of the enum a type belongs to.
     *
     * <p>A case of an enum that overrides a member is compiled to a class of its own, so the
     * runtime class of a value may be a subclass of the enum; the enum is the nearest class
     * declaring {@code values()}.</p>
     *
     * @param type The enum type, or the class of one of its cases
     * @return The cases, or {@code null} when the type is not an enum of parameterless cases
     */
    public static @Nullable Constants constants(Class<?> type) {
        return CONSTANTS.get(type).orElse(null);
    }

    /**
     * The name a case is declared with, which is what {@code valueOf} accepts. Every Scala 3
     * enum case is a {@code Product} whose prefix is the case name, and that is stable where
     * {@code toString} is not: an enum that overrides {@code toString} for display would
     * otherwise write a value its own {@code valueOf} rejects.
     *
     * @param value The case
     * @return Its name
     */
    public static String caseName(scala.reflect.Enum value) {
        return value.productPrefix();
    }

    private static @Nullable Constants resolve(Class<?> type) {
        if (!scala.reflect.Enum.class.isAssignableFrom(type)) {
            return null;
        }
        for (Class<?> candidate = type; candidate != null && scala.reflect.Enum.class.isAssignableFrom(candidate);
             candidate = candidate.getSuperclass()) {
            Method values = staticValues(candidate);
            if (values != null) {
                return constantsOf(candidate, values, null);
            }
            Constants fromCompanion = fromCompanion(candidate);
            if (fromCompanion != null) {
                return fromCompanion;
            }
        }
        return null;
    }

    /**
     * An enum nested in an object has no static forwarders on its class; the companion's own
     * {@code values()} is the same method.
     */
    private static @Nullable Constants fromCompanion(Class<?> type) {
        try {
            Class<?> companionClass = Class.forName(type.getName() + "$", false, type.getClassLoader());
            Object companion = companionClass.getField("MODULE$").get(null);
            Method values = companionClass.getMethod("values");
            if (!values.getReturnType().isArray() || !type.isAssignableFrom(values.getReturnType().getComponentType())) {
                return null;
            }
            return constantsOf(type, values, companion);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return null;
        }
    }

    private static @Nullable Method staticValues(Class<?> type) {
        try {
            Method values = type.getDeclaredMethod("values");
            if (Modifier.isStatic(values.getModifiers()) && values.getReturnType().isArray()
                && type.isAssignableFrom(values.getReturnType().getComponentType())) {
                return values;
            }
            return null;
        } catch (NoSuchMethodException | SecurityException e) {
            return null;
        }
    }

    private static @Nullable Constants constantsOf(Class<?> enumType, Method values, @Nullable Object receiver) {
        Object[] cases;
        try {
            cases = (Object[]) values.invoke(receiver);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("Cannot list the cases of " + enumType.getName(), e.getCause());
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
        Map<String, scala.reflect.Enum> byName = LinkedHashMap.newLinkedHashMap(cases.length);
        Map<String, scala.reflect.Enum> byLowerCaseName = LinkedHashMap.newLinkedHashMap(cases.length);
        for (Object value : cases) {
            scala.reflect.Enum constant = (scala.reflect.Enum) value;
            String name = caseName(constant);
            byName.put(name, constant);
            byLowerCaseName.putIfAbsent(name.toLowerCase(Locale.ROOT), constant);
        }
        return new Constants(enumType, Collections.unmodifiableMap(byName), Collections.unmodifiableMap(byLowerCaseName));
    }

    /**
     * The cases of one enum, by name.
     *
     * @param enumType The enum
     * @param byName The cases by their declared name
     * @param byLowerCaseName The cases by their name in lower case
     */
    public record Constants(Class<?> enumType,
                            Map<String, scala.reflect.Enum> byName,
                            Map<String, scala.reflect.Enum> byLowerCaseName) {

        /**
         * Looks a case up by its declared name.
         *
         * @param name A case name
         * @return The case, or {@code null} when the enum has none of that name
         */
        public scala.reflect.@Nullable Enum byName(String name) {
            return byName.get(name);
        }

        /**
         * Looks a case up by its name, ignoring case.
         *
         * @param name A case name in any case
         * @return The case, or {@code null} when the enum has none of that name
         */
        public scala.reflect.@Nullable Enum byNameIgnoringCase(String name) {
            scala.reflect.Enum exact = byName.get(name);
            return exact != null ? exact : byLowerCaseName.get(name.toLowerCase(Locale.ROOT));
        }

        /**
         * The case names.
         *
         * @return The case names, in declaration order
         */
        public Set<String> names() {
            return byName.keySet();
        }
    }
}
