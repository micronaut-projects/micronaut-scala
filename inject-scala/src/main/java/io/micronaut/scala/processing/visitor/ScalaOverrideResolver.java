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

/**
 * Answers from the compiler's own types how two methods a class inherits relate. The model
 * describes types as they compile, which is not enough to tell whether Scala holds two of them
 * to be the same.
 */
@Internal
public interface ScalaOverrideResolver {

    /**
     * The resolver of a context without a compiler, to which no two methods are related.
     */
    ScalaOverrideResolver NONE = new ScalaOverrideResolver() {
        @Override
        public boolean overrides(Object site, String name, Object method, Object other) {
            return false;
        }

        @Override
        public boolean isInheritedByJavaClass(Object site, Object method, Object other) {
            return false;
        }

        @Override
        public int position(Object site, Object method) {
            return -1;
        }

        @Override
        public boolean isMemberInsteadOf(Object site, String name, Object method, Object other) {
            return false;
        }
    };

    /**
     * Whether a method overrides another as a member of a class, going by their type and value
     * parameters: by the rules of Java if a Java class inherits both, and of Scala otherwise.
     *
     * @param site The native type of the class inheriting both
     * @param name The name of both methods, which tells a setter from the property it is of
     * @param method The native type of a method
     * @param other The native type of the other method
     * @return Whether the first overrides the other
     */
    boolean overrides(Object site, String name, Object method, Object other);

    /**
     * Whether the types declaring two methods first meet in a class written in Java, so that
     * Java's rules decide whether one overrides the other.
     *
     * @param site The native type of the class inheriting both
     * @param method The native type of a method
     * @param other The native type of the other method
     * @return Whether the class or one above it is a Java class inheriting both
     */
    boolean isInheritedByJavaClass(Object site, Object method, Object other);

    /**
     * The position of the type declaring a method in the linearization of a class, which starts
     * with the class itself. Of two implementations, the one of the type that comes first
     * overrides the other, even if neither of the types knows of the other.
     *
     * @param site The native type of the class
     * @param method The native type of a method it inherits
     * @return The position, or -1 if the class does not extend the type
     */
    int position(Object site, Object method);

    /**
     * Whether a call on a Scala class reaches one of two methods it inherits and not the other:
     * that of the trait mixed in last, for example. Which one a class written in Java calls is
     * not answered.
     *
     * @param site The native type of the class inheriting both
     * @param name The name of both methods
     * @param method The native type of a method
     * @param other The native type of the other method
     * @return Whether the first is the member of the class
     */
    boolean isMemberInsteadOf(Object site, String name, Object method, Object other);
}
