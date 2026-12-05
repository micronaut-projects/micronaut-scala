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
import io.micronaut.core.annotation.Nullable;
import io.micronaut.inject.annotation.AnnotationMetadataSupport;

import java.lang.reflect.Field;
import java.util.Map;

/**
 * Takes a compilation's annotation types back out of core's static registry when it ends.
 *
 * <p>{@code AnnotationMetadataSupport} keeps every annotation type it resolves, by name, in a
 * static map, and an annotation proxy factory for each in another. A compilation resolves the
 * annotations of its classpath through its {@link ScalaProcessingClassLoader} on purpose (see
 * {@code ScalaVisitorContext.makeAnnotationTypeResolvable}), so those maps end up holding classes
 * that loader defined. Core is bundled in the plugin, and a compiler daemon -- Gradle's, Zinc's,
 * an IDE's -- keeps the plugin's loader for compilation after compilation, so the maps outlive the
 * compilation and pin its loader and every class it defined. A context started in the same JVM
 * after the compilation was also answered with the compiler's copy of an annotation ahead of its
 * own: the router found no {@code @Get} on any route and served none.</p>
 *
 * <p>javac never meets this: core is on its processor path, loaded afresh with the processors
 * for each compilation, and its registry goes with them. Core offers no way to remove an entry,
 * so the maps are reached by reflection; if their shape changes, nothing is removed and the
 * compilation is unaffected.</p>
 */
@Internal
final class CoreAnnotationTypeRegistry {

    private static final String ANNOTATION_TYPES = "ANNOTATION_TYPES";
    private static final String ANNOTATION_PROXY_CACHE = "ANNOTATION_PROXY_CACHE";

    private CoreAnnotationTypeRegistry() {
    }

    /**
     * Removes the annotation types the given loader, or a loader below it, defined.
     *
     * @param loader The compilation's processing loader
     */
    static void forgetTypesLoadedBy(ClassLoader loader) {
        if (!(loader instanceof ScalaProcessingClassLoader)) {
            // Processing fell back to the plugin's own loader, whose types are core's own.
            return;
        }
        Map<?, ?> types = staticMap(ANNOTATION_TYPES);
        if (types != null) {
            types.values().removeIf(type -> definedBelow(type, loader));
        }
        Map<?, ?> proxies = staticMap(ANNOTATION_PROXY_CACHE);
        if (proxies != null) {
            proxies.keySet().removeIf(type -> definedBelow(type, loader));
        }
    }

    private static boolean definedBelow(@Nullable Object type, ClassLoader loader) {
        if (!(type instanceof Class<?> definedClass)) {
            return false;
        }
        for (ClassLoader current = definedClass.getClassLoader(); current != null; current = current.getParent()) {
            if (current == loader) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable Map<?, ?> staticMap(String name) {
        try {
            Field field = AnnotationMetadataSupport.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(null) instanceof Map<?, ?> map ? map : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }
}
