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

import io.micronaut.context.annotation.Factory;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.io.IOException;
import java.io.Writer;
import java.util.Map;
import java.util.TreeMap;

/**
 * Lists the introspected classes and the annotated objects of a module with their members.
 */
public class ModuleListingVisitor implements TypeElementVisitor<Object, Object> {

    private final Map<String, String> classes = new TreeMap<>();

    @Override
    public void start(VisitorContext visitorContext) {
        classes.clear();
    }

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.AGGREGATING;
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        if (!isListed(element)) {
            return;
        }
        var text = new StringBuilder(describe(element));
        element.getBeanProperties().stream().map(PropertyElement.class::cast)
            .forEach(property -> text.append(" ").append(describe(property)).append(':').append(property.getType().getName()));
        element.getFields().stream().map(FieldElement.class::cast).filter(field -> field.getConstantValue() != null)
            .forEach(field -> text.append(' ').append(field.getName()).append('=').append(field.getConstantValue()));
        element.getMethods().stream().map(MethodElement.class::cast)
            .filter(method -> method.getName().startsWith("find"))
            .forEach(method -> text.append(" ").append(describe(method)).append("()"));
        element.getPackage().getDocumentation(true).ifPresent(comment -> text.append(" in /").append(comment).append('/'));
        element.getEnclosingType().ifPresent(enclosing -> text.append(" of ").append(enclosing.getName()).append(" as ").append(element.getCanonicalName()));
        classes.put(element.getName(), text.toString());
    }

    /** An object is the factory of its instance to a visitor. */
    static boolean isListed(ClassElement element) {
        return element.hasAnnotation(Introspected.class) || element.hasAnnotation(Factory.class);
    }

    private static String describe(Element element) {
        return element.getDocumentation(true).map(comment -> "/" + comment + "/").orElse("") + element.getName();
    }

    @Override
    public void finish(VisitorContext visitorContext) {
        write(visitorContext, "listing.txt", classes);
    }

    static void write(VisitorContext visitorContext, String file, Map<String, String> classes) {
        try (Writer writer = visitorContext.visitMetaInfFile(file).orElseThrow().openWriter()) {
            writer.write(String.join("\n", classes.values()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Writes a class for each class it visits, and a list of all.
     */
    public static final class Isolating extends ModuleListingVisitor {

        private final Map<String, String> names = new TreeMap<>();

        @Override
        public void start(VisitorContext visitorContext) {
            names.clear();
        }

        @Override
        public VisitorKind getVisitorKind() {
            return VisitorKind.ISOLATING;
        }

        @Override
        public boolean aggregatesCompilation() {
            return true;
        }

        @Override
        public void visitClass(ClassElement element, VisitorContext context) {
            if (!isListed(element)) {
                return;
            }
            names.put(element.getName(), element.getName());
            String name = element.getPackageName() + ".For" + element.getSimpleName().replace('$', '_');
            try (var out = context.visitClass(name, element)) {
                // never loaded, so it does not have to be a class
                out.write(0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            context.visitServiceDescriptor("demo.Service", name, element);
        }

        @Override
        public void finishCompilation(VisitorContext visitorContext) {
            write(visitorContext, "names.txt", names);
        }

        @Override
        public void finish(VisitorContext visitorContext) {
        }
    }
}
