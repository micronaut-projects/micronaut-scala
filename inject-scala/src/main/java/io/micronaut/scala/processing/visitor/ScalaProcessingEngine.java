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

import io.micronaut.context.annotation.Mixin;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Requires.Sdk;
import io.micronaut.context.visitor.VisitorUtils;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Generated;
import io.micronaut.core.annotation.Vetoed;
import io.micronaut.core.io.service.ServiceDefinition;
import io.micronaut.core.io.service.SoftServiceLoader;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.version.VersionUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.processing.BeanDefinitionCreatorFactory;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.processing.definition.DefaultElementBeanDefinitionBuilderFactory;
import io.micronaut.inject.processing.definition.OutputObjectDef;
import io.micronaut.inject.visitor.BeanElementVisitor;
import io.micronaut.inject.visitor.TypeElementQuery;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.AbstractBeanDefinitionBuilder;
import io.micronaut.inject.writer.BeanDefinitionVisitor;
import io.micronaut.inject.writer.BeanDefinitionWriter;
import io.micronaut.inject.writer.ByteCodeWriterUtils;
import io.micronaut.sourcegen.model.ObjectDef;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Executes Micronaut's visitor and bean-definition pipeline for Scala compiler data.
 */
public final class ScalaProcessingEngine {

    private static final String MODULE_INSTANCE_FIELD = "MODULE$";
    /**
     * Where the lock every compilation in the JVM takes while it holds JVM-global state is kept.
     * A static field would not do: the plugin is loaded afresh for each compilation, so a
     * static is one lock per compilation, and two compilations running at once in one compiler
     * daemon -- which Gradle does -- would each hold their own. The system properties are the
     * one object the compilations share, and a {@link java.util.Properties} holds any object.
     */
    private static final String PROCESSING_LOCK_NAME = "micronaut.scala.processing.lock";
    private static final String MICRONAUT_INTROSPECTIONS_USE_CONTEXT_CLASSLOADER =
        "micronaut.introspections.use.context.classloader";
    /**
     * A retained bean element visitor's artifact, by class. Core retains its visitors for the
     * JVM, so these are kept for as long; reading one again later could find an upgrade written
     * over it since.
     */
    private static final Map<Class<?>, ProviderArtifact> RETAINED_ARTIFACTS = new ConcurrentHashMap<>();

    private final File outputDirectory;
    private final Collection<File> classpath;
    private final Map<String, String> options;
    private final Function<String, ScalaAnnotationTypeData> annotationTypeResolver;
    private final Function<String, ScalaClassData> classpathClassResolver;
    private final @Nullable BiFunction<String, byte[], @Nullable ScalaPackageData> packageClassFileResolver;
    private ScalaOverrideResolver overrideResolver = ScalaOverrideResolver.NONE;
    private Supplier<? extends Collection<String>> unchangedClasses = List::of;
    private Function<Object, @Nullable String> unchangedDocumentation = nativeType -> null;
    private Function<String, @Nullable ScalaPackageData> unchangedPackages = name -> null;
    private final BiConsumer<String, Object> infoReporter;
    private final BiConsumer<String, Object> warningReporter;
    private final BiConsumer<String, Object> errorReporter;
    private final Map<String, ScalaClassData> sourceClasses = new LinkedHashMap<>();
    private final Map<String, ScalaPackageData> sourcePackages = new LinkedHashMap<>();
    private final Map<Object, String> documentation = new IdentityHashMap<>();
    private final Set<String> generatedBeanDefinitions = new HashSet<>();
    private final IdentityHashMap<TypeElementVisitor<?, ?>, Set<String>> visitedTypes = new IdentityHashMap<>();
    private boolean typeVisitorsProcessed;
    private boolean beanDefinitionsProcessed;
    private boolean closed;
    private @Nullable ScalaVisitorContext visitorContext;

    /**
     * Runs Micronaut's Scala annotation processing pipeline for a compilation.
     *
     * @param outputDirectory The compiler class output directory
     * @param classpath The compilation classpath
     * @param options Micronaut processing options
     * @param annotationTypeResolver Resolves an annotation type by name, for annotations never
     *     seen on an extracted element
     * @param classpathClassResolver Resolves a Scala class the compiler read from the classpath
     *     by name, or {@code null} when the name is not one
     * @param infoReporter The info reporter
     * @param warningReporter The warning reporter
     * @param errorReporter The error reporter
     */
    public ScalaProcessingEngine(
        File outputDirectory,
        Collection<File> classpath,
        Map<String, String> options,
        Function<String, ScalaAnnotationTypeData> annotationTypeResolver,
        Function<String, ScalaClassData> classpathClassResolver,
        BiConsumer<String, Object> infoReporter,
        BiConsumer<String, Object> warningReporter,
        BiConsumer<String, Object> errorReporter) {
        this(
            outputDirectory,
            classpath,
            options,
            annotationTypeResolver,
            classpathClassResolver,
            null,
            infoReporter,
            warningReporter,
            errorReporter
        );
    }

    /**
     * Runs Micronaut's Scala annotation processing pipeline for a compilation.
     *
     * @param outputDirectory The compiler class output directory
     * @param classpath The compilation classpath
     * @param options Micronaut processing options
     * @param annotationTypeResolver Resolves an annotation type by name, for annotations never
     *     seen on an extracted element
     * @param classpathClassResolver Resolves a Scala class the compiler read from the classpath
     *     by name, or {@code null} when the name is not one
     * @param packageClassFileResolver Resolves package annotations from a {@code package-info.class}
     *     file on the classpath, or {@code null} when disabled
     * @param infoReporter The info reporter
     * @param warningReporter The warning reporter
     * @param errorReporter The error reporter
     */
    @SuppressWarnings("checkstyle:ParameterNumber")
    public ScalaProcessingEngine(
        File outputDirectory,
        Collection<File> classpath,
        Map<String, String> options,
        Function<String, ScalaAnnotationTypeData> annotationTypeResolver,
        Function<String, ScalaClassData> classpathClassResolver,
        @Nullable BiFunction<String, byte[], @Nullable ScalaPackageData> packageClassFileResolver,
        BiConsumer<String, Object> infoReporter,
        BiConsumer<String, Object> warningReporter,
        BiConsumer<String, Object> errorReporter) {
        this.outputDirectory = outputDirectory;
        this.classpath = List.copyOf(classpath);
        this.options = Map.copyOf(options);
        this.annotationTypeResolver = annotationTypeResolver;
        this.classpathClassResolver = classpathClassResolver;
        this.packageClassFileResolver = packageClassFileResolver;
        this.infoReporter = infoReporter;
        this.warningReporter = warningReporter;
        this.errorReporter = errorReporter;
    }

    /**
     * Sets what relates the methods a class inherits. Has to be called before anything is processed.
     *
     * @param overrideResolver The resolver
     */
    public void setOverrideResolver(ScalaOverrideResolver overrideResolver) {
        this.overrideResolver = overrideResolver;
    }

    /**
     * Sets the classes of the module which an incremental build does not compile again. Has to be
     * called before anything is processed.
     *
     * @param names The names of the classes
     * @param packages Finds the package object of a package, unless it is compiled now
     * @param documentation Finds the comment of a declaration of these by its native type
     */
    public void setUnchangedClasses(
        Supplier<? extends Collection<String>> names,
        Function<String, @Nullable ScalaPackageData> packages,
        Function<Object, @Nullable String> documentation) {
        this.unchangedPackages = packages;
        this.unchangedClasses = names;
        this.unchangedDocumentation = documentation;
    }

    /**
     * Adds classes observed by a Scala compiler phase.
     *
     * @param classData The classes
     */
    public void addClasses(Collection<ScalaClassData> classData) {
        for (ScalaClassData sourceClass : classData) {
            // Last extraction wins. Each compilation unit is extracted once, so a repeated name
            // means the model was re-extracted; keeping the first copy would pin the stale one.
            sourceClasses.put(sourceClass.name(), sourceClass);
        }
    }

    /**
     * Adds package objects observed by a Scala compiler phase.
     *
     * @param packageData The collected package objects
     */
    public void addPackages(Collection<ScalaPackageData> packageData) {
        for (ScalaPackageData sourcePackage : packageData) {
            sourcePackages.put(sourcePackage.name(), sourcePackage);
        }
    }

    /**
     * Adds the documentation comments found on a compilation unit's declarations.
     *
     * <p>Separate from {@link #addClasses} because a comment is not part of the tree it
     * documents: the compiler keeps them in a side table keyed by symbol, so they are
     * collected alongside the model rather than inside it.</p>
     *
     * @param comments The raw comments, keyed by the native compiler object they document
     */
    public void addDocumentation(Map<Object, String> comments) {
        documentation.putAll(comments);
    }

    /**
     * Processes type element visitors once all source classes have been collected.
     */
    public void processTypeVisitors() {
        if (typeVisitorsProcessed || closed) {
            return;
        }
        typeVisitorsProcessed = true;
        ScalaVisitorContext context = visitorContext();
        synchronized (processingLock()) {
            withMicronautOptionsAsSystemProperties(() ->
                withProcessingClassLoader(context, () -> processTypeVisitors(context)));
        }
    }

    /**
     * The lock held while processing sets JVM-global state: the `micronaut.*` options and the
     * context-class-loader switches are system properties, and core keeps the writer's state
     * in statics. Two compilations processing at once in one JVM interleaved their changes --
     * one restored a property the other was still relying on, and core stopped loading through
     * that compilation's class loader halfway through it. Processing is serialised across
     * compilations instead; compiling itself still runs in parallel.
     *
     * <p>The lock cannot be a static field: the plugin is loaded afresh for every compilation,
     * so a static would be one lock per compilation. It is the interned lock name, the one
     * object of that name in the JVM whichever class loader asks for it. It used to be an
     * {@code Object} stored as a system property, and {@code Properties} is a {@code String}
     * to {@code String} map by contract: Zinc reads the system properties as one while
     * setting up the next compilation in the same daemon, cast the lock to a {@code String}
     * and failed that compilation with a {@code ClassCastException}.</p>
     */
    @SuppressWarnings("StringIntern")
    static Object processingLock() {
        return PROCESSING_LOCK_NAME.intern();
    }

    private void processTypeVisitors(ScalaVisitorContext context) {
        List<LoadedScalaVisitor> loadedVisitors = loadTypeElementVisitors(context);
        context.setVisitingTypes(true);
        for (LoadedScalaVisitor loadedVisitor : loadedVisitors) {
            context.setVisitorKind(loadedVisitor.getVisitor().getVisitorKind());
            try {
                loadedVisitor.getVisitor().start(context);
            } catch (ProcessingException e) {
                reportProcessingException(e);
            } catch (Throwable e) {
                // Reported, not thrown. `fail` throws, and throwing here escapes the loop so
                // no later visitor is even started -- and the caller that catches the
                // ProcessingException reports the same message again. inject-java reports
                // without throwing and carries on.
                context.reportError("Error initializing type visitor [" + loadedVisitor.getVisitor() + "]: " + exceptionMessage(e), null);
            }
        }
        // Class-major, as `TypeElementVisitorProcessor` is. Visitor-major dispatch gives
        // classes A, B and visitors high, low the order `high:A, high:B, low:A, low:B` where
        // Java produces `high:A, low:A, high:B, low:B`, which changes what an aggregating
        // visitor accumulating per-class state sees.
        List<LoadedScalaVisitor> aggregatingVisitors = loadedVisitors.stream().filter(LoadedScalaVisitor::isAggregating).toList();
        List<ClassElement> unchanged = aggregatingVisitors.isEmpty() ? List.of() : unchangedClasses(context);
        applyMixins(context, unchanged);
        List<ClassElement> classElements = classElementsToVisit(context);
        // Imported first: what an import adds to a class is there for the visitors, wherever it is
        Set<String> visited = classElements.stream().map(ClassElement::getName).collect(Collectors.toSet());
        List<ClassElement> others = withImportedElements(unchanged, context).stream()
            .filter(element -> !visited.contains(element.getName())).toList();
        visitClasses(classElements, loadedVisitors, context);
        // What these write describes the whole module, so they see all of it, as they do in an
        // incremental compilation of Java: the build processes its other classes again from their
        // class files. The visitors which write for one class at a time have no need of them
        visitClasses(others, aggregatingVisitors, context);
        // A Scala compilation is a single round: nothing a visitor generates as source is compiled
        // by this compiler. Every visitor ends the round before any of them ends the compilation,
        // and does that before any of them finishes, as the other compilers do. The beans registered
        // on the way are written with the bean definitions, in the next phase.
        endVisitors(loadedVisitors, context, "finishing the round of", TypeElementVisitor::finishRound);
        endVisitors(loadedVisitors, context, "finishing the compilation of", TypeElementVisitor::finishCompilation);
        endVisitors(loadedVisitors, context, "finalizing", TypeElementVisitor::finish);
        context.setVisitorKind(TypeElementVisitor.VisitorKind.ISOLATING);
        context.setVisitingTypes(false);
    }

    /**
     * The classes of the module which are not compiled now.
     */
    private List<ClassElement> unchangedClasses(ScalaVisitorContext context) {
        List<ClassElement> classElements = new ArrayList<>();
        for (String name : unchangedClasses.get()) {
            if (sourceClasses.containsKey(name)) {
                continue;
            }
            try {
                context.getClassElement(name).ifPresent(classElements::add);
            } catch (Exception e) {
                // It refers to what a source compiled now no longer has. The build compiles its
                // source again after this one, and the visitors see it then
            }
        }
        return classElements;
    }

    private void visitClasses(List<ClassElement> classElements, List<LoadedScalaVisitor> loadedVisitors, ScalaVisitorContext context) {
        for (ClassElement classElement : classElements) {
            AnnotationMetadata classMetadata = classElement.getAnnotationMetadata();
            for (LoadedScalaVisitor loadedVisitor : loadedVisitors) {
                if (!loadedVisitor.matchesClass(classMetadata)) {
                    continue;
                }
                context.setVisitorKind(loadedVisitor.getVisitor().getVisitorKind());
                try {
                    visitClass(loadedVisitor, classElement, loadedVisitor.getVisitor().query(), context);
                } catch (ProcessingException e) {
                    reportProcessingException(e);
                } catch (RuntimeException e) {
                    // A visitor that throws anything else used to escape as a compiler crash
                    // rather than a diagnostic naming the class it was visiting.
                    context.reportError("Error visiting [" + classElement.getName() + "] with ["
                        + loadedVisitor.getVisitor() + "]: " + exceptionMessage(e), classElement);
                }
            }
        }
    }

    private void endVisitors(
        List<LoadedScalaVisitor> loadedVisitors,
        ScalaVisitorContext context,
        String action,
        BiConsumer<TypeElementVisitor<?, ?>, VisitorContext> end) {
        for (LoadedScalaVisitor loadedVisitor : loadedVisitors) {
            TypeElementVisitor<?, ?> visitor = loadedVisitor.getVisitor();
            context.setVisitorKind(visitor.getVisitorKind());
            try {
                end.accept(visitor, context);
            } catch (ProcessingException e) {
                reportProcessingException(e);
            } catch (Throwable e) {
                // See the start() loop: reported rather than thrown so the remaining
                // visitors still get to finish.
                context.reportError("Error " + action + " type visitor [" + visitor + "]: " + exceptionMessage(e), null);
            }
        }
    }

    /**
     * The classes the visitors run over: every collected source class, followed by the ones
     * {@code @ClassImport} names that are not source classes themselves.
     *
     * <p>An imported type is not compiled here -- it is a third-party model or a generated class
     * that nobody can annotate -- so nothing would ever visit it if the list were only what the
     * compiler handed us. {@code TypeElementVisitorProcessor} extends its own round the same way,
     * and {@link VisitorUtils#collectImportedElements} is what marks each imported element with
     * {@code @ImportedClass} and applies the annotations the import asked for. Without that mark
     * the introspection writer has no originating element and no target package to write to.</p>
     *
     * <p>A type can be imported by several importers, or be imported and compiled at once, so the
     * names already queued are what decides whether an import adds anything.</p>
     *
     * @param context The visitor context
     * @return The class elements to process, source classes first
     */
    private List<ClassElement> classElementsToVisit(ScalaVisitorContext context) {
        var classElements = new ArrayList<ClassElement>();
        var names = new HashSet<String>();
        for (ScalaClassData classData : classSnapshot()) {
            if (!names.add(classData.name())) {
                continue;
            }
            Optional<ScalaClassElement> resolved = context.sourceClassElement(classData.name());
            if (resolved.isEmpty()) {
                // Was `orElseThrow()`, which crashed the compiler with a bare
                // NoSuchElementException naming nothing.
                context.reportError("No source element for [" + classData.name() + "]; it was collected but cannot be resolved", null);
                continue;
            }
            classElements.add(resolved.get());
        }
        return withImportedElements(classElements, context);
    }

    private List<ClassElement> withImportedElements(List<ClassElement> importers, ScalaVisitorContext context) {
        var classElements = new ArrayList<>(importers);
        var names = new HashSet<String>();
        importers.forEach(importer -> names.add(importer.getName()));
        for (ClassElement classElement : importers) {
            for (ClassElement imported : VisitorUtils.collectImportedElements(classElement, context)) {
                if (names.add(imported.getName())) {
                    classElements.add(imported);
                }
            }
        }
        return classElements;
    }

    /**
     * Copies each mixin's annotations onto the type it targets, before anything reads them.
     *
     * <p>A mixin is a separate declaration that annotates a type its author does not own, so the
     * annotations have to be in place before the visitors run -- afterwards is too late, the
     * introspection or bean definition has already been written from metadata that never had
     * them. Java gets the ordering from a separate annotation processor,
     * {@code MixinVisitorProcessor}, which claims {@code @Mixin} and runs its round first; here
     * there is one pass, so the step is explicit.</p>
     *
     * @param context The visitor context
     * @param unchanged The classes of the module which are not compiled now
     */
    private void applyMixins(ScalaVisitorContext context, List<ClassElement> unchanged) {
        List<ClassElement> mixins = new ArrayList<>();
        for (ScalaClassData classData : classSnapshot()) {
            context.sourceClassElement(classData.name()).ifPresent(mixins::add);
        }
        mixins.addAll(unchanged);
        for (ClassElement mixin : mixins) {
            AnnotationValue<Mixin> mixinAnnotation = mixin.getAnnotation(Mixin.class);
            if (mixinAnnotation == null) {
                continue;
            }
            String target = mixinAnnotation.stringValue("target").orElse(mixinAnnotation.stringValue().orElse(null));
            if (target == null || Object.class.getName().equals(target)) {
                continue;
            }
            ClassElement mixinTarget = context.getClassElement(target).orElse(null);
            if (mixinTarget == null) {
                context.warn("Cannot access class: " + target, mixin);
                continue;
            }
            try {
                VisitorUtils.applyMixin(mixinAnnotation, mixin, mixinTarget, context);
            } catch (ProcessingException e) {
                reportProcessingException(e);
            } catch (RuntimeException e) {
                context.reportError("Error applying mixin [" + mixin.getName() + "] to ["
                    + target + "]: " + exceptionMessage(e), mixin);
            }
        }
    }

    /**
     * Generates bean definitions for collected source classes.
     */
    public void processBeanDefinitions() {
        if (beanDefinitionsProcessed || closed) {
            return;
        }
        beanDefinitionsProcessed = true;
        // Generating definitions without having run the visitors produces beans with no
        // AOP, no introspections, no validation and no user visitors, and reports nothing.
        // Keeping the ordering invariant here rather than in the caller means no future
        // change to the phase wiring can violate it. processTypeVisitors() is idempotent.
        processTypeVisitors();
        ScalaVisitorContext context = visitorContext();
        synchronized (processingLock()) {
            // With the options as system properties, as for the visitors: inject-java's
            // BeanDefinitionInjectProcessor keeps them in place "until the bean element
            // visitors are finished", and both the bean element visitors and core's writers
            // read `micronaut.*` switches from there.
            withMicronautOptionsAsSystemProperties(() -> {
                try {
                    withProcessingClassLoader(context, () -> generateBeanDefinitions(context));
                } finally {
                    // Always, even if generation threw. Service descriptors are written here, and a
                    // definition on disk without its descriptor is a bean the runtime cannot see.
                    try {
                        context.finish();
                    } finally {
                        // Even if writing them threw: close() leaves this to here once the
                        // definitions were processed, so nothing else would clear core's caches.
                        BeanDefinitionWriter.finish();
                    }
                }
            });
        }
    }

    /**
     * Ends processing for the compilation run and releases what it holds open. Nothing is
     * processed after this.
     */
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        ScalaVisitorContext context = visitorContext;
        // Under the lock, as processing is: the state cleared here is JVM-global, and another
        // compilation that took the lock when this one's visitors released it is using it.
        synchronized (processingLock()) {
            if (!beanDefinitionsProcessed) {
                // Core's caches are static, so they outlive the compilation unless something clears
                // them: generating the bean definitions does, and a run whose errors stopped it
                // before that left the annotation defaults of every type it had read in place for
                // the next compilation in the same JVM -- a daemon, an IDE, a test suite. javac's
                // BeanDefinitionInjectProcessor clears them in its final round, which runs whether
                // or not an earlier round reported errors.
                BeanDefinitionWriter.finish();
            }
            if (context != null) {
                CoreAnnotationTypeRegistry.forgetTypesLoadedBy(context.getProcessingClassLoader());
            }
        }
        if (context != null) {
            // Not the loader a bean element visitor core keeps came from: core reads its bean
            // element visitors once, into a static list, and runs those instances for every
            // compilation in the JVM after this one.
            context.close(!(beanDefinitionsProcessed && definesBeanElementVisitor(context.getProcessingClassLoader())));
        }
    }

    private static boolean definesBeanElementVisitor(ClassLoader loader) {
        for (BeanElementVisitor<?> visitor : BeanElementVisitor.VISITORS) {
            for (ClassLoader current = visitor.getClass().getClassLoader(); current != null; current = current.getParent()) {
                if (current == loader) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Reports a bean element visitor of this compilation's classpath that core will not run.
     *
     * <p>{@code BeanElementVisitor.VISITORS} is a static final list, read once from whichever
     * classloader is current when it is first used and kept for every compilation after. javac
     * loads core afresh with the processors of each compilation, so it reads them for each.
     * Here core is loaded with the plugin, and a compiler daemon keeps the plugin's classloader:
     * a later compilation with a bean element visitor of its own cannot have it run, and before
     * this nothing said so.</p>
     */
    private void reportBeanElementVisitorsNotLoaded(ScalaVisitorContext context) {
        for (String name : beanElementVisitorsNotRun(BeanElementVisitor.VISITORS, context.getProcessingClassLoader())) {
            warningReporter.accept("micronaut-scala cannot run the bean element visitor " + name
                + " on the compilation classpath: Micronaut reads its bean element visitors once for the JVM, and"
                + " an earlier compilation in this one read them without it, or with another version of it."
                + " Restart the compiler daemon to run it.", null);
        }
    }

    /**
     * The enabled bean element visitors a classloader provides that are not among those core
     * retained.
     *
     * <p>A provider is core's when it is the class core retained, or the same artifact read
     * again: each compilation has a classloader of its own, so a later compilation with the same
     * visitor jar has another class of the same name, and core runs the same implementation.
     * The same artifact is the same class name from the same location -- the jar or directory of
     * its code source -- with the same class file bytes. The bytes count because an upgrade can
     * be written over the same path; a retained provider's are read once, the first time it is
     * seen, and kept. A change confined to the provider's helper classes is not detected.</p>
     *
     * <p>Nothing is constructed for a provider core retained: its class is resolved without
     * initialising it, and only a provider that will not run is constructed, to ask whether it
     * is enabled, with anything it throws taken as core takes it -- as a provider that does not
     * run.</p>
     *
     * @param retained The visitors core runs
     * @param loader The compilation's classloader
     * @return The class names of the visitors that will not run
     */
    static List<String> beanElementVisitorsNotRun(List<? extends BeanElementVisitor<?>> retained, ClassLoader loader) {
        Set<Class<?>> retainedClasses = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<ProviderArtifact> retainedArtifacts = new HashSet<>();
        for (BeanElementVisitor<?> visitor : retained) {
            retainedClasses.add(visitor.getClass());
            ProviderArtifact artifact = RETAINED_ARTIFACTS.computeIfAbsent(visitor.getClass(), ProviderArtifact::of);
            if (artifact != null) {
                retainedArtifacts.add(artifact);
            }
        }
        List<String> notRun = new ArrayList<>();
        for (String name : providerNames(loader)) {
            Class<?> provider;
            try {
                provider = Class.forName(name, false, loader);
            } catch (ClassNotFoundException | LinkageError e) {
                // One that cannot be loaded would not have run either.
                continue;
            }
            if (!BeanElementVisitor.class.isAssignableFrom(provider)
                || retainedClasses.contains(provider)
                || retainedArtifacts.contains(ProviderArtifact.of(provider))) {
                continue;
            }
            try {
                if (((BeanElementVisitor<?>) provider.getDeclaredConstructor().newInstance()).isEnabled()) {
                    notRun.add(name);
                }
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable e) {
                // Core skips a provider it cannot construct, so this one would not have run either.
            }
        }
        return notRun;
    }

    /**
     * The {@code BeanElementVisitor} provider names of a classloader, found as core finds the
     * ones it loads: {@link SoftServiceLoader} reads {@code META-INF/services} files and the
     * entries under {@code META-INF/micronaut/<service>/}, and reads a jar afresh rather than
     * through the JDK's cache of opened jars, which answers for a jar replaced at the same path
     * with what it read before. Iterating its definitions resolves each class without
     * initialising it, and constructs nothing.
     *
     * @param loader The classloader
     * @return The provider class names
     */
    private static Set<String> providerNames(ClassLoader loader) {
        Set<String> names = new LinkedHashSet<>();
        try {
            for (ServiceDefinition<BeanElementVisitor> definition : SoftServiceLoader.load(BeanElementVisitor.class, loader).disableFork()) {
                names.add(definition.getName());
            }
        } catch (ServiceConfigurationError e) {
            // Nothing that can be read is reported.
        }
        return names;
    }

    private void generateBeanDefinitions(ScalaVisitorContext context) {
        startBeanElementVisitors(context);
        for (ClassElement classElement : classElementsToVisit(context)) {
            if (classElement.getName().endsWith(BeanDefinitionVisitor.PROXY_SUFFIX)) {
                continue;
            }
            if (classElement.hasAnnotation(Vetoed.class) || classElement.hasAnnotation(Generated.class)) {
                continue;
            }
            try {
                DefaultElementBeanDefinitionBuilderFactory beanDefinitionBuilderFactory = new DefaultElementBeanDefinitionBuilderFactory(context);
                String suppressedDefinition = classElement instanceof ScalaClassElement scalaClassElement
                    && scalaClassElement.classData() != null
                    ? scalaObjectSelfDefinitionName(scalaClassElement.classData()) : null;
                for (OutputObjectDef outputObjectDef : BeanDefinitionCreatorFactory.produce(classElement, beanDefinitionBuilderFactory, context)) {
                    if (outputObjectDef.objectDef().getName().equals(suppressedDefinition)) {
                        continue;
                    }
                    if (generatedBeanDefinitions.add(outputObjectDef.objectDef().getName())) {
                        writeBeanDefinition(outputObjectDef, context);
                    }
                }
            } catch (ProcessingException e) {
                reportProcessingException(e);
            } catch (IOException e) {
                context.fail("Unexpected error writing bean definition: " + exceptionMessage(e), classElement);
            }
        }
        finishBeanElementVisitors(context);
        writeBeanDefinitionBuilders(context);
    }

    private void writeBeanDefinitionBuilders(ScalaVisitorContext context) {
        List<AbstractBeanDefinitionBuilder> builders = context.getBeanElementBuilders();
        if (builders.isEmpty()) {
            return;
        }
        DefaultElementBeanDefinitionBuilderFactory beanDefinitionBuilderFactory = new DefaultElementBeanDefinitionBuilderFactory(context);
        try {
            for (OutputObjectDef outputObjectDef : AbstractBeanDefinitionBuilder.build(builders, beanDefinitionBuilderFactory)) {
                if (generatedBeanDefinitions.add(outputObjectDef.objectDef().getName())) {
                    writeBeanDefinition(outputObjectDef, context);
                }
            }
        } catch (IOException e) {
            context.fail("Unexpected error writing bean definition: " + exceptionMessage(e), null);
        }
    }

    /**
     * The classes generated so far, each with what it was generated for, so that the compiler can
     * tell the build tool which source they belong to.
     *
     * @return The generated classes
     */
    public Collection<ScalaGeneratedClass> generatedClasses() {
        ScalaVisitorContext context = visitorContext;
        return context == null ? List.of() : context.generatedClasses();
    }

    private void writeBeanDefinition(OutputObjectDef outputObjectDef, ScalaVisitorContext context) throws IOException {
        ObjectDef objectDef = outputObjectDef.objectDef();
        Element[] originating = outputObjectDef.originatingElements().getOriginatingElements();
        if (outputObjectDef.serviceClass() != null) {
            if (originating.length == 0) {
                throw new IllegalStateException(
                    "No originating element for generated class [" + objectDef.getName() + "]");
            }
            context.visitServiceDescriptor(outputObjectDef.serviceClass(), objectDef.getName(), originating[0]);
        }
        try (var outputStream = context.visitClass(objectDef.getName(), originating)) {
            outputStream.write(ByteCodeWriterUtils.writeByteCode(objectDef, context));
        }
        if (originating.length > 0) {
            // The bean or its factory. The others are types it depends on, such as a superclass, and
            // it has to outlive a change of those: only its own source has it written again.
            context.setOwner(objectDef.getName(), originating[0]);
        }
    }

    private ScalaVisitorContext visitorContext() {
        ScalaVisitorContext context = visitorContext;
        if (context == null) {
            context = new ScalaVisitorContext(
                outputDirectory,
                sourceClasses.values(),
                sourcePackages.values(),
                classpath,
                options,
                annotationTypeResolver,
                classpathClassResolver,
                packageClassFileResolver,
                documentation,
                unchangedDocumentation,
                unchangedPackages,
                infoReporter,
                warningReporter,
                errorReporter
            );
            context.setOverrideResolver(overrideResolver);
            visitorContext = context;
        }
        return context;
    }

    private void visitClass(
        LoadedScalaVisitor loadedVisitor,
        ClassElement classElement,
        TypeElementQuery query,
        ScalaVisitorContext context) {
        if (!visitedTypes.computeIfAbsent(loadedVisitor.getVisitor(), ignored -> new HashSet<>()).add(classElement.getName())) {
            return;
        }
        try {
            loadedVisitor.getVisitor().visitClass(classElement, context);
        } catch (Exception e) {
            // ProcessingException is a RuntimeException and needs no separate clause.
            throw processingException(classElement, e);
        }
        if (query.includesConstructors()) {
            for (ConstructorElement constructorElement : classElement.getEnclosedElements(ElementQuery.CONSTRUCTORS)) {
                if (loadedVisitor.matchesElement(constructorElement.getAnnotationMetadata())) {
                    try {
                        loadedVisitor.getVisitor().visitConstructor(constructorElement, context);
                    } catch (Exception e) {
                        // ProcessingException is a RuntimeException and needs no separate clause.
                        throw processingException(constructorElement, e);
                    }
                }
            }
        }
        if (query.includesFields() || query.includesEnumConstants() || query.includesMethods()) {
            ElementQuery<? extends MemberElement> memberQuery;
            boolean includesFields = query.includesFields() || query.includesEnumConstants();
            if (includesFields && query.includesMethods()) {
                memberQuery = ElementQuery.ALL_FIELD_AND_METHODS;
            } else if (includesFields) {
                memberQuery = ElementQuery.ALL_FIELDS;
            } else {
                memberQuery = ElementQuery.ALL_METHODS;
            }
            if (query.includesEnumConstants()) {
                memberQuery = memberQuery.includeEnumConstants();
            }
            for (MemberElement memberElement : classElement.getEnclosedElements(memberQuery)) {
                if (!loadedVisitor.matchesElement(memberElement.getAnnotationMetadata())) {
                    continue;
                }
                try {
                    if (memberElement instanceof EnumConstantElement enumConstantElement) {
                        if (query.includesEnumConstants()) {
                            loadedVisitor.getVisitor().visitEnumConstant(enumConstantElement, context);
                        }
                    } else if (memberElement instanceof FieldElement fieldElement) {
                        if (query.includesFields()) {
                            loadedVisitor.getVisitor().visitField(fieldElement, context);
                        }
                    } else if (memberElement instanceof MethodElement methodElement) {
                        loadedVisitor.getVisitor().visitMethod(methodElement, context);
                    }
                } catch (Exception e) {
                    // ProcessingException is a RuntimeException and needs no separate clause.
                    throw processingException(memberElement, e);
                }
            }
        }
    }

    /**
     * The definition Micronaut would generate for a Scala {@code object}'s own class, which
     * must not be written.
     *
     * <p>An {@code object} compiles to a class with a private constructor and a public
     * static {@code MODULE$} holding the one instance, so it is modelled as a factory
     * producing that field. {@code DeclaredBeanElementCreator} always emits the factory
     * class's own bean definition too, and here that definition has the same bean type as
     * the produced one and would be constructed through the private constructor -- so
     * resolving the bean fails with {@code NonUniqueBeanException}. Only the {@code MODULE$}
     * instance is a bean.
     *
     * @param classData The class
     * @return The definition name to suppress, or {@code null} for an ordinary class
     */
    private static @Nullable String scalaObjectSelfDefinitionName(ScalaClassData classData) {
        boolean isModuleClass = classData.name().endsWith("$")
            && classData.fields().stream().anyMatch(field -> MODULE_INSTANCE_FIELD.equals(field.name()));
        if (!isModuleClass) {
            return null;
        }
        return NameUtils.getPackageName(classData.name())
            + ".$" + NameUtils.getSimpleName(classData.name()) + BeanDefinitionWriter.CLASS_SUFFIX;
    }

    private void reportProcessingException(ProcessingException exception) {
        String message = exception.getMessage();
        Object originatingElement = exception.getOriginatingElement();
        if (message != null && !message.isBlank()) {
            errorReporter.accept(message, originatingElement);
        } else {
            errorReporter.accept(processingExceptionMessage(exception), originatingElement);
        }
    }

    private List<LoadedScalaVisitor> loadTypeElementVisitors(ScalaVisitorContext context) {
        Map<String, TypeElementVisitor<?, ?>> visitors = new LinkedHashMap<>(10);
        for (ServiceDefinition<TypeElementVisitor> definition : SoftServiceLoader.load(TypeElementVisitor.class, context.getProcessingClassLoader())) {
            if (!definition.isPresent()) {
                continue;
            }
            TypeElementVisitor<?, ?> visitor;
            try {
                visitor = definition.load();
            } catch (Throwable e) {
                warningReporter.accept("TypeElementVisitor [" + definition.getName() + "] will be ignored due to loading error: " + exceptionMessage(e), null);
                continue;
            }
            if (visitor == null || !visitor.isEnabled() || !meetsRequires(visitor)) {
                continue;
            }
            visitors.put(definition.getName(), visitor);
        }
        List<LoadedScalaVisitor> loadedVisitors = new ArrayList<>(visitors.size());
        for (TypeElementVisitor<?, ?> visitor : visitors.values()) {
            try {
                loadedVisitors.add(new LoadedScalaVisitor(visitor));
            } catch (TypeNotPresentException | NoClassDefFoundError ignored) {
                // The visitor references annotations that are not available on this compilation classpath.
            }
        }
        OrderUtil.reverseSort(loadedVisitors);
        return loadedVisitors;
    }

    private boolean meetsRequires(TypeElementVisitor<?, ?> visitor) {
        Requires requires = visitor.getClass().getAnnotation(Requires.class);
        if (requires == null || requires.sdk() != Sdk.MICRONAUT) {
            return true;
        }
        String version = requires.version();
        if (StringUtils.isEmpty(version) || VersionUtils.isAtLeastMicronautVersion(version)) {
            return true;
        }
        warningReporter.accept("TypeElementVisitor [" + visitor.getClass().getName() + "] will be ignored because Micronaut version [" + VersionUtils.MICRONAUT_VERSION + "] must be at least " + version, null);
        return false;
    }

    /**
     * A stable snapshot of the collected classes.
     *
     * <p>Was {@code new LinkedHashSet<>(sourceClasses.values())}. {@link ScalaClassData} is a
     * record whose components include the dotty {@code TypeDef} it came from, so building a
     * hash set structurally hashes the entire typed tree of every class -- once per visitor
     * pass and again for bean definitions, with real recursion risk on a large class. The
     * map is already keyed by name, so its values are distinct and ordered without any of
     * that; the copy is only to iterate safely while visitors add classes.</p>
     */
    private List<ScalaClassData> classSnapshot() {
        return List.copyOf(sourceClasses.values());
    }

    /**
     * Runs processing with the compilation classpath as the thread's context classloader, and
     * with the two switches that tell Micronaut to use it.
     *
     * <p>The plugin jar bundles Micronaut, so anything in it that resolves a type or a service
     * through "its own" classloader searches the plugin and not the application. That is not a
     * problem for the Java integration, whose processor path carries the framework alongside
     * everything the application compiles against, and Core provides these switches for exactly
     * the case where the two differ. Without them Micronaut Data could not find the
     * introspection for the query builder its {@code @JdbcRepository} names, fell back to the
     * default JPA builder, and generated {@code DELETE io.micronaut.docs.data.Book AS book_}
     * where Java generated {@code DELETE FROM `book`} -- valid JPA-QL, and not something any
     * SQL database will accept.</p>
     *
     * <p>A switch the build sets itself is left as the build set it: it is a documented
     * option, and {@link #withMicronautOptionsAsSystemProperties} has already promoted it, as
     * inject-java does. Overriding it here made an explicit {@code false} impossible.</p>
     *
     * @param context The visitor context, which owns the compilation classpath
     * @param work The processing to run
     */
    private void withProcessingClassLoader(ScalaVisitorContext context, Runnable work) {
        Thread thread = Thread.currentThread();
        ClassLoader previousClassLoader = thread.getContextClassLoader();
        thread.setContextClassLoader(context.getProcessingClassLoader());
        try {
            Map<String, String> switches = new LinkedHashMap<>();
            for (String name : List.of(VisitorContext.MICRONAUT_PROCESSING_USE_CONTEXT_CLASSLOADER, MICRONAUT_INTROSPECTIONS_USE_CONTEXT_CLASSLOADER)) {
                if (!options.containsKey(name)) {
                    switches.put(name, "true");
                }
            }
            withSystemProperties(switches, work);
        } finally {
            thread.setContextClassLoader(previousClassLoader);
        }
    }

    private void withSystemProperties(Map<String, String> properties, Runnable work) {
        Map<String, String> previous = new LinkedHashMap<>();
        List<String> added = new ArrayList<>();
        properties.forEach((key, value) -> {
            String existing = System.getProperty(key);
            if (existing == null) {
                added.add(key);
            } else {
                previous.put(key, existing);
            }
            System.setProperty(key, value);
        });
        try {
            work.run();
        } finally {
            previous.forEach(System::setProperty);
            added.forEach(System::clearProperty);
        }
    }

    /**
     * Promotes `micronaut.*` options to system properties for the duration of processing,
     * restoring what was there before.
     *
     * <p>They used to be set and left. A Scala compile daemon is shared between projects, so
     * one project's `micronaut.processing.*` settings leaked into every later compile in that
     * daemon and raced between concurrent ones.</p>
     *
     * @param work The processing to run with the properties in place
     */
    private void withMicronautOptionsAsSystemProperties(Runnable work) {
        Map<String, String> properties = new LinkedHashMap<>();
        options.forEach((key, value) -> {
            if (key.startsWith(VisitorContext.MICRONAUT_BASE_OPTION_NAME)) {
                properties.put(key, value);
            }
        });
        withSystemProperties(properties, work);
    }

    private void startBeanElementVisitors(ScalaVisitorContext context) {
        reportBeanElementVisitorsNotLoaded(context);
        for (BeanElementVisitor<?> visitor : BeanElementVisitor.VISITORS) {
            if (visitor.isEnabled()) {
                try {
                    visitor.start(context);
                } catch (ProcessingException e) {
                    reportProcessingException(e);
                } catch (Exception e) {
                    context.fail("Error initializing bean element visitor [" + visitor.getClass().getName() + "]: " + exceptionMessage(e), null);
                }
            }
        }
    }

    private void finishBeanElementVisitors(ScalaVisitorContext context) {
        for (BeanElementVisitor<?> visitor : BeanElementVisitor.VISITORS) {
            if (visitor.isEnabled()) {
                try {
                    visitor.finish(context);
                } catch (ProcessingException e) {
                    reportProcessingException(e);
                } catch (Exception e) {
                    context.fail("Error finalizing bean element visitor [" + visitor.getClass().getName() + "]: " + exceptionMessage(e), null);
                }
            }
        }
    }

    private static ProcessingException processingException(Element element, Throwable exception) {
        if (exception instanceof ProcessingException processingException) {
            String message = processingException.getMessage();
            if (message != null && !message.isBlank()) {
                return processingException;
            }
        }
        return new ProcessingException(
            element,
            "Error processing Scala element [" + element.getName() + "]: " + exceptionMessage(exception),
            exception
        );
    }

    private static String processingExceptionMessage(ProcessingException exception) {
        Element element = exception.getElement();
        String elementDescription = element == null ? "" : " [" + element.getName() + "]";
        return "Error processing Scala element" + elementDescription + ": " + exceptionMessage(exception);
    }

    /**
     * The first non-blank message in a cause chain.
     *
     * <p>The chain is followed with a set of the exceptions already seen. Comparing only
     * against the head caught a two-element cycle and nothing deeper: a chain of
     * {@code a -> b -> c -> b} never returns to {@code a}, so the walk ran forever and hung
     * the compiler on a diagnostic.</p>
     */
    private static String exceptionMessage(Throwable exception) {
        Throwable current = exception;
        Throwable fallback = exception;
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        while (current != null && visited.add(current)) {
            fallback = current;
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                return message;
            }
            current = current.getCause();
        }
        StackTraceElement[] stackTrace = fallback.getStackTrace();
        if (stackTrace.length == 0) {
            return fallback.getClass().getName();
        }
        return fallback.getClass().getName() + " at " + stackTrace[0];
    }

    /**
     * Where a bean element visitor class came from and what it is.
     *
     * @param name The class name
     * @param location The location of its code source
     * @param digest The SHA-256 of its class file
     */
    private record ProviderArtifact(String name, String location, String digest) {

        static @Nullable ProviderArtifact of(Class<?> type) {
            try {
                CodeSource codeSource = type.getProtectionDomain().getCodeSource();
                ClassLoader definingLoader = type.getClassLoader();
                if (codeSource == null || codeSource.getLocation() == null || definingLoader == null) {
                    return null;
                }
                URL classFile = definingLoader.getResource(type.getName().replace('.', '/') + ".class");
                if (classFile == null) {
                    return null;
                }
                byte[] bytes;
                URLConnection connection = classFile.openConnection();
                // A cached jar would answer with what it read before an upgrade replaced it.
                connection.setUseCaches(false);
                try (InputStream in = connection.getInputStream()) {
                    bytes = in.readAllBytes();
                }
                return new ProviderArtifact(type.getName(), codeSource.getLocation().toExternalForm(),
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
            } catch (IOException | NoSuchAlgorithmException | SecurityException e) {
                return null;
            }
        }
    }
}
