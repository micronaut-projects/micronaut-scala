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

import io.micronaut.core.io.service.SoftServiceLoader;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.version.VersionUtils;
import io.micronaut.inject.annotation.AnnotatedElementValidator;
import io.micronaut.inject.annotation.AnnotationMapper;
import io.micronaut.inject.annotation.AnnotationRemapper;
import io.micronaut.inject.annotation.AnnotationTransformer;
import io.micronaut.inject.annotation.NamedAnnotationMapper;
import io.micronaut.inject.annotation.NamedAnnotationTransformer;
import io.micronaut.inject.annotation.TypedAnnotationMapper;
import io.micronaut.inject.annotation.TypedAnnotationTransformer;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The annotation mappers, transformers, remappers and element validator of one compilation,
 * found on its classpath.
 *
 * <p>{@code AbstractAnnotationMetadataBuilder} finds these once, in a static initializer, through
 * whichever loader loaded it. Under javac that is the processor path, which carries every
 * processor's services alongside Micronaut's own. Here it is the plugin's loader, which sees the
 * plugin jar and the compiler and nothing else, so in a Gradle build a mapper micronaut-openapi
 * ships was never loaded and the element validator micronaut-validation ships never validated
 * an annotation value. In the test harness, where the plugin's loader is the application's, they
 * did load -- once, for the life of the JVM, keeping the annotation classes of whichever
 * compilation ran first, which the validator then compared with the classes of every later one.
 * So they are found again here, per compilation, through the compilation's own classpath, and
 * go away with it. The classpath sees the plugin's bundled services through its parent, so
 * Micronaut's own mappers are still among them.</p>
 */
final class ScalaAnnotationServices {

    private final ClassLoader classLoader;
    private final Consumer<String> warningReporter;
    private @Nullable Map<String, List<AnnotationMapper>> mappers;
    private @Nullable Map<String, List<AnnotationTransformer>> transformers;
    private @Nullable Map<String, List<AnnotationRemapper>> remappers;
    private final List<AnnotationRemapper> allPackageRemappers = new ArrayList<>(2);
    private boolean elementValidatorLoaded;
    private @Nullable AnnotatedElementValidator elementValidator;

    /**
     * Creates annotation services for a compilation.
     *
     * @param classLoader The compilation's processing classloader
     * @param warningReporter Reports a service that is found but cannot be used
     */
    ScalaAnnotationServices(ClassLoader classLoader, Consumer<String> warningReporter) {
        this.classLoader = classLoader;
        this.warningReporter = warningReporter;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    <K extends Annotation> List<AnnotationMapper<K>> mappers(String annotationName) {
        if (mappers == null) {
            mappers = byName(AnnotationMapper.class, mapper -> {
                if (mapper instanceof TypedAnnotationMapper<?> typed) {
                    return typed.annotationType().getName();
                }
                if (mapper instanceof NamedAnnotationMapper named) {
                    return named.getName();
                }
                return null;
            });
        }
        return (List) mappers.getOrDefault(annotationName, List.of());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    <K extends Annotation> List<AnnotationTransformer<K>> transformers(String annotationName) {
        if (transformers == null) {
            transformers = byName(AnnotationTransformer.class, transformer -> {
                if (transformer instanceof TypedAnnotationTransformer<?> typed) {
                    return typed.annotationType().getName();
                }
                if (transformer instanceof NamedAnnotationTransformer named) {
                    return named.getName();
                }
                return null;
            });
        }
        return (List) transformers.getOrDefault(annotationName, List.of());
    }

    List<AnnotationRemapper> remappers(String packageName) {
        if (remappers == null) {
            remappers = byName(AnnotationRemapper.class, remapper -> {
                String name = remapper.getPackageName();
                if (AnnotationRemapper.ALL_PACKAGES.equals(name)) {
                    allPackageRemappers.add(remapper);
                    return null;
                }
                return name;
            });
        }
        List<AnnotationRemapper> forPackage = remappers.get(packageName);
        if (forPackage == null) {
            return allPackageRemappers;
        }
        return CollectionUtils.concat(forPackage, allPackageRemappers);
    }

    @Nullable AnnotatedElementValidator elementValidator() {
        if (!elementValidatorLoaded) {
            elementValidatorLoaded = true;
            for (String name : serviceNames(AnnotatedElementValidator.class)) {
                try {
                    elementValidator = instantiate(AnnotatedElementValidator.class, name);
                    break;
                } catch (Throwable e) {
                    // Without it an invalid annotation value compiles, so its loss is always reported.
                    reportIgnored(AnnotatedElementValidator.class, name, rootCause(e));
                }
            }
        }
        return elementValidator;
    }

    /**
     * Every service of a kind on the classpath, keyed by the annotation or package it applies
     * to. One whose own dependencies are not on this classpath is skipped, as the static registry
     * skips it; one that fails in any other way is skipped with a warning. Each is loaded on its
     * own for that reason: {@code SoftServiceLoader} finds none when the class of one is invalid.
     */
    private <S> Map<String, List<S>> byName(Class<S> serviceType, Function<S, @Nullable String> keyOf) {
        Map<String, List<S>> services = new HashMap<>();
        for (String name : serviceNames(serviceType)) {
            try {
                S service = instantiate(serviceType, name);
                String key = keyOf.apply(service);
                if (StringUtils.isNotEmpty(key)) {
                    services.computeIfAbsent(key, ignored -> new ArrayList<>(2)).add(service);
                }
            } catch (Throwable e) {
                Throwable cause = rootCause(e);
                if (!(cause instanceof ClassNotFoundException || cause instanceof NoClassDefFoundError || cause instanceof TypeNotPresentException)) {
                    reportIgnored(serviceType, name, cause);
                }
            }
        }
        return services;
    }

    private List<String> serviceNames(Class<?> serviceType) {
        List<String> names = new ArrayList<>();
        SoftServiceLoader.<String>newCollector(serviceType.getName(), name -> true, classLoader, name -> name).collect(names, false);
        return names;
    }

    private <S> S instantiate(Class<S> serviceType, String name) throws ReflectiveOperationException {
        return serviceType.cast(Class.forName(name, false, classLoader).getDeclaredConstructor().newInstance());
    }

    private void reportIgnored(Class<?> serviceType, String name, Throwable e) {
        String message = serviceType.getSimpleName() + " [" + name + "] will be ignored due to loading error: " + e;
        if (e instanceof IncompatibleClassChangeError) {
            message += ". It may need another version of Micronaut than " + VersionUtils.MICRONAUT_VERSION + ", which this compiler plugin contains";
        }
        warningReporter.accept(message);
    }

    /**
     * Why a service failed to load, which is wrapped when its constructor throws it. A fatal error
     * anywhere among the causes is thrown again.
     */
    private static Throwable rootCause(Throwable e) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable cause = e;
        rethrowIfFatal(cause);
        while (visited.add(cause) && cause.getCause() != null) {
            cause = cause.getCause();
            rethrowIfFatal(cause);
        }
        return cause;
    }

    private static void rethrowIfFatal(Throwable e) {
        if (e instanceof VirtualMachineError error) {
            throw error;
        }
    }
}
