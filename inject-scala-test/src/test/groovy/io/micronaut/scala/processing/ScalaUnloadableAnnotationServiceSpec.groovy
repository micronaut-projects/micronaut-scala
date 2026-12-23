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

    private List<String> compileWith(Class<?> serviceType, String error) {
        Path source = workDirectory.resolve('Unloadable.java')
        Files.writeString(source, """
package services;

public class Unloadable {
    public Unloadable() {
        throw new $error;
    }
}
""")
        Path classes = Files.createDirectories(workDirectory.resolve('classes'))
        assert ToolProvider.systemJavaCompiler.run(null, null, null, '-d', classes.toString(), source.toString()) == 0
        Path services = Files.createDirectories(classes.resolve('META-INF/services'))
        Files.writeString(services.resolve(serviceType.name), 'services.Unloadable' + System.lineSeparator())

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
            { ClassElement element -> } as Consumer<ClassElement>
        ).warnings()
    }
}
