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
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.Map;
import java.util.TreeMap;

/**
 * Registers one bean for all the methods named {@code make} of a compilation, in the order of the
 * names of their classes.
 */
public final class RegisteringVisitor implements TypeElementVisitor<Object, Object> {

    private final Map<String, MethodElement> methods = new TreeMap<>();

    @Override
    public void start(VisitorContext visitorContext) {
        methods.clear();
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        element.getMethods().stream()
            .filter(method -> method.getName().equals("make"))
            .forEach(method -> methods.put(element.getName(), method));
    }

    @Override
    public void finishCompilation(VisitorContext visitorContext) {
        if (!methods.isEmpty()) {
            ClassElement beanType = visitorContext.getClassElement("demo.Made").orElseThrow();
            visitorContext.registerBean(beanType, methods.values().toArray(Element[]::new));
        }
    }

    @Override
    public boolean aggregatesCompilation() {
        return true;
    }

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING;
    }
}
