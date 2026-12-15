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
 * The native identity of the synthetic {@code MODULE$} field a Scala {@code object} bean is
 * produced from.
 *
 * <p>Core makes a produced bean's methods executable only when the producing element is
 * {@code @Executable}, and then makes every method of the produced type executable. A
 * {@code @Controller class} gets executable methods for its routes and nothing else; for a
 * {@code @Controller object} to match it, the field is {@code @Executable} and its type answers a
 * method query with only the methods that are executable themselves.</p>
 */
@Internal
public interface ScalaModuleInstance {

    /**
     * Returns whether the type of the field lists only the methods that are executable themselves.
     *
     * @return Whether the type of the field lists only the methods that are executable
     *     themselves, rather than every method
     */
    boolean executableMethodsOnly();
}
