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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A generated class with the files that go with it, its class file and its service descriptors,
 * and what it was generated for. The files are only of use together: a descriptor without its class
 * names something that cannot be loaded, and a class without its descriptor is never found.
 */
public final class ScalaGeneratedClass {

    private final Set<Path> files = new LinkedHashSet<>();
    private final List<@Nullable Object> origins = new ArrayList<>();
    private boolean owned;

    ScalaGeneratedClass() {
    }

    void addFile(Path file) {
        files.add(file);
    }

    void addOrigin(@Nullable Object nativeType) {
        if (!owned) {
            origins.add(nativeType);
        }
    }

    /**
     * Makes one of the origins the only one, for a class which merely depends on the others.
     *
     * @param nativeType The native type of the owner
     */
    void setOwner(@Nullable Object nativeType) {
        origins.clear();
        origins.add(nativeType);
        owned = true;
    }

    /**
     * @return The class file and the service descriptors written so far
     */
    public Set<Path> files() {
        return Collections.unmodifiableSet(files);
    }

    /**
     * The native types of the elements the class was generated for. One is {@code null} if it is not
     * known: the element has none, no element was named, or there can be others which are not part
     * of this compilation.
     *
     * @return The native types
     */
    public List<@Nullable Object> origins() {
        return Collections.unmodifiableList(origins);
    }
}
