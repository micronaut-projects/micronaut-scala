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

import io.micronaut.core.version.VersionUtils
import io.micronaut.inject.annotation.AnnotatedElementValidator
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.ast.ClassElement
import io.micronaut.scala.processing.test.ScalaCompiler
import spock.lang.Specification
import spock.lang.TempDir

import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Consumer

/**
 * An annotation validator or mapper on the compilation classpath that cannot be loaded, as one built against another
 * Micronaut version than the plugin contains cannot. micronaut-validation's validator was dropped without a word, so
 * that invalid annotation values compiled.
 */
class ScalaUnloadableAnnotationServiceSpec extends Specification {

    @TempDir
    Path workDirectory

    void "reports an annotation validator that needs another Micronaut version"() {
        when:
        def warnings = compileWith(AnnotatedElementValidator, 'java.lang.NoSuchMethodError("missing()")')

        then:
        warnings.count {
            it.contains('AnnotatedElementValidator [services.Unloadable] will be ignored due to loading error') &&
                it.contains('missing()') &&
                it.contains("another version of Micronaut than $VersionUtils.MICRONAUT_VERSION")
        } == 1
    }

    void "reports an annotation validator without its dependencies"() {
        when:
        def warnings = compileWith(AnnotatedElementValidator, 'java.lang.NoClassDefFoundError("missing/Type")')

        then:
        warnings.count { it.contains('[services.Unloadable] will be ignored') && it.contains('missing/Type') } == 1
    }

    void "reports an annotation mapper that needs another Micronaut version"() {
        when:
        def warnings = compileWith(AnnotationMapper, 'java.lang.NoSuchMethodError("missing()")')

        then:
        warnings.count { it.contains('AnnotationMapper [services.Unloadable] will be ignored') } == 1
    }

    void "skips an annotation mapper without its dependencies silently"() {
        when:
        def warnings = compileWith(AnnotationMapper, 'java.lang.NoClassDefFoundError("missing/Type")')

        then:
        !warnings.any { it.contains('services.Unloadable') }
    }

    void "reports an annotation validator without its superclass"() {
        given:
        Path classes = unloadable(AnnotatedElementValidator, 'java.lang.IllegalStateException()', 'Base')
        Files.delete(classes.resolve('services/Base.class'))

        expect:
        compile(classes).count { it.contains('AnnotatedElementValidator [services.Unloadable] will be ignored') && it.contains('services.Base') } == 1
    }

    void "a mapper with an invalid class does not keep the others from being used"() {
        given: 'a mapper compiled for a later Java version, listed with one which works'
        Path classes = unloadable(AnnotationMapper, 'java.lang.IllegalStateException()')
        Path invalid = classes.resolve('services/Unloadable.class')
        byte[] bytes = Files.readAllBytes(invalid)
        bytes[6] = 0x7f
        Files.write(invalid, bytes)
        javac(classes, 'WorkingMapper', """
package services;

import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.inject.annotation.NamedAnnotationMapper;
import io.micronaut.inject.visitor.VisitorContext;
import java.lang.annotation.Annotation;
import java.util.List;

public class WorkingMapper implements NamedAnnotationMapper {
    @Override
    public String getName() {
        return "jakarta.inject.Named";
    }

    @Override
    public List<AnnotationValue<?>> map(AnnotationValue<Annotation> annotation, VisitorContext visitorContext) {
        return List.of(AnnotationValue.builder("services.Mapped").build());
    }
}
""")
        Files.writeString(classes.resolve('META-INF/services/' + AnnotationMapper.name), 'services.Unloadable\nservices.WorkingMapper\n')
        boolean mapped = false

        when:
        def warnings = compile(classes) { ClassElement element -> mapped |= element.hasAnnotation('services.Mapped') }

        then:
        mapped
        warnings.count { it.contains('AnnotationMapper [services.Unloadable] will be ignored') && it.contains('UnsupportedClassVersionError') } == 1
    }

    void "a fatal error with a cause of its own is not reported as an ignored service"() {
        when:
        compileWith(AnnotationMapper, 'java.lang.InternalError("fatal", new RuntimeException("cause"))')

        then:
        def e = thrown(Throwable)
        [e, e.cause, e.cause?.cause].any { it instanceof InternalError || it?.message?.contains('fatal') }
    }

    private List<String> compileWith(Class<?> serviceType, String error) {
        compile(unloadable(serviceType, error))
    }

    private Path unloadable(Class<?> serviceType, String error, String superclass = 'Object') {
        Path classes = Files.createDirectories(workDirectory.resolve('classes'))
        if (superclass != 'Object') {
            javac(classes, superclass, "package services; public class $superclass { }")
        }
        javac(classes, 'Unloadable', """
package services;

public class Unloadable extends $superclass {
    public Unloadable() {
        if (true) throw new $error;
    }
}
""")
        Path services = Files.createDirectories(classes.resolve('META-INF/services'))
        Files.writeString(services.resolve(serviceType.name), 'services.Unloadable' + System.lineSeparator())
        classes
    }

    private void javac(Path classes, String name, String source) {
        Path file = workDirectory.resolve(name + '.java')
        Files.writeString(file, source)
        String classpath = classes.toString() + File.pathSeparator + System.getProperty('micronaut.scala.test.classpath')
        assert ToolProvider.systemJavaCompiler.run(null, null, null, '-proc:none', '-d', classes.toString(), '-classpath', classpath, file.toString()) == 0
    }

    private static List<String> compile(Path classes, Closure<?> visitor = { ClassElement element -> }) {
        ScalaCompiler.compile(
            [ScalaCompiler.SourceFile.scala('unloadable.Engine', '''
package unloadable

import jakarta.inject.{Named, Singleton}

@Singleton
@Named("engine")
class Engine
''')],
            [],
            [classes],
            visitor as Consumer<ClassElement>
        ).warnings()
    }
}
