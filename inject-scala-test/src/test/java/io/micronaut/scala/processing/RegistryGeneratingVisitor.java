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
 * Generates one registry for every {@code Contributor}, next to {@link Isolating}, which generates
 * classes for each of them. Not registered as services for the other tests: the functional spec
 * packages them.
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

    /**
     * Generates a class which names its element, one which a shared service file lists, and one for
     * which only the service descriptor names the element.
     */
    public static final class Isolating implements TypeElementVisitor<Object, Object> {

        @Override
        public VisitorKind getVisitorKind() {
            return VisitorKind.ISOLATING;
        }

        @Override
        public void visitClass(ClassElement element, VisitorContext context) {
            String name = element.getSimpleName();
            if (name.startsWith("Contributor")) {
                write(context, "demo.Own" + name, element);
                context.visitServiceDescriptor(SERVICE, "demo.Own" + name, element);
                write(context, "demo.Listed" + name, element);
                context.visitServiceDescriptor(SERVICE, "demo.Listed" + name);
                write(context, "demo.Unnamed" + name);
                context.visitServiceDescriptor(SERVICE, "demo.Unnamed" + name, element);
            }
        }
    }
}
