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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.value.MutableConvertibleValues;
import io.micronaut.core.convert.value.MutableConvertibleValuesMap;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.expressions.context.DefaultExpressionCompilationContextFactory;
import io.micronaut.expressions.context.ExpressionCompilationContextFactory;
import io.micronaut.inject.annotation.AbstractAnnotationMetadataBuilder;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;
import io.micronaut.inject.ast.beans.BeanElementBuilder;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.visitor.BeanElementVisitorContext;
import io.micronaut.inject.visitor.BeanDefinitionInjectionPointResolver;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.AbstractBeanDefinitionBuilder;
import io.micronaut.inject.writer.DirectoryClassWriterOutputVisitor;
import io.micronaut.inject.writer.GeneratedFile;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Visitor context for Scala compiler plugin processing.
 */
public final class ScalaVisitorContext implements VisitorContext, BeanElementVisitorContext {

    private final MutableConvertibleValues<Object> attributes = new MutableConvertibleValuesMap<>();
    private final File outputDirectory;
    private final DirectoryClassWriterOutputVisitor outputVisitor;
    /** What was generated so far, by class name. */
    private final Map<String, ScalaGeneratedClass> generatedClasses = new LinkedHashMap<>();
    private final ScalaElementFactory elementFactory = new ScalaElementFactory(this);
    private final ScalaElementAnnotationMetadataFactory annotationMetadataFactory;
    private final ScalaAnnotationMetadataBuilder annotationMetadataBuilder;
    private final BeanDefinitionInjectionPointResolver beanDefinitionInjectionPointResolver = new ScalaBeanDefinitionInjectionPointResolver();
    private final ExpressionCompilationContextFactory expressionCompilationContextFactory = new DefaultExpressionCompilationContextFactory(this);
    private final Map<String, ScalaClassData> sourceClasses = new LinkedHashMap<>();
    /** The classes found to declare a member or parameter, which are looked for more than once. */
    private final Map<ScalaAnnotatedElementData, ScalaClassData> declaringClasses = new IdentityHashMap<>();
    private final Map<ScalaParameterData, ParameterPosition> parameterPositions = new IdentityHashMap<>();
    private final Map<String, ScalaPackageData> sourcePackages = new LinkedHashMap<>();
    private final Map<String, List<ScalaClassData>> enclosedSourceClasses = new HashMap<>();
    private final Map<String, ScalaClassElement> sourceElements = new LinkedHashMap<>();
    /** Assignability by (from, to) class name; see {@link #assignable}. */
    private final Map<String, Map<String, Boolean>> assignability = new HashMap<>();
    /**
     * Scala classes the compiler read from the classpath, once modelled. Keyed by name like the
     * source elements, and for the same reason: an element is identity, and the same type
     * reached twice has to be the same element.
     */
    private final Map<String, Optional<ScalaClassElement>> classpathElements = new HashMap<>();
    /**
     * One element per package. Every class in a package has to answer {@code getPackage()}
     * with the same element, or an annotation added to one class's package is invisible from
     * the next class in it -- and from a second call on the same class.
     */
    private final Map<String, ScalaPackageElement> packageElements = new LinkedHashMap<>();
    /** The compilation classpath, for listing a package; see {@link #getClassElements}. */
    private final List<File> classpath;
    /** The classpath's top-level class names by package, listed once per package. */
    private final Map<String, List<String>> classpathPackages = new HashMap<>();
    private final IdentityHashMap<Object, MutableAnnotationMetadata> elementAnnotationMetadata = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Element> placeholderDeclaringElements = new IdentityHashMap<>();
    /**
     * The metadata of inherited members as read through each owning type, by owner name and
     * then by the same key as {@link #elementAnnotationMetadata}; see
     * {@link OwnerScopedAnnotationMetadata}.
     */
    private final Map<String, IdentityHashMap<Object, OwnerScopedAnnotationMetadata.Scope>> ownerScopes = new HashMap<>();
    // By owning type and native declaration; see declaredType.
    private final Map<String, IdentityHashMap<Object, ClassElement>> declaredTypes = new HashMap<>();
    private final Map<String, IdentityHashMap<Object, Map<List<Object>, ClassElement>>> resolvedTypes = new HashMap<>();
    private final List<AbstractBeanDefinitionBuilder> beanDefinitionBuilders = new ArrayList<>();
    private final Map<String, String> options;
    private final Function<String, ScalaAnnotationTypeData> annotationTypeResolver;
    private final Function<String, ScalaClassData> classpathClassResolver;
    private final @Nullable BiFunction<String, byte[], @Nullable ScalaPackageData> packageClassFileResolver;
    // Set once close() has released the processing classloader, which then finds nothing.
    private volatile boolean classLoaderClosed;
    private ScalaOverrideResolver overrideResolver = ScalaOverrideResolver.NONE;
    private ScalaUnchangedClasses unchangedClasses = ScalaUnchangedClasses.NONE;
    private final Map<String, Optional<ClassElement>> unchangedClassElements = new HashMap<>();
    private final BiConsumer<String, Object> infoReporter;
    private final BiConsumer<String, Object> warningReporter;
    private final BiConsumer<String, Object> errorReporter;
    private final ClassLoader classLoader;
    private final ScalaAnnotationServices annotationServices;
    // Only ever used to reach the two-argument getAnnotationType, whose resolutions are
    // cached in a registry shared by every metadata instance.
    private final MutableAnnotationMetadata annotationTypeRegistrar = new MutableAnnotationMetadata();
    // Keyed by the native compiler object each element carries, because that is the only
    // identity shared between the extracted model and the elements built from it. Doc
    // comments live in the compiler's own side table rather than on the trees, so they
    // cannot ride along inside the extracted data the way annotations do.
    private final Map<Object, String> documentation;
    private TypeElementVisitor.VisitorKind visitorKind = TypeElementVisitor.VisitorKind.ISOLATING;
    private boolean visitingTypes;

    public ScalaVisitorContext(
        File outputDirectory,
        Collection<ScalaClassData> sourceClasses,
        Collection<File> classpath,
        Map<String, String> options,
        Function<String, ScalaAnnotationTypeData> annotationTypeResolver,
        Function<String, ScalaClassData> classpathClassResolver,
        Map<Object, String> documentation,
        BiConsumer<String, Object> infoReporter,
        BiConsumer<String, Object> warningReporter,
        BiConsumer<String, Object> errorReporter) {
        this(
            outputDirectory,
            sourceClasses,
            Collections.emptyList(),
            classpath,
            options,
            annotationTypeResolver,
            classpathClassResolver,
            null,
            documentation,
            infoReporter,
            warningReporter,
            errorReporter
        );
    }

    /**
     * Creates a Scala visitor context for a compilation run.
     *
     * @param outputDirectory The class output directory
     * @param sourceClasses Extracted source classes
     * @param sourcePackages Extracted source package objects
     * @param classpath Compilation classpath
     * @param options Plugin options
     * @param annotationTypeResolver Annotation type resolver
     * @param classpathClassResolver Classpath class resolver
     * @param packageClassFileResolver Package-info class file resolver
     * @param documentation Extracted Scaladoc comments
     * @param infoReporter Info diagnostic consumer
     * @param warningReporter Warning diagnostic consumer
     * @param errorReporter Error diagnostic consumer
     */
    @SuppressWarnings("checkstyle:ParameterNumber")
    public ScalaVisitorContext(
        File outputDirectory,
        Collection<ScalaClassData> sourceClasses,
        Collection<ScalaPackageData> sourcePackages,
        Collection<File> classpath,
        Map<String, String> options,
        Function<String, ScalaAnnotationTypeData> annotationTypeResolver,
        Function<String, ScalaClassData> classpathClassResolver,
        @Nullable BiFunction<String, byte[], @Nullable ScalaPackageData> packageClassFileResolver,
        Map<Object, String> documentation,
        BiConsumer<String, Object> infoReporter,
        BiConsumer<String, Object> warningReporter,
        BiConsumer<String, Object> errorReporter) {
        this.documentation = documentation == null ? Map.of() : documentation;
        this.outputDirectory = outputDirectory;
        this.outputVisitor = new DirectoryClassWriterOutputVisitor(outputDirectory);
        this.options = options == null ? Collections.emptyMap() : Map.copyOf(options);
        this.annotationTypeResolver = annotationTypeResolver;
        this.classpathClassResolver = classpathClassResolver == null ? name -> null : classpathClassResolver;
        this.packageClassFileResolver = packageClassFileResolver;
        this.infoReporter = infoReporter;
        this.warningReporter = warningReporter;
        this.errorReporter = errorReporter;
        this.classpath = List.copyOf(classpath);
        this.classLoader = createClassLoader(classpath);
        this.annotationServices = new ScalaAnnotationServices(classLoader, message -> warningReporter.accept(message, null));
        this.annotationMetadataBuilder = new ScalaAnnotationMetadataBuilder(this);
        this.annotationMetadataFactory = new ScalaElementAnnotationMetadataFactory(annotationMetadataBuilder);
        for (ScalaClassData sourceClass : sourceClasses) {
            this.sourceClasses.put(sourceClass.name(), sourceClass);
            String enclosing = sourceClass.enclosingTypeName();
            if (enclosing != null) {
                this.enclosedSourceClasses.computeIfAbsent(enclosing, ignored -> new ArrayList<>()).add(sourceClass);
            }
        }
        for (ScalaPackageData sourcePackage : sourcePackages) {
            this.sourcePackages.put(sourcePackage.name(), sourcePackage);
        }
    }

    ScalaOverrideResolver overrideResolver() {
        return overrideResolver;
    }

    void setOverrideResolver(ScalaOverrideResolver overrideResolver) {
        this.overrideResolver = overrideResolver;
    }

    void setUnchangedClasses(ScalaUnchangedClasses unchangedClasses) {
        this.unchangedClasses = unchangedClasses;
    }

    @Nullable Object constantValue(ScalaFieldData field) {
        return unchangedClasses.constantValue(field.nativeType(), field.constantValue());
    }

    /**
     * The classes of the module which are not compiled now.
     *
     * @param packageName The package to find them in, or {@code null} for all
     * @return The classes that can be read
     */
    List<ClassElement> unchangedClassElements(@Nullable String packageName) {
        return unchangedClasses.names().stream()
            .filter(name -> !sourceClasses.containsKey(name))
            .filter(name -> packageName == null || NameUtils.getPackageName(name).equals(packageName))
            .flatMap(name -> unchangedClassElements.computeIfAbsent(name, this::readUnchangedClass).stream())
            .toList();
    }

    private Optional<ClassElement> readUnchangedClass(String name) {
        try {
            return getClassElement(name);
        } catch (Exception | AssertionError e) {
            // If invalidated, the build compiles its source again after this one, and the
            // visitors see it then. What they write without any other class is incomplete
            if (!unchangedClasses.isInvalidated(e)) {
                reportError("Error reading [" + name + "], which is not compiled again: " + e, null);
            }
            return Optional.empty();
        }
    }

    private ClassLoader createClassLoader(Collection<File> classpath) {
        try {
            List<File> files = new ArrayList<>(classpath.size() + 1);
            files.add(outputDirectory);
            files.addAll(classpath);
            URL[] urls = files.stream()
                .map(file -> {
                    try {
                        return file.toURI().toURL();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                })
                .toArray(URL[]::new);
            URL plugin = ScalaProcessingClassLoader.class.getProtectionDomain().getCodeSource().getLocation();
            return new ScalaProcessingClassLoader(urls, getClass().getClassLoader(), plugin);
        } catch (RuntimeException e) {
            return getClass().getClassLoader();
        }
    }

    /**
     * The raw documentation comment written on the given native element, if it has one.
     *
     * @param nativeType The native compiler object, as an element reports it
     * @return The raw comment, delimiters included
     */
    Optional<String> documentation(@Nullable Object nativeType) {
        if (nativeType == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(documentation.get(nativeType)).or(() -> Optional.ofNullable(unchangedClasses.documentation(nativeType)));
    }

    /**
     * Makes an annotation type loadable by name for anything that asks the metadata for it.
     *
     * <p>{@code AnnotationMetadata.getAnnotationType(String)} resolves through the classloader of
     * the metadata implementation, which here is the plugin jar: it bundles Micronaut, and
     * nothing else. Every annotation an application actually uses -- {@code @Get},
     * {@code @Controller}, its own -- lives on the compilation classpath instead, which the
     * plugin's own classloader cannot see. Java has no such split, because its processor path
     * carries the annotations alongside the processor, so a visitor written against the Element
     * API works there and silently does nothing here: {@code getAnnotationTypeByStereotype}
     * returns empty, and micronaut-openapi took that to mean the method was not an endpoint,
     * generating a specification with no paths at all.</p>
     *
     * <p>The two-argument form takes the classloader to use and caches what it resolves in the
     * shared registry the no-argument form reads, so resolving each annotation once against the
     * compilation classpath is what makes it findable afterwards, whichever classloader the
     * caller's own lookup would have used.</p>
     *
     * @param annotationName The annotation type name
     */
    void makeAnnotationTypeResolvable(String annotationName) {
        annotationTypeRegistrar.getAnnotationType(annotationName, getProcessingClassLoader());
    }

    Optional<ScalaClassElement> sourceClassElement(String name) {
        ScalaClassData classData = sourceClasses.get(name);
        if (classData == null) {
            return Optional.empty();
        }
        return Optional.of(cachedElement(sourceElements, name, () -> elementFactory.newClassElementForData(classData)));
    }

    /**
     * The cached element for a name, created if there is none. Creating one builds its annotation
     * metadata, and an annotation mapper can look up another class while that happens: the one for
     * {@code @JsonDeserialize} reads the builder class. {@code computeIfAbsent} does not allow the
     * map to change meanwhile.
     */
    private static <T> T cachedElement(Map<String, T> elements, String name, Supplier<T> factory) {
        T element = elements.get(name);
        if (element == null) {
            T created = factory.get();
            T existing = elements.putIfAbsent(name, created);
            element = existing == null ? created : existing;
        }
        return element;
    }

    /**
     * Resolves an annotation type by name through the compiler, for annotations that were
     * never seen on an extracted element.
     *
     * @param annotationName The annotation type name
     * @return The annotation type, or {@code null} if it is not an annotation on this classpath
     */
    @Nullable ScalaAnnotationTypeData resolveAnnotationType(String annotationName) {
        return annotationTypeResolver.apply(annotationName);
    }

    Optional<ScalaClassData> sourceClassData(String name) {
        return Optional.ofNullable(sourceClasses.get(name));
    }

    Optional<String> originatingClassName(ScalaAnnotatedElementData element) {
        if (element instanceof ScalaClassData classData) {
            return Optional.of(classData.name());
        }
        if (element instanceof ScalaTypeData typeData) {
            return Optional.of(typeData.name());
        }
        return enclosingClassData(element).map(ScalaClassData::name);
    }

    Optional<ScalaClassData> enclosingClassData(ScalaAnnotatedElementData element) {
        if (element instanceof ScalaClassData classData) {
            return Optional.of(classData);
        }
        ScalaClassData known = declaringClasses.get(element);
        if (known != null) {
            return Optional.of(known);
        }
        // One not found yet may be of a classpath class that is read later
        Optional<ScalaClassData> found = findEnclosingClassData(element);
        found.ifPresent(classData -> declaringClasses.put(element, classData));
        return found;
    }

    private Optional<ScalaClassData> findEnclosingClassData(ScalaAnnotatedElementData element) {
        for (ScalaClassData classData : sourceClasses.values()) {
            if (ownsElement(classData, element)) {
                return Optional.of(classData);
            }
        }
        for (Optional<ScalaClassElement> cached : classpathElements.values()) {
            if (cached.isPresent()) {
                ScalaClassData data = cached.get().data();
                if (data != null && ownsElement(data, element)) {
                    return Optional.of(data);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Whether an element is read from a class file, and not declared by a source of the run.
     *
     * @param element The element
     * @return Whether its class was compiled before
     */
    boolean isReadFromClassFile(ScalaAnnotatedElementData element) {
        return originatingClassName(element).map(name -> !sourceClasses.containsKey(name)).orElse(false);
    }

    /**
     * The method or constructor a parameter is of, with its index among the parameters.
     *
     * @param parameter The parameter
     * @return The position, or empty if no class of the run or its classpath declares it
     */
    Optional<ParameterPosition> parameterPosition(ScalaParameterData parameter) {
        ParameterPosition known = parameterPositions.get(parameter);
        if (known != null) {
            return Optional.of(known);
        }
        Optional<ParameterPosition> found = findParameterPosition(parameter);
        found.ifPresent(position -> parameterPositions.put(parameter, position));
        return found;
    }

    /**
     * The name of a class as the Java language has it: a nested one is named after the class it
     * is declared in, as in {@code Outer.Inner}, and any other can have a {@code $} in its name.
     *
     * @param binaryName The name of the class file
     * @return The qualified name
     */
    String qualifiedName(String binaryName) {
        if (binaryName.indexOf('$') < 0) {
            return binaryName;
        }
        return sourceClassData(binaryName)
            .or(() -> classpathClassElement(binaryName).map(ScalaClassElement::classData))
            .map(classData -> overrideResolver.qualifiedName(classData.nativeType()))
            .orElse(binaryName);
    }

    private Optional<ParameterPosition> findParameterPosition(ScalaParameterData parameter) {
        return enclosingClassData(parameter).flatMap(classData -> Stream.of(
                classData.constructors().stream(),
                classData.methods().stream(),
                classData.properties().stream().flatMap(property -> Stream.of(property.readMethod(), property.writeMethod())))
            .flatMap(methods -> methods)
            .filter(Objects::nonNull)
            .flatMap(method -> IntStream.range(0, method.parameters().size())
                .filter(index -> sameDeclaration(method.parameters().get(index), parameter))
                .mapToObj(index -> new ParameterPosition(method, index)))
            .findFirst());
    }

    private boolean ownsElement(ScalaClassData classData, ScalaAnnotatedElementData element) {
        for (ScalaMethodData constructor : classData.constructors()) {
            if (ownsMethodElement(constructor, element)) {
                return true;
            }
        }
        for (ScalaMethodData method : classData.methods()) {
            if (ownsMethodElement(method, element)) {
                return true;
            }
        }
        for (ScalaFieldData field : classData.fields()) {
            if (sameDeclaration(field, element)) {
                return true;
            }
        }
        for (ScalaPropertyData property : classData.properties()) {
            if (ownsPropertyElement(property, element)) {
                return true;
            }
        }
        return false;
    }

    private boolean ownsMethodElement(ScalaMethodData method, ScalaAnnotatedElementData element) {
        if (sameDeclaration(method, element)) {
            return true;
        }
        for (ScalaParameterData parameter : method.parameters()) {
            if (sameDeclaration(parameter, element)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether two member records are the same declaration. The record itself, or a copy of it:
     * {@link ScalaTypeSubstitutor} makes a new record for every member of a parameterised class,
     * and keeps the native compiler object it was made from. Matching the record alone missed
     * every substituted member, so its declaring class -- and that class's type annotations --
     * was never found for it.
     */
    @SuppressWarnings("ReferenceEquality")
    private static boolean sameDeclaration(ScalaAnnotatedElementData candidate, ScalaAnnotatedElementData element) {
        return candidate == element
            || (candidate.getClass() == element.getClass()
                && candidate.nativeType() == element.nativeType()
                && candidate.name().equals(element.name()));
    }

    private boolean ownsPropertyElement(ScalaPropertyData property, ScalaAnnotatedElementData element) {
        return property == element
            || property.readMethod() == element
            || property.writeMethod() == element
            || property.field() == element
            || (property.readMethod() != null && ownsMethodElement(property.readMethod(), element))
            || (property.writeMethod() != null && ownsMethodElement(property.writeMethod(), element));
    }

    List<ScalaClassElement> sourceClassElementsEnclosedBy(String name) {
        List<ScalaClassData> enclosed = enclosedSourceClasses.get(name);
        if (enclosed == null || enclosed.isEmpty()) {
            return List.of();
        }
        return enclosed.stream()
            .map(classData -> sourceClassElement(classData.name()).orElseThrow())
            .toList();
    }

    int mutationVersion() {
        return annotationMetadataBuilder.mutationVersion();
    }

    @Override
    public Language getLanguage() {
        return Language.SCALA;
    }

    @Override
    public ScalaElementFactory getElementFactory() {
        return elementFactory;
    }

    @Override
    public ElementAnnotationMetadataFactory getElementAnnotationMetadataFactory() {
        return annotationMetadataFactory;
    }

    @Override
    public ExpressionCompilationContextFactory getExpressionCompilationContextFactory() {
        return expressionCompilationContextFactory;
    }

    @Override
    public AbstractAnnotationMetadataBuilder<?, ?> getAnnotationMetadataBuilder() {
        return annotationMetadataBuilder;
    }

    @Override
    public BeanDefinitionInjectionPointResolver getBeanDefinitionInjectionPointResolver() {
        return beanDefinitionInjectionPointResolver;
    }

    public ScalaAnnotationMetadataBuilder getScalaAnnotationMetadataBuilder() {
        return annotationMetadataBuilder;
    }

    /**
     * The element for a package, created once and shared.
     *
     * @param packageName The package name
     * @return The package element
     */
    ScalaPackageElement packageElement(String packageName) {
        return packageElements.computeIfAbsent(packageName, name -> new ScalaPackageElement(name, resolvePackageData(name), this));
    }

    private @Nullable ScalaPackageData resolvePackageData(String packageName) {
        ScalaPackageData sourcePackage = sourcePackages.get(packageName);
        if (sourcePackage == null) {
            sourcePackage = unchangedClasses.packageObject(packageName);
        }
        ScalaPackageData classpathPackage = resolvePackageFromClassFile(packageName);
        if (sourcePackage == null) {
            return classpathPackage;
        }
        if (classpathPackage == null || classpathPackage.annotations().isEmpty()) {
            return sourcePackage;
        }
        List<ScalaAnnotationData> merged = new ArrayList<>(classpathPackage.annotations().size() + sourcePackage.annotations().size());
        merged.addAll(classpathPackage.annotations());
        merged.addAll(sourcePackage.annotations());
        return new ScalaPackageData(packageName, merged, sourcePackage.nativeType());
    }

    private @Nullable ScalaPackageData resolvePackageFromClassFile(String packageName) {
        if (packageClassFileResolver == null) {
            return null;
        }
        String resourcePath = packageName.isEmpty()
            ? "package-info.class"
            : packageName.replace('.', '/') + "/package-info.class";
        byte @Nullable [] bytes = readClasspathResource(resourcePath);
        if (bytes == null) {
            return null;
        }
        return packageClassFileResolver.apply(packageName, bytes);
    }

    /**
     * A resource of the compilation, read through the processing classloader while it is open:
     * it holds the output directory and the whole classpath, so its answer is final, a missing
     * resource included. Searching every entry again after a miss reopened every jar of the
     * classpath, once for each package without a {@code package-info}. The entries are read
     * directly only once the loader is closed, or when it is not the plugin's own.
     */
    private byte @Nullable [] readClasspathResource(String resourcePath) {
        boolean loaderAnswers = !classLoaderClosed && classLoader instanceof ScalaProcessingClassLoader;
        try (InputStream stream = classLoader.getResourceAsStream(resourcePath)) {
            if (stream != null) {
                return stream.readAllBytes();
            }
        } catch (IOException ignored) {
            loaderAnswers = false;
        }
        if (loaderAnswers) {
            return null;
        }
        byte @Nullable [] fromOutput = readResourceFromEntry(outputDirectory, resourcePath);
        if (fromOutput != null) {
            return fromOutput;
        }
        for (File entry : classpath) {
            byte @Nullable [] fromEntry = readResourceFromEntry(entry, resourcePath);
            if (fromEntry != null) {
                return fromEntry;
            }
        }
        return null;
    }

    private static byte @Nullable [] readResourceFromEntry(File entry, String resourcePath) {
        if (entry.isDirectory()) {
            Path file = entry.toPath().resolve(resourcePath);
            if (Files.isRegularFile(file)) {
                try {
                    return Files.readAllBytes(file);
                } catch (IOException ignored) {
                    return null;
                }
            }
        } else if (entry.isFile()) {
            try (JarFile jar = new JarFile(entry)) {
                JarEntry jarEntry = jar.getJarEntry(resourcePath);
                if (jarEntry != null) {
                    try (InputStream stream = jar.getInputStream(jarEntry)) {
                        return stream.readAllBytes();
                    }
                }
            } catch (IOException ignored) {
                return null;
            }
        }
        return null;
    }

    @SuppressWarnings("ReferenceEquality")
    Optional<Element> declaringElementForPlaceholder(ScalaTypeData typeData) {
        Object nativeType = typeData.nativeType();
        if (nativeType == null) {
            return Optional.empty();
        }
        Element cached = placeholderDeclaringElements.get(nativeType);
        if (cached != null) {
            return Optional.of(cached);
        }
        for (ScalaClassData classData : sourceClasses.values()) {
            Optional<ScalaClassElement> classElement = sourceClassElement(classData.name());
            if (classElement.isPresent()) {
                Element found = findDeclaringElement(classElement.get(), classData, nativeType);
                if (found != null) {
                    placeholderDeclaringElements.put(nativeType, found);
                    return Optional.of(found);
                }
            }
        }
        for (Optional<ScalaClassElement> candidate : classpathElements.values()) {
            if (candidate.isPresent()) {
                ScalaClassElement classElement = candidate.get();
                ScalaClassData classData = classElement.data();
                if (classData != null) {
                    Element found = findDeclaringElement(classElement, classData, nativeType);
                    if (found != null) {
                        placeholderDeclaringElements.put(nativeType, found);
                        return Optional.of(found);
                    }
                }
            }
        }
        return Optional.empty();
    }

    @SuppressWarnings("ReferenceEquality")
    private static @Nullable Element findDeclaringElement(
        ScalaClassElement classElement,
        ScalaClassData classData,
        Object nativeType) {
        for (ScalaTypeData typeParameter : classData.typeParameters()) {
            if (typeParameter.nativeType() == nativeType) {
                return classElement;
            }
        }
        for (ScalaMethodData methodData : classData.methods()) {
            for (ScalaTypeData typeParameter : methodData.typeParameters()) {
                if (typeParameter.nativeType() == nativeType) {
                    return classElement.methodElement(methodData);
                }
            }
        }
        return null;
    }

    MutableAnnotationMetadata annotationMetadata(ScalaAnnotatedElementData element) {
        return elementAnnotationMetadata.computeIfAbsent(
            annotationMetadataKey(element),
            ignored -> annotationMetadataBuilder.buildMetadata(element)
        );
    }

    /**
     * The type of a member or parameter as read through one owning type. Micronaut Validation
     * marks the constrained elements of a field's type, and the property of the field, which is
     * another element, has to have the mark. So a type with an annotated type use is one element
     * for every lookup of the same declaration through the same owner. It is not shared further,
     * since one type model can stand for several declarations, as when an alias names it.
     *
     * <p>Read through a subclass, or through a read-only class, the type starts from the
     * annotations it has in the declaring type and keeps its own changes to itself, as
     * {@link #ownerScope} has it for the members.</p>
     *
     * @param declaringType The type which has the declaration
     * @param owner The type the declaration is read through
     * @param declaration The native type of the member or parameter
     * @param declared The type as declared
     * @param type The type to return an element for: the declared one, or that with the type
     *     variables of the declaring type bound
     * @return The type element
     */
    @SuppressWarnings("ReferenceEquality")
    ClassElement declaredType(ClassElement declaringType, ClassElement owner, @Nullable Object declaration, ScalaTypeData declared, ScalaTypeData type) {
        if (declaration == null || !hasAnnotatedTypeUse(type)) {
            return elementFactory.newClassElement(type);
        }
        if (owner instanceof ScalaClassElement scalaOwner && scalaOwner.isIsolated()) {
            return startingFrom(sharedType(declaringType.getName(), declaration, declared), type);
        }
        if (owner.getName().equals(declaringType.getName()) && type == declared) {
            return sharedType(owner.getName(), declaration, type);
        }
        // One declaration has several types when its owner has type parameters: the `T` of a
        // member is an `Int` read through `Box[Int]`, and a `Long` read through `Box[Long]`.
        return resolvedTypes.computeIfAbsent(owner.getName(), ignored -> new IdentityHashMap<>())
            .computeIfAbsent(declaration, ignored -> new HashMap<>())
            .computeIfAbsent(typeUseKey(type), ignored -> startingFrom(sharedType(declaringType.getName(), declaration, declared), type));
    }

    /**
     * What tells one use of a type from another: the type, its annotations, its arguments, the
     * declaration of a variable and the bounds of a wildcard.
     */
    private static List<Object> typeUseKey(ScalaTypeData type) {
        List<Object> key = new ArrayList<>();
        key.add(type.name());
        key.add(type.arrayDimensions());
        if (type.genericPlaceholder()) {
            // The symbol tells the `A` of one declaration from that of another
            key.add(String.valueOf(type.variableName()));
            key.add(Optional.ofNullable(type.nativeType()));
        }
        key.add(type.annotations());
        key.add(type.boundAnnotations());
        if (type.componentType() != null) {
            // Which has the arguments and the bounds of the array
            key.add(typeUseKey(type.componentType()));
            return key;
        }
        key.add(type.typeArguments().values().stream().map(ScalaVisitorContext::typeUseKey).toList());
        if (type.wildcard()) {
            // Named for its upper bound, which is `Object` for every `? >: Book`
            key.add(type.upperBounds().stream().map(ScalaVisitorContext::typeUseKey).toList());
            key.add(type.lowerBounds().stream().map(ScalaVisitorContext::typeUseKey).toList());
        }
        return key;
    }

    private ClassElement sharedType(String owner, Object declaration, ScalaTypeData type) {
        IdentityHashMap<Object, ClassElement> types = declaredTypes.computeIfAbsent(owner, ignored -> new IdentityHashMap<>());
        ClassElement element = types.get(declaration);
        if (element == null) {
            element = elementFactory.newClassElement(type);
            types.put(declaration, element);
        }
        return element;
    }

    private ClassElement startingFrom(ClassElement declared, ScalaTypeData type) {
        ClassElement element = elementFactory.newClassElement(type);
        if (element instanceof ScalaClassElement scalaElement && declared instanceof ScalaClassElement scalaDeclared) {
            scalaElement.startTypeUsesFrom(scalaDeclared);
        }
        return element;
    }

    /**
     * The annotations written on a use of a type, for the element of that use to change.
     *
     * @param type The type
     * @return The metadata, or {@code null} for a type without an annotated type use
     */
    OwnerScopedAnnotationMetadata.@Nullable Scope typeUseMetadata(ScalaTypeData type) {
        if (!hasAnnotatedTypeUse(type)) {
            return null;
        }
        return new OwnerScopedAnnotationMetadata.Scope(
            type.annotatedTypeUse() ? MutableAnnotationMetadata.of(annotationMetadata(type)) : new MutableAnnotationMetadata(),
            annotationMetadataBuilder
        );
    }

    /**
     * The metadata an array takes from its elements, which it has besides its own: all but
     * whether they can be null, which does not tell whether the array can.
     *
     * @param component The annotations of the type of the elements
     * @return A copy
     */
    MutableAnnotationMetadata withoutNullability(AnnotationMetadata component) {
        AnnotationMetadata remaining = MutableAnnotationMetadata.of(component);
        for (String nullability : List.of(AnnotationUtil.NULLABLE, AnnotationUtil.NON_NULL)) {
            // Annotations such as that of Micronaut Core have it as a stereotype
            for (String annotation : List.copyOf(remaining.getAnnotationNamesByStereotype(nullability))) {
                remaining = annotationMetadataBuilder.removeAnnotation(remaining, annotation);
            }
            remaining = annotationMetadataBuilder.removeAnnotation(remaining, nullability);
        }
        return MutableAnnotationMetadata.of(remaining);
    }

    /**
     * A copy of the metadata with more annotations. A repeatable annotation is added to those
     * which are there, and any other only when the metadata has none of its type.
     *
     * @param metadata The metadata
     * @param annotations The annotations to add
     * @return The copy
     */
    MutableAnnotationMetadata withAnnotations(AnnotationMetadata metadata, List<ScalaAnnotationData> annotations) {
        MutableAnnotationMetadata result = MutableAnnotationMetadata.of(metadata);
        for (ScalaAnnotationData annotation : annotations) {
            ScalaAnnotationTypeData annotationType = annotation.annotationType();
            boolean repeatable = annotationType != null && annotationType.repeatableContainerName() != null;
            if (!repeatable && result.hasDeclaredAnnotation(annotation.name())) {
                continue;
            }
            AnnotationMetadata added = annotationMetadataBuilder.buildMetadata(new ScalaTypeData(
                Object.class.getName(), false, 0, false, Map.of(), null, List.of(), List.of(annotation), true, null));
            if (repeatable) {
                added.getDeclaredAnnotationValuesByName(annotation.name()).forEach(value -> annotationMetadataBuilder.annotate(result, value));
            } else {
                AnnotationValue<?> value = added.getDeclaredAnnotation(annotation.name());
                if (value != null) {
                    annotationMetadataBuilder.annotate(result, value);
                }
            }
        }
        return result;
    }

    static boolean hasAnnotatedTypeUse(ScalaTypeData type) {
        if (type.annotatedTypeUse()) {
            return true;
        }
        // The elements of an array have its arguments: looking at both doubles the work for each level
        return type.componentType() != null
            ? hasAnnotatedTypeUse(type.componentType())
            : type.typeArguments().values().stream().anyMatch(ScalaVisitorContext::hasAnnotatedTypeUse);
    }

    /**
     * The metadata of an inherited member as read through the given owning type: the member's
     * shared metadata until a mutation which belongs to the owning type, and the owning type's
     * own copy from then on.
     *
     * @param owningTypeName The name of the type the member is read through
     * @param element The member
     * @return The scope, one per owning type and member
     */
    OwnerScopedAnnotationMetadata.Scope ownerScope(String owningTypeName, ScalaAnnotatedElementData element) {
        return ownerScopes.computeIfAbsent(owningTypeName, ignored -> new IdentityHashMap<>())
            .computeIfAbsent(
                annotationMetadataKey(element),
                ignored -> new OwnerScopedAnnotationMetadata.Scope(annotationMetadata(element), annotationMetadataBuilder)
            );
    }

    private Object annotationMetadataKey(ScalaAnnotatedElementData element) {
        // A classpath property can have annotations recovered from the class file that are
        // absent from its TASTy parameter symbol. Its metadata must be built from the merged
        // property data rather than reusing the parameter's earlier cache entry.
        if (element instanceof ScalaPropertyData) {
            return element;
        }
        if (element instanceof ScalaTypeData typeData && typeData.annotatedTypeUse()) {
            return typeData;
        }
        Object nativeType = element.nativeType();
        return nativeType == null ? element : nativeType;
    }

    /**
     * Loads a type named by an annotation member from the compilation classpath.
     *
     * @param name The type name
     * @return The type, or {@code null} when the classpath does not have it
     */
    @Nullable
    Class<?> loadClasspathType(String name) {
        try {
            return Class.forName(name, false, classLoader);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    ClassLoader getProcessingClassLoader() {
        return classLoader;
    }

    /**
     * Releases the classloader processing ran in, and with it every jar of the compilation
     * classpath it opened. Left to the garbage collector those stayed open for as long as
     * anything reachable -- a cached annotation type, a visitor instance -- still pointed into
     * the loader, which in a long-lived compiler daemon is indefinitely.
     */
    void close() {
        close(true);
    }

    /**
     * Ends the compilation's use of this context.
     *
     * @param releaseClassLoader Whether to close the processing classloader; not when something
     *     that outlives the compilation still runs code it defined
     */
    void close(boolean releaseClassLoader) {
        if (releaseClassLoader && classLoader instanceof ScalaProcessingClassLoader processingClassLoader) {
            classLoaderClosed = true;
            try {
                processingClassLoader.close();
            } catch (IOException e) {
                warningReporter.accept("micronaut-scala could not release the processing classloader: " + e.getMessage(), null);
            }
        }
    }

    ScalaAnnotationServices annotationServices() {
        return annotationServices;
    }

    TypeElementVisitor.VisitorKind getVisitorKind() {
        return visitorKind;
    }

    void setVisitorKind(TypeElementVisitor.VisitorKind visitorKind) {
        this.visitorKind = visitorKind;
    }

    /**
     * @param visitingTypes Whether the type element visitors are running, whose kind is known. The
     *                      visitors of bean elements which run later have none.
     */
    void setVisitingTypes(boolean visitingTypes) {
        this.visitingTypes = visitingTypes;
    }

    List<AbstractBeanDefinitionBuilder> getBeanElementBuilders() {
        List<AbstractBeanDefinitionBuilder> current = new ArrayList<>(beanDefinitionBuilders);
        beanDefinitionBuilders.clear();
        return current;
    }

    void addBeanDefinitionBuilder(ScalaBeanDefinitionBuilder beanDefinitionBuilder) {
        beanDefinitionBuilders.add(beanDefinitionBuilder);
    }

    @Override
    public BeanElementBuilder registerBean(ClassElement beanType, Element... originatingElements) {
        AbstractBeanDefinitionBuilder.requireOriginatingElements(beanType, originatingElements);
        // The bean belongs to the source of its first origin. The others are left out: Core keeps the
        // origins by name, so another method of the same name would take the place of the first.
        return new ScalaBeanDefinitionBuilder(
            originatingElements[0],
            beanType,
            annotationMetadataFactory,
            this
        );
    }

    @Override
    public BeanElementBuilder addAssociatedBean(Element originatingElement, ClassElement type) {
        return new ScalaBeanDefinitionBuilder(
            originatingElement,
            type,
            annotationMetadataFactory,
            this
        );
    }

    @Override
    public Optional<ClassElement> getClassElement(String name) {
        Optional<ScalaClassElement> sourceElement = sourceClassElement(name);
        if (sourceElement.isPresent()) {
            return Optional.of(sourceElement.get());
        }
        // A class the compiler does not know is not a class this compilation can see, which is
        // the answer javac's model gives as well. Loading it through a classloader instead
        // described it by Java's conventions, which a Scala class does not follow, and could
        // find a stale class file in the output directory from an earlier build.
        return classpathClassElement(name).map(ClassElement.class::cast);
    }

    /**
     * Whether the class named {@code from} is assignable to the class named {@code to},
     * computed once per pair for the compilation. The answer is a property of the two types,
     * and every element for either type would otherwise walk the same hierarchy again.
     *
     * @param from The assigning class name
     * @param to The assigned-to class name
     * @param compute Walks the hierarchy, the first time the pair is asked about
     * @return Whether it is assignable
     */
    boolean assignable(String from, String to, BooleanSupplier compute) {
        Map<String, Boolean> targets = assignability.computeIfAbsent(from, ignored -> new HashMap<>());
        Boolean known = targets.get(to);
        if (known == null) {
            known = compute.getAsBoolean();
            targets.put(to, known);
        }
        return known;
    }

    /**
     * A Scala class the compiler read from the classpath, modelled from the compiler's own
     * symbols rather than by loading it.
     *
     * <p>This is what an incremental build presents: the type was compiled in an earlier run
     * and the compiler reads it from TASTy, into the same symbols a source type has. Loading the
     * class instead described a case class by the tuple accessors it compiles to, because a
     * Scala accessor follows no convention a classloader can recognise. Only a Scala class
     * arrives this way; a Java one is still loaded, since the compiler's reading of a Java
     * class file skips the annotations on its parameters.</p>
     *
     * @param name The class name
     * @return The element, or empty when the compiler does not know the name as a Scala class
     */
    Optional<ScalaClassElement> classpathClassElement(String name) {
        return cachedElement(classpathElements, name, () -> {
            ScalaClassData classData = classpathClassResolver.apply(name);
            return classData == null
                ? Optional.empty()
                : Optional.of(elementFactory.newClassElementForData(classData));
        });
    }

    @Override
    @SuppressWarnings("ReferenceEquality")
    public Optional<ClassElement> getClassElement(String name, ElementAnnotationMetadataFactory annotationMetadataFactory) {
        if (annotationMetadataFactory == this.annotationMetadataFactory) {
            return getClassElement(name);
        }
        ScalaClassData source = sourceClasses.get(name);
        if (source != null) {
            return Optional.of(elementFactory.newClassElement(source, annotationMetadataFactory));
        }
        return classpathClassElement(name)
            .map(ScalaClassElement::data)
            .map(data -> elementFactory.newClassElement(data, annotationMetadataFactory));
    }

    /**
     * The classes of a package: the ones compiled here, then the ones the compilation classpath
     * has, as {@code JavaVisitorContext} lists both through {@code Elements.getPackageElement}.
     *
     * <p>{@code "*"} is every class, which is what {@code VisitorUtils.collectImportedElements}
     * and {@code VisitorContext.getClassElements(PackageElement)} ask for; matched as a
     * stereotype it matched nothing, so {@code @ClassImport(packages = ...)} imported nothing.
     * No stereotype at all is every class too, as in the Kotlin module.</p>
     *
     * @param aPackage The package name
     * @param stereotypes The stereotypes to filter by, or {@code "*"} for every class
     * @return The classes
     */
    @Override
    public ClassElement[] getClassElements(String aPackage, String... stereotypes) {
        boolean includeAll = stereotypes.length == 0 || Arrays.equals(stereotypes, new String[] {"*"});
        Map<String, ClassElement> classElements = new LinkedHashMap<>();
        for (ScalaClassData classData : sourceClasses.values()) {
            if (NameUtils.getPackageName(classData.name()).equals(aPackage)) {
                sourceClassElement(classData.name()).ifPresent(element -> classElements.put(element.getName(), element));
            }
        }
        // Of these, the listing of the classpath below has no objects
        unchangedClassElements(aPackage).forEach(element -> classElements.put(element.getName(), element));
        for (String className : classpathClassNames(aPackage)) {
            if (classElements.containsKey(className)) {
                continue;
            }
            try {
                getClassElement(className).ifPresent(element -> addWithNestedTypes(element, classElements));
            } catch (RuntimeException | LinkageError e) {
                // A class file the compiler cannot read is not a class of the package as far as
                // the compilation can tell; javac skips what it cannot complete the same way.
            }
        }
        return classElements.values().stream()
            .filter(classElement -> includeAll || Arrays.stream(stereotypes).anyMatch(classElement::hasStereotype))
            .toArray(ClassElement[]::new);
    }

    /**
     * A classpath class and, recursively, the classes nested in it, as
     * {@code JavaVisitorContext.populateClassElements} lists the member types of every class of
     * a package. A source class's nested classes are compiled here and listed with it already;
     * read from the classpath, only the top-level name is in the listing.
     *
     * @param element The class
     * @param classElements The classes listed so far, by name
     */
    private void addWithNestedTypes(ClassElement element, Map<String, ClassElement> classElements) {
        if (classElements.putIfAbsent(element.getName(), element) != null) {
            return;
        }
        addNestedTypes(element, classElements);
    }

    private void addNestedTypes(ClassElement element, Map<String, ClassElement> classElements) {
        for (ClassElement nested : element.getEnclosedElements(ElementQuery.of(ClassElement.class))) {
            addWithNestedTypes(nested, classElements);
        }
    }

    /**
     * The top-level classes the compilation classpath has in a package, read from the
     * directory and jar listings rather than by loading anything.
     *
     * <p>Only top-level names: a name with a {@code $} is a nested, anonymous or synthetic
     * class, or the module class of an {@code object}, none of which a package listing in
     * javac's model shows at the top level.</p>
     *
     * @param aPackage The package name
     * @return The binary class names
     */
    private List<String> classpathClassNames(String aPackage) {
        return classpathPackages.computeIfAbsent(aPackage, packageName -> {
            String directory = packageName.isEmpty() ? "" : packageName.replace('.', '/') + "/";
            Set<String> names = new LinkedHashSet<>();
            for (File entry : classpath) {
                if (entry.isDirectory()) {
                    File[] files = new File(entry, directory).listFiles();
                    if (files != null) {
                        Arrays.sort(files);
                        for (File file : files) {
                            addTopLevelClassName(packageName, file.getName(), names);
                        }
                    }
                } else if (entry.isFile()) {
                    try (JarFile jar = new JarFile(entry)) {
                        jar.stream()
                            .map(JarEntry::getName)
                            .filter(name -> name.startsWith(directory) && name.indexOf('/', directory.length()) < 0)
                            .sorted()
                            .forEach(name -> addTopLevelClassName(packageName, name.substring(directory.length()), names));
                    } catch (IOException e) {
                        // Not an archive; the compiler would not have read it either.
                    }
                }
            }
            return List.copyOf(names);
        });
    }

    private static void addTopLevelClassName(String packageName, String fileName, Set<String> names) {
        if (!fileName.endsWith(".class")) {
            return;
        }
        String simpleName = fileName.substring(0, fileName.length() - ".class".length());
        // `-` covers package-info and module-info, which are not classes of the package.
        if (simpleName.isEmpty() || simpleName.indexOf('$') >= 0 || simpleName.indexOf('-') >= 0) {
            return;
        }
        names.add(packageName.isEmpty() ? simpleName : packageName + "." + simpleName);
    }

    @Override
    public Map<String, String> getOptions() {
        return options;
    }

    @Override
    public void info(String message, @Nullable Element element) {
        infoReporter.accept(message, nativeTypeOf(element));
    }

    @Override
    public void info(String message) {
        infoReporter.accept(message, null);
    }

    /**
     * Reports an error, and fails the compilation by doing so.
     *
     * <p>It does not throw, which is the contract of the other three languages:
     * {@code JavaVisitorContext}, {@code GroovyVisitorContext} and {@code KotlinVisitorContext}
     * all print the message and return, and Micronaut's own visitors are written for that --
     * {@code VisitorUtils.collectImportedElements} fails for one missing class and continues
     * with the next. Throwing as well made every failure abandon the visitor's remaining work
     * and, once the engine caught the exception, reported the same message a second time.
     * Code that has to stop throws a {@link ProcessingException} instead, as core does.</p>
     *
     * @param message The message
     * @param element The element the error concerns, if any
     */
    @Override
    public void fail(String message, @Nullable Element element) {
        errorReporter.accept(message, nativeTypeOf(element));
    }

    /**
     * Reports an error without throwing; {@link #fail} under the name the engine uses for its
     * own diagnostics.
     *
     * @param message The message
     * @param element The element the error concerns, if any
     */
    void reportError(String message, @Nullable Element element) {
        fail(message, element);
    }

    /**
     * Reports an error against a native compiler object rather than an element, for the
     * metadata builder, which only has the extracted model in hand.
     *
     * @param message The message
     * @param nativeType The dotty tree or symbol to position the error at, if any
     */
    void reportErrorAt(String message, @Nullable Object nativeType) {
        errorReporter.accept(message, nativeType);
    }

    /**
     * Reports a warning against a native compiler object; see {@link #reportErrorAt}.
     *
     * @param message The message
     * @param nativeType The dotty tree or symbol to position the warning at, if any
     */
    void reportWarningAt(String message, @Nullable Object nativeType) {
        warningReporter.accept(message, nativeType);
    }

    @Override
    public void warn(String message, @Nullable Element element) {
        warningReporter.accept(message, nativeTypeOf(element));
    }

    /**
     * The element the caller blamed, reduced to the dotty tree or symbol it was built
     * from. That is the only thing the compiler can turn back into a source position.
     *
     * @param element The element, or {@code null}
     * @return The native type, or {@code null} when there is nothing to point at
     */
    private static @Nullable Object nativeTypeOf(@Nullable Element element) {
        return element == null ? null : element.getNativeType();
    }

    @Override
    public <T> Optional<T> get(CharSequence name, ArgumentConversionContext<T> conversionContext) {
        return attributes.get(name, conversionContext);
    }

    @Override
    public Set<String> names() {
        return attributes.names();
    }

    @Override
    public Collection<Object> values() {
        return attributes.values();
    }

    @Override
    public MutableConvertibleValues<Object> put(CharSequence key, @Nullable Object value) {
        attributes.put(key, value);
        return this;
    }

    @Override
    public MutableConvertibleValues<Object> remove(CharSequence key) {
        attributes.remove(key);
        return this;
    }

    @Override
    public MutableConvertibleValues<Object> clear() {
        attributes.clear();
        return this;
    }

    @Override
    public OutputStream visitClass(String classname, Element... originatingElements) throws IOException {
        Path file = outputDirectory.toPath().resolve(classname.replace('.', '/') + ".class");
        OutputStream outputStream = new ChangedClassOutputStream(file, () -> outputVisitor.visitClass(classname, originatingElements));
        ScalaGeneratedClass generatedClass = generatedClass(classname);
        generatedClass.addFile(file);
        if (originatingElements.length == 0) {
            generatedClass.addOrigin(null);
        }
        for (Element element : originatingElements) {
            generatedClass.addOrigin(declaredOriginOf(element));
        }
        return outputStream;
    }

    /**
     * The classes generated so far. Other files a visitor writes are not included: one of them can
     * describe classes of several sources, also of sources which are not part of this compilation.
     *
     * @return The generated classes
     */
    Collection<ScalaGeneratedClass> generatedClasses() {
        return Collections.unmodifiableCollection(generatedClasses.values());
    }

    /**
     * Declares which of its originating elements a generated class belongs to.
     *
     * @param classname The name of the generated class
     * @param owner     The element it belongs to
     */
    void setOwner(String classname, Element owner) {
        generatedClass(classname).setOwner(originOf(owner));
    }

    private ScalaGeneratedClass generatedClass(String classname) {
        return generatedClasses.computeIfAbsent(classname, name -> new ScalaGeneratedClass());
    }

    /**
     * The origin of a class written by a visitor. The elements an aggregating visitor names are only
     * the ones this compilation has: an incremental one can have a single contributor of a class
     * which describes many. An isolating visitor states that there is no more than the one it names.
     */
    private @Nullable Object declaredOriginOf(@Nullable Element element) {
        return visitingTypes && visitorKind == TypeElementVisitor.VisitorKind.ISOLATING ? originOf(element) : null;
    }

    private static @Nullable Object originOf(@Nullable Element element) {
        // A factory method can be inherited from a class in another source. The definition is
        // generated for the factory, so it belongs to the source of that one.
        return nativeTypeOf(element instanceof MemberElement member ? member.getOwningType() : element);
    }

    @Override
    public void visitServiceDescriptor(String type, String classname) {
        outputVisitor.visitServiceDescriptor(type, classname);
        // Core adds the name to the file of all services of the type, which outlives the class
        generatedClass(classname).addOrigin(null);
    }

    @Override
    public void visitServiceDescriptor(String type, String classname, Element originatingElement) {
        Path file = outputDirectory.toPath().resolve("META-INF/micronaut/" + type + "/" + classname);
        // As for a class: one which is there already is left as it is
        if (!isEmptyFile(file)) {
            outputVisitor.visitServiceDescriptor(type, classname, originatingElement);
        }
        ScalaGeneratedClass generatedClass = generatedClass(classname);
        generatedClass.addFile(file);
        generatedClass.addOrigin(declaredOriginOf(originatingElement));
    }

    private static boolean isEmptyFile(Path file) {
        try {
            return Files.isRegularFile(file) && Files.size(file) == 0;
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public Optional<GeneratedFile> visitMetaInfFile(String path, Element... originatingElements) {
        return outputVisitor.visitMetaInfFile(path, originatingElements);
    }

    @Override
    public Optional<GeneratedFile> visitGeneratedFile(String path) {
        return outputVisitor.visitGeneratedFile(path);
    }

    @Override
    public Optional<GeneratedFile> visitGeneratedFile(String path, Element... originatingElements) {
        return outputVisitor.visitGeneratedFile(path, originatingElements);
    }

    @Override
    public void finish() {
        outputVisitor.finish();
    }

    @Override
    public Map<String, Set<String>> getServiceEntries() {
        return outputVisitor.getServiceEntries();
    }

    @Override
    public Optional<Path> getClassesOutputPath() {
        return Optional.of(outputDirectory.toPath());
    }

    @Override
    public Iterable<URL> getClasspathResources(String path) {
        try {
            Enumeration<URL> resources = classLoader.getResources(path);
            return CollectionUtils.enumerationToIterable(resources);
        } catch (IOException e) {
            return Collections.emptyList();
        }
    }

    @Override
    public Optional<Path> getProjectDir() {
        Optional<Path> configured = get(MICRONAUT_PROCESSING_PROJECT_DIR, Path.class);
        if (configured.isPresent()) {
            return configured;
        }
        String optionDir = options.get(MICRONAUT_PROCESSING_PROJECT_DIR);
        if (optionDir != null && !optionDir.isBlank()) {
            Path resolved = Path.of(optionDir);
            put(MICRONAUT_PROCESSING_PROJECT_DIR, resolved);
            return Optional.of(resolved);
        }
        Path dir = outputDirectory.toPath().toAbsolutePath().normalize();
        while (dir != null) {
            Path fileName = dir.getFileName();
            if (fileName != null) {
                String name = fileName.toString();
                if ("build".equals(name) || "target".equals(name)) {
                    Path projectDir = dir.getParent();
                    if (projectDir != null) {
                        put(MICRONAUT_PROCESSING_PROJECT_DIR, projectDir);
                        return Optional.of(projectDir);
                    }
                }
            }
            dir = dir.getParent();
        }
        return Optional.empty();
    }

    /**
     * @param method The method or constructor declaring a parameter
     * @param index The index of the parameter
     */
    record ParameterPosition(ScalaMethodData method, int index) {
    }
}
