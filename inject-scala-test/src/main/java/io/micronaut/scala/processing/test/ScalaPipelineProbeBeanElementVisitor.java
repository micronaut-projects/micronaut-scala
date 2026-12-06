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

import io.micronaut.inject.ast.beans.BeanElement;
import io.micronaut.inject.visitor.BeanElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.function.Consumer;

/**
 * Test {@link BeanElementVisitor}, discovered from the compilation classpath like any other,
 * that reports each callback to a listener a spec installs. Without one installed it passes
 * every bean element through unchanged, so it is inert for every other spec.
 */
public final class ScalaPipelineProbeBeanElementVisitor implements BeanElementVisitor<Annotation> {

    private static final ThreadLocal<Consumer<String>> LISTENER = new ThreadLocal<>();

    /**
     * Runs a compilation with the listener installed.
     *
     * @param listener Receives {@code start}, {@code finish} and {@code visit:<bean type>} events,
     *     each followed by {@code |} and the value of the {@code micronaut.probe.option} system
     *     property at that moment
     * @param runnable The compilation
     */
    public static void listening(Consumer<String> listener, Runnable runnable) {
        LISTENER.set(listener);
        try {
            runnable.run();
        } finally {
            LISTENER.remove();
        }
    }

    @Override
    public @Nullable BeanElement visitBeanElement(BeanElement beanElement, VisitorContext visitorContext) {
        notify("visit:" + beanElement.getDeclaringClass().getName());
        return beanElement;
    }

    @Override
    public void start(VisitorContext visitorContext) {
        notify("start");
    }

    @Override
    public void finish(VisitorContext visitorContext) {
        notify("finish");
    }

    private static void notify(String event) {
        @Nullable Consumer<String> listener = LISTENER.get();
        if (listener != null) {
            listener.accept(event + "|" + System.getProperty("micronaut.probe.option"));
        }
    }
}
