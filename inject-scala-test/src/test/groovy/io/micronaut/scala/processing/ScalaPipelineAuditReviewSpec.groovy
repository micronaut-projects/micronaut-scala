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
package io.micronaut.scala.processing

import dotty.tools.dotc.Main
import io.micronaut.core.beans.BeanIntrospector
import io.micronaut.inject.annotation.AbstractAnnotationMetadataBuilder
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.visitor.BeanElementVisitor
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import io.micronaut.scala.processing.test.ScalaPipelineProbeVisitor
import io.micronaut.scala.processing.visitor.ScalaProcessingEngine

import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.function.Consumer
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

/**
 * Findings of the review of the audit branch, each held against what inject-java does with the
 * same input.
 */
class ScalaPipelineAuditReviewSpec extends AbstractScalaTypeElementSpec {

    private static final String RECORDING_VISITOR = '''
package reviewvisitor;

import io.micronaut.inject.ast.beans.BeanElement;
import io.micronaut.inject.visitor.BeanElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

public class RecordingBeanElementVisitor implements BeanElementVisitor<jakarta.inject.Singleton> {
    @Override
    public BeanElement visitBeanElement(BeanElement beanElement, VisitorContext visitorContext) {
        System.setProperty("review.visitor.visited", beanElement.getBeanTypes().iterator().next().getName());
        return beanElement;
    }
}
'''

    void "a bean element visitor core did not load for this compilation is reported, not silently skipped"(String registration) {
        given: '''core's list of bean element visitors already read, as by an earlier compilation in
                  this JVM: it is a static final list, read once for every compilation to come'''
        assert BeanElementVisitor.VISITORS != null
        def visitorDirectory = compileJavaVisitor('reviewvisitor.RecordingBeanElementVisitor', RECORDING_VISITOR, registration)
        System.clearProperty('review.visitor.visited')

        when: 'a compilation has a bean element visitor of its own on its classpath'
        def warnings = ScalaCompiler.compile([ScalaCompiler.SourceFile.scala('reviewvisit.Bean', '''
package reviewvisit

@jakarta.inject.Singleton
class Bean
''')], [], [visitorDirectory], { ClassElement element -> } as Consumer<ClassElement>).warnings()

        then: 'it cannot be run, and javac would have run it: the build says so'
        System.getProperty('review.visitor.visited') == null
        warnings.any { it.contains('reviewvisitor.RecordingBeanElementVisitor') }

        cleanup:
        System.clearProperty('review.visitor.visited')

        where: '''registered either way core's SoftServiceLoader finds providers: a META-INF/services
                  file, or an entry under META-INF/micronaut/<service>/'''
        registration << ['services', 'micronaut']
    }

    void 'a visitor jar replaced at the same path is read again by the next compilation'() {
        given: 'a compilation with a visitor jar'
        def jar = visitorJar(['reviewreplace.FirstVisitor'])
        def bean = ScalaCompiler.SourceFile.scala('reviewreplace.Bean', '''
package reviewreplace

@jakarta.inject.Singleton
class Bean
''')
        def before = ScalaCompiler.compile([bean], [], [jar], { ClassElement element -> } as Consumer<ClassElement>).warnings()
        assert before.any { it.contains('reviewreplace.FirstVisitor') }

        when: 'the jar is replaced at the same path by one that registers a second visitor, and the next compilation runs'
        Files.move(visitorJar(['reviewreplace.FirstVisitor', 'reviewreplace.SecondVisitor']), jar, StandardCopyOption.REPLACE_EXISTING)
        def after = ScalaCompiler.compile([bean], [], [jar], { ClassElement element -> } as Consumer<ClassElement>).warnings()

        then: 'it reads the jar as it is now, not the descriptor an earlier read left cached'
        after.any { it.contains('reviewreplace.SecondVisitor') }
    }

    void 'a bean element visitor upgraded on the classpath is reported, though core keeps a provider of the same name'() {
        given: 'two versions of one provider, as a daemon sees when a later compilation upgrades its jar'
        def source = '''
package reviewversion;

import io.micronaut.inject.ast.beans.BeanElement;
import io.micronaut.inject.visitor.BeanElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

public class VersionedVisitor implements BeanElementVisitor<jakarta.inject.Singleton> {
    public static final int VERSION = %d;

    @Override
    public BeanElement visitBeanElement(BeanElement beanElement, VisitorContext visitorContext) {
        return beanElement;
    }
}
'''
        def first = new URLClassLoader([compileJavaVisitor('reviewversion.VersionedVisitor', String.format(source, 1)).toUri().toURL()] as URL[], getClass().classLoader)
        def second = new URLClassLoader([compileJavaVisitor('reviewversion.VersionedVisitor', String.format(source, 2)).toUri().toURL()] as URL[], getClass().classLoader)

        and: 'core retaining the first, read by an earlier compilation'
        def retained = [first.loadClass('reviewversion.VersionedVisitor').getDeclaredConstructor().newInstance()]

        expect: 'the compilation with the first runs it'
        !ScalaProcessingEngine.beanElementVisitorsNotRun(retained, first).contains('reviewversion.VersionedVisitor')

        and: '''the compilation with the second does not, though the name is the same: core runs the
                instance it kept, of the first'''
        ScalaProcessingEngine.beanElementVisitorsNotRun(retained, second).contains('reviewversion.VersionedVisitor')

        and: 'one core never read is reported as before'
        ScalaProcessingEngine.beanElementVisitorsNotRun([], second).contains('reviewversion.VersionedVisitor')

        cleanup:
        first?.close()
        second?.close()
    }

    void 'a bean element visitor read again from the same jar is the one core runs, until the jar is rewritten'() {
        given: '''one provider in a jar, read by two compilations, each with a classloader of its own,
                  as a daemon gives every compilation'''
        def source = '''
package reviewsame;

import io.micronaut.inject.ast.beans.BeanElement;
import io.micronaut.inject.visitor.BeanElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

public class SameVisitor implements BeanElementVisitor<jakarta.inject.Singleton> {
    public static final int VERSION = %d;

    @Override
    public BeanElement visitBeanElement(BeanElement beanElement, VisitorContext visitorContext) {
        return beanElement;
    }
}
'''
        def jar = jarOf(compileJavaVisitor('reviewsame.SameVisitor', String.format(source, 1)))
        def first = new URLClassLoader([jar.toUri().toURL()] as URL[], getClass().classLoader)
        def second = new URLClassLoader([jar.toUri().toURL()] as URL[], getClass().classLoader)
        def retained = [first.loadClass('reviewsame.SameVisitor').getDeclaredConstructor().newInstance()]

        expect: 'the second compilation has another class of the same artifact: core runs that, so nothing to report'
        !ScalaProcessingEngine.beanElementVisitorsNotRun(retained, first).contains('reviewsame.SameVisitor')
        !ScalaProcessingEngine.beanElementVisitorsNotRun(retained, second).contains('reviewsame.SameVisitor')

        when: 'an upgrade is written over the same path'
        def upgrade = jarOf(compileJavaVisitor('reviewsame.SameVisitor', String.format(source, 2)))
        Files.move(upgrade, jar, StandardCopyOption.REPLACE_EXISTING)
        def third = new URLClassLoader([jar.toUri().toURL()] as URL[], getClass().classLoader)

        then: 'its provider is not the one core kept, though the name and the path are'
        ScalaProcessingEngine.beanElementVisitorsNotRun(retained, third).contains('reviewsame.SameVisitor')

        cleanup:
        first?.close()
        second?.close()
        third?.close()
    }

    void 'telling which bean element visitors will not run constructs none core kept, and survives one that throws'() {
        given: 'a retained provider that counts its constructions, and one beside it whose constructor throws'
        System.clearProperty('review.counting')
        def counting = '''
package reviewcount;

import io.micronaut.inject.ast.beans.BeanElement;
import io.micronaut.inject.visitor.BeanElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

public class CountingVisitor implements BeanElementVisitor<jakarta.inject.Singleton> {
    public CountingVisitor() {
        System.setProperty("review.counting", String.valueOf(Integer.getInteger("review.counting", 0) + 1));
    }

    @Override
    public BeanElement visitBeanElement(BeanElement beanElement, VisitorContext visitorContext) {
        return beanElement;
    }
}
'''
        def throwing = '''
package reviewthrow;

import io.micronaut.inject.ast.beans.BeanElement;
import io.micronaut.inject.visitor.BeanElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

public class ThrowingVisitor implements BeanElementVisitor<jakarta.inject.Singleton> {
    public ThrowingVisitor() {
        throw new AssertionError("constructed");
    }

    @Override
    public BeanElement visitBeanElement(BeanElement beanElement, VisitorContext visitorContext) {
        return beanElement;
    }
}
'''
        def loader = new URLClassLoader([
            compileJavaVisitor('reviewcount.CountingVisitor', counting).toUri().toURL(),
            compileJavaVisitor('reviewthrow.ThrowingVisitor', throwing).toUri().toURL()
        ] as URL[], getClass().classLoader)
        def retained = [loader.loadClass('reviewcount.CountingVisitor').getDeclaredConstructor().newInstance()]
        assert Integer.getInteger('review.counting') == 1

        when:
        def notRun = ScalaProcessingEngine.beanElementVisitorsNotRun(retained, loader)

        then: '''the retained provider is told apart by its class, not constructed again; the one that
                 throws is skipped, as core skips one it cannot construct'''
        Integer.getInteger('review.counting') == 1
        !notRun.contains('reviewcount.CountingVisitor')
        !notRun.contains('reviewthrow.ThrowingVisitor')

        cleanup:
        System.clearProperty('review.counting')
        loader?.close()
    }

    void 'a package query lists the nested classes of a package, from source and from the classpath alike'() {
        given:
        def source = '''
package nesting

class Outer

object Outer:
  class Inner

  object Group:
    class Inner
'''
        def directory = precompile(ScalaCompiler.SourceFile.scala('nesting.Outer', source))
        def jar = jarOf(directory)
        def expected = ['nesting.Outer', 'nesting.Outer$Inner', 'nesting.Outer$Group$Inner']

        expect: '''JavaVisitorContext.populateClassElements recurses into the member types of every
                   class, through an object that is not itself a class element'''
        packageQuery('nesting', [], source).containsAll(expected)
        packageQuery('nesting', [directory], null).containsAll(expected)
        packageQuery('nesting', [jar], null).containsAll(expected)
    }

    void 'a getter and a setter of two type variables erasing alike are not one property'() {
        when:
        def element = buildClassElement('pairs.Pair', '''
package pairs

class Pair[A, B]:
  private var value: Any = null
  def first: A = value.asInstanceOf[A]
  def first_=(v: B): Unit = value = v
''')

        then: 'A and B both erase to Object, and are still not the same type'
        !element.beanProperties.any { it.name == 'first' && !it.readOnly }
    }

    void 'a constructor default of a library is read from the library, not from the consuming compilation'(List<String> libraryOptions, List<String> consumerOptions, boolean defaulted) {
        given: 'a library compiled on its own, with or without its static forwarders'
        def library = ScalaCompiler.compileToDirectory([ScalaCompiler.SourceFile.scala('xlib.Target', '''
package xlib

class Target(val a: String = "from-default")
''')], libraryOptions)

        when: 'another compilation, with the opposite setting, introspects its class'
        def loader = ScalaCompiler.compile([ScalaCompiler.SourceFile.scala('xapp.Holder', '''
package xapp

@io.micronaut.core.annotation.Introspected(classes = Array(classOf[xlib.Target]))
class Holder
''')], consumerOptions, [library], { ClassElement element -> } as Consumer<ClassElement>).classLoader()
        def introspection = BeanIntrospector.forClassLoader(loader).getIntrospection(loader.loadClass('xlib.Target'))
        def instantiated = null
        try {
            instantiated = introspection.instantiate()
        } catch (io.micronaut.core.reflect.exception.InstantiationException ignored) {
        }

        then: 'the default is used exactly when the library has the accessor to call'
        (instantiated != null) == defaulted
        !defaulted || instantiated.a() == 'from-default'

        where:
        libraryOptions      | consumerOptions     | defaulted
        ['-Xno-forwarders'] | []                  | false
        []                  | ['-Xno-forwarders'] | true
    }

    void 'a constructor default of a class nested in a library object is read from the library jar'(List<String> libraryOptions, List<String> consumerOptions, boolean defaulted) {
        given: '''a library jar whose class is nested in an object: the compiler's symbol for it
                  points at the file of its top-level owner, not at its own class file'''
        def library = jarOf(ScalaCompiler.compileToDirectory([ScalaCompiler.SourceFile.scala('xnest.Outer', '''
package xnest

object Outer:
  class Target(val a: String = "from-default")
''')], libraryOptions))

        when: 'another compilation, with the opposite setting, introspects the nested class'
        def loader = ScalaCompiler.compile([ScalaCompiler.SourceFile.scala('xnestapp.Holder', '''
package xnestapp

@io.micronaut.core.annotation.Introspected(classes = Array(classOf[xnest.Outer.Target]))
class Holder
''')], consumerOptions, [library], { ClassElement element -> } as Consumer<ClassElement>).classLoader()
        def introspection = BeanIntrospector.forClassLoader(loader).getIntrospection(loader.loadClass('xnest.Outer$Target'))
        def instantiated = null
        try {
            instantiated = introspection.instantiate()
        } catch (io.micronaut.core.reflect.exception.InstantiationException ignored) {
        }

        then: 'the default is used exactly when the library has the accessor to call'
        (instantiated != null) == defaulted
        !defaulted || instantiated.a() == 'from-default'

        where:
        libraryOptions      | consumerOptions     | defaulted
        ['-Xno-forwarders'] | []                  | false
        []                  | ['-Xno-forwarders'] | true
    }

    void 'a companion creator of a library is taken from the library, not from the consuming compilation'(List<String> libraryOptions, List<String> consumerOptions, String name) {
        given: 'a library compiled on its own, with or without the static forwarder of its creator'
        def library = ScalaCompiler.compileToDirectory([ScalaCompiler.SourceFile.scala('xcreator.Widget', '''
package xcreator

class Widget(val name: String)

object Widget:
  @io.micronaut.core.annotation.Creator
  def of(name: String): Widget = Widget(name + "-created")
''')], libraryOptions)

        when: 'another compilation, with the opposite setting, introspects its class'
        def loader = ScalaCompiler.compile([ScalaCompiler.SourceFile.scala('xcreatorapp.Holder', '''
package xcreatorapp

@io.micronaut.core.annotation.Introspected(classes = Array(classOf[xcreator.Widget]))
class Holder
''')], consumerOptions, [library], { ClassElement element -> } as Consumer<ClassElement>).classLoader()
        def introspection = BeanIntrospector.forClassLoader(loader).getIntrospection(loader.loadClass('xcreator.Widget'))

        then: '''the creator is called exactly when the library has its forwarder; otherwise the
                 constructor, rather than a static method the class does not have'''
        introspection.instantiate('w').name() == name

        where:
        libraryOptions      | consumerOptions     | name
        ['-Xno-forwarders'] | []                  | 'w'
        []                  | ['-Xno-forwarders'] | 'w-created'
    }

    void 'an enum whose companion defines a parser of its own is not an enumeration'() {
        when:
        def element = buildClassElement('ops.Op', '''
package ops

enum Op:
  case Add(a: Int, b: Int)
  case Neg

object Op:
  def valueOf(name: String): Option[Op] = if name == "Neg" then Some(Op.Neg) else None
''')

        then: '''the compiler generates values and valueOf only for an enum of singleton cases; a
                 valueOf the user wrote does not make this one an enumeration'''
        !element.isEnum()
    }

    void "core's static state is cleared even when writing the service descriptors fails"() {
        given: 'an output directory where the service descriptors cannot be written'
        AbstractAnnotationMetadataBuilder.clearCaches()
        def work = Files.createTempDirectory('finish-failure')
        def output = Files.createDirectories(work.resolve('classes'))
        Files.createDirectories(output.resolve('META-INF'))
        Files.writeString(output.resolve('META-INF/services'), 'not a directory')
        def source = work.resolve('Probe.scala')
        Files.writeString(source, '''
package finishing

@io.micronaut.core.annotation.Introspected
@jakarta.inject.Singleton
class Probe(val name: String)
''')
        def arguments = [
            '-classpath', System.getProperty('micronaut.scala.test.classpath'),
            '-d', output.toString(),
            '-Xplugin:' + System.getProperty('micronaut.scala.plugin.jar'),
            source.toString()
        ] as String[]

        when:
        Integer sizeDuringCompilation = null
        List<String> problems = []
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name == 'finishing.Probe') {
                sizeDuringCompilation = annotationDefaults().size()
                context.visitServiceDescriptor('review.Service', 'review.Impl')
            }
        }, {
            try {
                def reporter = Main.process(arguments)
                def errors = reporter.allErrors().iterator()
                while (errors.hasNext()) {
                    problems << errors.next().message()
                }
            } catch (Throwable e) {
                problems << String.valueOf(e)
            }
        })

        then: 'the compilation used the cache, and failed writing the service files when the context finished'
        sizeDuringCompilation > 0
        problems.any { it.contains('service definition files') }

        and: '''BeanDefinitionWriter.finish ran although the finish before it threw: nothing
                 else would have cleared it for the next compilation in the JVM'''
        annotationDefaults().isEmpty()

        cleanup:
        work.toFile().deleteDir()
    }

    void 'a class in a companion object is a member of the companion class, and of no class around it'() {
        given: 'an object with a companion class, inside the companion object of another class'
        def source = '''
package grouping

class Outer

object Outer:
  class Group

  object Group:
    class Inner
'''
        def directory = precompile(ScalaCompiler.SourceFile.scala('grouping.Outer', source))
        def jar = jarOf(directory)
        def inner = 'grouping.Outer$Group$Inner'

        when: 'the member classes of each are asked for, from source, a directory and a jar'
        def fromSource = innerClasses(['grouping.Outer', 'grouping.Outer$Group'], [], source)
        def fromDirectory = innerClasses(['grouping.Outer', 'grouping.Outer$Group'], [directory], null)
        def fromJar = innerClasses(['grouping.Outer', 'grouping.Outer$Group'], [jar], null)

        then: 'Inner is listed under Group, which stands for its object, and not under Outer'
        !fromSource['grouping.Outer'].contains(inner)
        fromSource['grouping.Outer$Group'].contains(inner)
        !fromDirectory['grouping.Outer'].contains(inner)
        fromDirectory['grouping.Outer$Group'].contains(inner)
        !fromJar['grouping.Outer'].contains(inner)
        fromJar['grouping.Outer$Group'].contains(inner)

        and: 'a package query still reaches it'
        packageQuery('grouping', [], source).contains(inner)
        packageQuery('grouping', [directory], null).contains(inner)
        packageQuery('grouping', [jar], null).contains(inner)
    }

    private Map<String, Set<String>> innerClasses(List<String> classNames, List<Path> classpath, String source) {
        Map<String, Set<String>> found = null
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name == 'anchor.Anchor') {
                found = classNames.collectEntries { name ->
                    def type = context.getClassElement(name).orElseThrow()
                    [(name): type.getEnclosedElements(ElementQuery.ALL_INNER_CLASSES.onlyDeclared())*.name as Set]
                }
            }
        }, {
            def sources = [ScalaCompiler.SourceFile.scala('anchor.Anchor', 'package anchor\n\nclass Anchor\n')]
            if (source != null) {
                sources << ScalaCompiler.SourceFile.scala('grouping.Source', source)
            }
            ScalaCompiler.compile(sources, [], classpath, { ClassElement element -> } as Consumer<ClassElement>)
        })
        assert found != null
        found
    }

    private Set<String> packageQuery(String aPackage, List<Path> classpath, String source) {
        Set<String> found = null
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name == 'anchor.Anchor') {
                found = context.getClassElements(aPackage, '*')*.name as Set
            }
        }, {
            def sources = [ScalaCompiler.SourceFile.scala('anchor.Anchor', 'package anchor\n\nclass Anchor\n')]
            if (source != null) {
                sources << ScalaCompiler.SourceFile.scala(aPackage + '.Source', source)
            }
            ScalaCompiler.compile(sources, [], classpath, { ClassElement element -> } as Consumer<ClassElement>)
        })
        assert found != null
        found
    }

    private static Path jarOf(Path directory) {
        def jar = Files.createTempFile('nesting', '.jar')
        new JarOutputStream(Files.newOutputStream(jar)).withCloseable { out ->
            Files.walk(directory).filter { Files.isRegularFile(it) }.sorted().each { file ->
                out.putNextEntry(new JarEntry(directory.relativize(file).toString().replace(File.separatorChar, '/' as char)))
                out.write(Files.readAllBytes(file))
                out.closeEntry()
            }
        }
        jar
    }

    /** A jar of bean element visitors that do nothing, each registered in META-INF/services. */
    private static Path visitorJar(List<String> classNames) {
        def work = Files.createTempDirectory('review-visitors')
        def classes = Files.createDirectories(work.resolve('classes'))
        def sources = classNames.collect { className ->
            int dot = className.lastIndexOf('.')
            def sourceFile = work.resolve('src/' + className.replace('.', '/') + '.java')
            Files.createDirectories(sourceFile.parent)
            Files.writeString(sourceFile, """
package ${className.substring(0, dot)};

public class ${className.substring(dot + 1)} implements io.micronaut.inject.visitor.BeanElementVisitor<jakarta.inject.Singleton> {
    @Override
    public io.micronaut.inject.ast.beans.BeanElement visitBeanElement(io.micronaut.inject.ast.beans.BeanElement beanElement,
                                                                      io.micronaut.inject.visitor.VisitorContext visitorContext) {
        return beanElement;
    }
}
""")
            sourceFile.toString()
        }
        int result = ToolProvider.systemJavaCompiler.run(null, null, null,
            (['-classpath', System.getProperty('java.class.path'), '-d', classes.toString()] + sources) as String[])
        assert result == 0
        def services = classes.resolve('META-INF/services/io.micronaut.inject.visitor.BeanElementVisitor')
        Files.createDirectories(services.parent)
        Files.writeString(services, classNames.join('\n') + '\n')
        jarOf(classes)
    }

    private static Path compileJavaVisitor(String className = 'reviewvisitor.RecordingBeanElementVisitor', String source = RECORDING_VISITOR,
                                           String registration = 'services') {
        def work = Files.createTempDirectory('review-visitor')
        def sourceFile = work.resolve('src/' + className.replace('.', '/') + '.java')
        Files.createDirectories(sourceFile.parent)
        Files.writeString(sourceFile, source)
        def classes = Files.createDirectories(work.resolve('classes'))
        int result = ToolProvider.systemJavaCompiler.run(null, null, null,
            '-classpath', System.getProperty('java.class.path'), '-d', classes.toString(), sourceFile.toString())
        assert result == 0
        if (registration == 'services') {
            def services = classes.resolve('META-INF/services/io.micronaut.inject.visitor.BeanElementVisitor')
            Files.createDirectories(services.parent)
            Files.writeString(services, className + '\n')
        } else {
            // Core's own registration: an entry named for the provider under its service's directory.
            def entry = classes.resolve('META-INF/micronaut/io.micronaut.inject.visitor.BeanElementVisitor/' + className)
            Files.createDirectories(entry.parent)
            Files.writeString(entry, '')
        }
        classes
    }

    private static Map<?, ?> annotationDefaults() {
        def field = AbstractAnnotationMetadataBuilder.getDeclaredField('ANNOTATION_DEFAULTS')
        field.accessible = true
        (Map<?, ?>) field.get(null)
    }
}
