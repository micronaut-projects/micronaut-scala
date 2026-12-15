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

import io.micronaut.core.annotation.NullMarked
import io.micronaut.inject.ast.ClassElement
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler

import javax.tools.JavaCompiler
import javax.tools.StandardJavaFileManager
import javax.tools.ToolProvider
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Consumer

/**
 * Verifies package-info/package-object metadata and JSpecify @NullMarked/@NullUnmarked semantics.
 */
class ScalaPackageAndNullabilitySpec extends AbstractScalaTypeElementSpec {

    void 'reads package-info annotations from classpath and applies NullMarked and NullUnmarked overrides'() {
        given:
        Path javaOut = compileJavaPackageInfo()

        when:
        ClassElement markedClass = buildClassElementAgainst([javaOut], 'pkgnull.MarkedService', '''
package pkgnull

import org.jspecify.annotations.{NullMarked, NullUnmarked, Nullable}

class MarkedService(val id: String, @Nullable val tag: String):
  def greet(input: String, @Nullable optional: String): String = input

  @NullUnmarked
  def legacy(raw: String): String = raw

@NullUnmarked
class OptOutService:
  def plain(input: String): String = input

  @NullMarked
  def strict(input: String): String = input
''')
        ClassElement optOutClass = buildClassElementAgainst([javaOut], 'pkgnull.OptOutService', '''
package pkgnull

import org.jspecify.annotations.{NullMarked, NullUnmarked}

@NullUnmarked
class OptOutService:
  def plain(input: String): String = input

  @NullMarked
  def strict(input: String): String = input
''')

        then:
        markedClass.package.name == 'pkgnull'
        markedClass.package.hasAnnotation('pkgnull.PkgTag')
        markedClass.package.stringValue('pkgnull.PkgTag').get() == 'v1'
        markedClass.package.hasStereotype(NullMarked)
        markedClass.isNonNull()

        and:
        def greet = markedClass.findMethod('greet').get()
        greet.isNonNull()
        greet.parameters[0].isNonNull()
        greet.parameters[1].isNullable()
        !greet.parameters[1].isNonNull()
        !markedClass.findMethod('legacy').get().isNonNull()
        !markedClass.findMethod('legacy').get().parameters[0].isNonNull()
        markedClass.beanProperties.find { it.name == 'id' }.isNonNull()
        markedClass.beanProperties.find { it.name == 'tag' }.isNullable()

        and:
        !optOutClass.isNonNull()
        !optOutClass.findMethod('plain').get().isNonNull()
        !optOutClass.findMethod('plain').get().parameters[0].isNonNull()
        optOutClass.findMethod('strict').get().isNonNull()
        optOutClass.findMethod('strict').get().parameters[0].isNonNull()

        cleanup:
        javaOut.parent.toFile().deleteDir()
    }

    void 'an inherited member keeps the nullability defaults of the package that declares it'() {
        given: 'pkgnull is @NullMarked by its package-info, and unmarked is not'
        Path javaOut = compileJavaPackageInfo()

        when:
        ClassElement child = buildClassElementAgainst([javaOut], 'unmarked.Child', '''
package pkgnull {
  class Base:
    def greet(input: String): String = input
}

package unmarked {
  class Child extends pkgnull.Base:
    def own(input: String): String = input
}
''')

        then: 'what javac reports: the default is that of the declaration, not of the subclass'
        !child.package.hasStereotype(NullMarked)
        def greet = child.findMethod('greet').get()
        greet.declaringType.name == 'pkgnull.Base'
        greet.isNonNull()
        greet.parameters[0].isNonNull()

        and: 'a member the unmarked subclass declares itself has no default'
        !child.findMethod('own').get().isNonNull()
        !child.findMethod('own').get().parameters[0].isNonNull()

        cleanup:
        javaOut.parent.toFile().deleteDir()
    }

    void 'reads Scaladoc comments from Scala package objects'() {
        given:
        ClassElement target = buildClassElement('docpkg.parent.sub.Target', '''
package docpkg.parent {
  /** Package documentation from package object. */
  package object sub {
    val marker = 1
  }
}

package docpkg.parent.sub {
  class Target
}
''')

        expect:
        target.package.name == 'docpkg.parent.sub'
        target.package.documentation.orElse('').contains('Package documentation from package object.')
    }

    void 'a file with top-level definitions does not replace the package object of another file'() {
        given:
        ClassElement target = null

        when: '''one file documents the package in its package object, and a later file of the same
                 package declares a top-level def, which dotty wraps in an object of its own'''
        ScalaCompiler.compile([
            ScalaCompiler.SourceFile.scala('docsplit.sub.package', '''
package docsplit

/** Package documentation from package object. */
package object sub:
  val marker = 1
'''),
            ScalaCompiler.SourceFile.scala('docsplit.sub.Target', '''
package docsplit.sub

def helper(): Int = 1

class Target
''')
        ], [], { ClassElement element ->
            if (element.name == 'docsplit.sub.Target') {
                target = element
            }
        } as Consumer<ClassElement>)

        then:
        target != null
        target.package.name == 'docsplit.sub'
        target.package.documentation.orElse('').contains('Package documentation from package object.')
    }

    private static Path compileJavaPackageInfo() {
        Path workDir = Files.createTempDirectory('scala-pkg-info')
        Path srcDir = Files.createDirectories(workDir.resolve('src/pkgnull'))
        Path classesDir = Files.createDirectories(workDir.resolve('classes'))
        Path annoFile = srcDir.resolve('PkgTag.java')
        Path pkgInfoFile = srcDir.resolve('package-info.java')
        Files.writeString(annoFile, '''
package pkgnull;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PACKAGE)
public @interface PkgTag {
    String value();
}
''', StandardCharsets.UTF_8)
        Files.writeString(pkgInfoFile, '''
@org.jspecify.annotations.NullMarked
@PkgTag("v1")
package pkgnull;
''', StandardCharsets.UTF_8)

        JavaCompiler compiler = ToolProvider.systemJavaCompiler
        StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)
        try {
            def units = fileManager.getJavaFileObjects(annoFile.toFile(), pkgInfoFile.toFile())
            List<String> options = ['-d', classesDir.toAbsolutePath().toString(), '-classpath', System.getProperty('micronaut.scala.test.classpath', System.getProperty('java.class.path'))]
            Boolean ok = compiler.getTask(null, fileManager, null, options, null, units).call()
            assert ok
        } finally {
            fileManager.close()
        }
        return classesDir
    }
}
