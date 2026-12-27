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

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.List;

/**
 * The classes of the module which an incremental build does not compile again, as the compiler
 * reads them from their class files.
 */
@Internal
public interface ScalaUnchangedClasses {

    /**
     * Those of a compilation of the whole module.
     */
    ScalaUnchangedClasses NONE = new ScalaUnchangedClasses() {
        @Override
        public Collection<String> names() {
            return List.of();
        }

        @Override
        public @Nullable ScalaPackageData packageObject(String packageName) {
            return null;
        }

        @Override
        public @Nullable String documentation(Object nativeType) {
            return null;
        }

        @Override
        public @Nullable Object constantValue(Object nativeType, @Nullable Object typeValue) {
            return typeValue;
        }

        @Override
        public boolean isInvalidated(Throwable failure) {
            return false;
        }
    };

    /**
     * The names of the classes.
     *
     * @return The binary names, nested classes included
     */
    Collection<String> names();

    /**
     * Finds the package object of a package.
     *
     * @param packageName The name of the package
     * @return The package object, unless there is none or it is compiled now
     */
    @Nullable ScalaPackageData packageObject(String packageName);

    /**
     * Finds the comment of a declaration.
     *
     * @param nativeType The native type of the declaration
     * @return The raw comment, delimiters included, unless it has none or is compiled now
     */
    @Nullable String documentation(Object nativeType);

    /**
     * Finds the literal a field is initialized with. The type of a field can have a value as well,
     * which is not always that: {@code val one: 1 = compute()} has one, and the constant of an
     * expression is that of a {@code final val}.
     *
     * @param nativeType The native type of the field
     * @param typeValue The value the type of the field has, if any
     * @return The literal, if any, or the value of the type if the field is not of these classes
     */
    @Nullable Object constantValue(Object nativeType, @Nullable Object typeValue);

    /**
     * Whether a class could not be read because it refers to what a source compiled now no longer
     * has. The build then compiles the source of that class next.
     *
     * @param failure What reading the class failed with
     * @return Whether that is the reason
     */
    boolean isInvalidated(Throwable failure);
}
