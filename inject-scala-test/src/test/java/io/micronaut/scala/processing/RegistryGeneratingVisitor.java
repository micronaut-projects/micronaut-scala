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
package io.micronaut.scala.processing;

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Generates a class for each {@code Contributor}, one registry for all of them, and a class it
 * registers without naming an element. Not registered as a service for the other tests: the
 * functional spec packages it.
 */
public final class RegistryGeneratingVisitor implements TypeElementVisitor<Object, Object> {

    private static final String SERVICE = "demo.Service";

    private final List<ClassElement> contributors = new ArrayList<>();

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.AGGREGATING;
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        if (element.getSimpleName().startsWith("Contributor")) {
            contributors.add(element);
        }
    }

    @Override
    public void finish(VisitorContext context) {
        if (contributors.isEmpty()) {
            return;
        }
        for (ClassElement contributor : contributors) {
            write(context, "demo.Own" + contributor.getSimpleName(), contributor);
            context.visitServiceDescriptor(SERVICE, "demo.Own" + contributor.getSimpleName(), contributor);
            write(context, "demo.Listed" + contributor.getSimpleName(), contributor);
            context.visitServiceDescriptor(SERVICE, "demo.Listed" + contributor.getSimpleName());
        }
        write(context, "demo.Registry", contributors.toArray(Element[]::new));
        context.visitServiceDescriptor(SERVICE, "demo.Registry", contributors.get(0));
        contributors.clear();
    }

    private static void write(VisitorContext context, String name, Element... elements) {
        try (var out = context.visitClass(name, elements)) {
            // never loaded, so it does not have to be a class
            out.write(0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
