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
package io.micronaut.scala.processing.test;

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.function.BiConsumer;

/**
 * Test visitor that hands every visited class, with the context visiting it, to a callback a
 * spec installs. Unlike {@link ScalaVisitorContextCaptureVisitor} it fires for every class, so
 * a spec can observe what the engine does per class -- report against each, read the system
 * properties in force while it runs, or compare the contexts of two compiler runs.
 */
public final class ScalaPipelineProbeVisitor implements TypeElementVisitor<Object, Object> {

    private static final ThreadLocal<BiConsumer<ClassElement, VisitorContext>> CALLBACK = new ThreadLocal<>();

    /**
     * Runs a compilation with the callback installed.
     *
     * @param callback Receives every visited class and its context
     * @param runnable The compilation
     */
    public static void probing(BiConsumer<ClassElement, VisitorContext> callback, Runnable runnable) {
        CALLBACK.set(callback);
        try {
            runnable.run();
        } finally {
            CALLBACK.remove();
        }
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        @Nullable BiConsumer<ClassElement, VisitorContext> callback = CALLBACK.get();
        if (callback != null) {
            callback.accept(element, context);
        }
    }
}
