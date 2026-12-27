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

import io.micronaut.context.annotation.Value
import io.micronaut.inject.annotation.EvaluatedExpressionClassNames
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import spock.lang.TempDir

import javax.tools.ToolProvider
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * The names of the classes generated for evaluated expressions; the counterpart of
 * {@code ExpressionClassNamesSpec} for Java and Kotlin.
 */
class ScalaExpressionClassNamesSpec extends AbstractScalaTypeElementSpec {

    private static final String FOO = '''
package test

import io.micronaut.context.annotation.{Executable, Value}
import jakarta.inject.{Inject, Singleton}

@Singleton
class Foo(@Value("#{ 'a' }") val a: String):
  var b: String = ""
  @Inject
  def fill(@Value("#{ 'b' }") value: String): Unit = b = value
'''

    private static final String BAR = '''
package app

import jakarta.inject.Singleton

@Singleton
class Bar extends test.Foo("bar")
'''

    @TempDir
    Path dir

    void 'an expression class is named after the class, the element, the annotation and the member'() {
        when:
        def names = expressionClassNames('test.Named', '''
package test

import io.micronaut.context.annotation.{Requires, Value}
import jakarta.inject.{Inject, Singleton}

@Singleton
@Requires(condition = classOf[io.micronaut.context.condition.TrueCondition], value = "#{ true }")
class Named(@Value("#{ 2 + 2 }") second: Int):
  @Inject
  def third(ignored: String, @Value("#{ 3 + 3 }") third: Int): Unit = ()
  @Inject
  def curried(ignored: String)(@Value("#{ 4 + 4 }") fourth: Int): Unit = ()
''')

        then:
        names.count { hashed(it, 'test.$Named$Expr$type$Requires$value$') } == 1
        names.count { hashed(it, 'test.$Named$Expr$constructor$param0$Value$value$') } == 1
        names.count { hashed(it, 'test.$Named$Expr$method$third$param1$Value$value$') } == 1
        names.count { hashed(it, 'test.$Named$Expr$method$curried$param1$Value$value$') } == 1
        names.every { it ==~ /.*[$]\p{XDigit}{16}/ }
    }

    void 'a class compiled again in the same JVM keeps the names of its expression classes'() {
        given:
        String source = '''
package test

import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton

@Singleton
class Again(@Value("#{ 1 + 1 }") val first: Int, @Value("#{ 2 + 2 }") val second: Int):
  @Value("#{ 3 + 3 }")
  var third: Int = 0
'''

        when:
        def first = expressionClassNames('test.Again', source)
        def second = expressionClassNames('test.Again', source)

        then:
        first.size() >= 3
        first.every { it ==~ /.*[$]\p{XDigit}{16}/ }
        first == second
    }

    void 'overloads, repeated annotations and long names give distinct names that fit a file name'() {
        given:
        String longName = 'x' * 180

        when:
        def names = expressionClassNames('test.Distinct', '''
package test

import io.micronaut.context.annotation.{Property, Value}
import jakarta.inject.{Inject, Singleton}

@Singleton
@Property(name = "one", value = "#{ 'same' }")
@Property(name = "two", value = "#{ 'other' }")
class Distinct:
  @Inject
  def set(@Value("#{ 'same' }") value: String): Unit = ()
  @Inject
  def set(@Value("#{ 'same' }") value: Integer): Unit = ()
  @Inject
  def set(@Value("#{ 'same' }") value: Array[String]): Unit = ()
  @Inject
  def set(@Value("#{ 'same' }") value: Array[Array[Int]]): Unit = ()
  @Inject
  def ''' + longName + '''(@Value("#{ 'same' }") value: String): Unit = ()
''')

        then:
        names.count { it.startsWith('test.$Distinct$Expr$type$Property$value$') } == 2
        names.count { hashed(it, 'test.$Distinct$Expr$method$set$param0$Value$value$') } == 4
        names.size() == 7
        with(names.find { it.contains('$method$xxx') }) {
            it.substring('test.'.length()).getBytes(StandardCharsets.UTF_8).length <= 200
            it ==~ /.*[$]\p{XDigit}{16}/
        }
    }

    void 'a subclass does not write the expression classes of a superclass read from class files'() {
        given:
        Path foo = precompile(ScalaCompiler.SourceFile.scala('test.Foo', FOO))

        expect:
        classNames(foo).count { it.startsWith('test.$Foo$Expr') } == 2

        when:
        Path bar = compileAgainst(foo, 'app.Bar', BAR)

        then:
        classNames(bar).contains('app.$Bar$Definition')
        !classNames(bar).any { it.contains('$Expr') }

        when: 'both evaluate the expressions they declare'
        def context = buildContextAgainst([foo], BAR)
        def beans = context.getBeansOfType(context.classLoader.loadClass('test.Foo')).collectEntries { [it.class.name, [it.a(), it.b()]] }

        then:
        beans == ['test.Foo': ['a', 'b'], 'app.Bar': ['bar', 'b']]

        cleanup:
        context?.close()
    }

    void 'an expression has one name from a source and from a class file for a parameter of type #type'() {
        given:
        Path library = precompile(ScalaCompiler.SourceFile.scala('test.Holder', '''
package test

import io.micronaut.context.annotation.{Executable, Value}
import jakarta.inject.{Inject, Singleton}

@Singleton
object Marked:
  @Singleton class Item

object Box:
  @Singleton class Item
  @Singleton class $Item
  object Inner:
    @Singleton class Item
    @Singleton class $Item

class Both:
  @Singleton class Unused
object Both:
  @Singleton class Item
  @Singleton class $Item

@Singleton
class Holder:
  @Inject def fill(item: TYPE, @Value("#{ 'a' }") value: String): Unit = ()
'''.replace('TYPE', type)))

        expect:
        classNames(library).count { it.startsWith('test.$Holder$Expr') } == 1
        !classNames(compileAgainst(library, 'app.Bar', '''
package app

import jakarta.inject.Singleton

@Singleton
class Bar extends test.Holder
''')).any { it.contains('$Expr') }

        where:
        type << ['Box.Item', 'Box.$Item', 'Box.Inner.Item', 'Box.Inner.$Item', 'Marked.Item', 'Both.Item', 'Both.$Item']
    }

    void 'a subclass writes those which the compilation of the superclass did not write as named now'() {
        given: 'a library compiled by a version that numbered its expression classes'
        Path foo = precompile(ScalaCompiler.SourceFile.scala('test.Foo', FOO))
        classNames(foo).findAll { it.startsWith('test.$Foo$Expr') }.each {
            Files.delete(foo.resolve(it.replace('.', '/') + '.class'))
        }

        expect:
        classNames(compileAgainst(foo, 'app.Bar', BAR)).count { hashed(it, 'test.$Foo$Expr$method$fill$param0$Value$value$') } == 1
    }

    void 'an expression of a Java library has the name the compilation of the library gave it'() {
        given:
        Path source = Files.createDirectories(dir.resolve('src/lib')).resolve('Library.java')
        Files.writeString(source, '''
package lib;

import io.micronaut.context.annotation.Value;
import jakarta.inject.Inject;
import java.util.Map;

public class Library {
    @Inject
    public <T extends Number> void fill(@Value("#{ 'a' }") String value, Map.Entry<String, String>[] entries, int count, T number) {
    }
}
''')
        Path classes = Files.createDirectories(dir.resolve('classes'))
        assert ToolProvider.systemJavaCompiler.run(null, null, null, '-proc:none', '-d', classes.toString(), source.toString()) == 0
        // As JavaAnnotationMetadataBuilder describes the parameter
        String name = EvaluatedExpressionClassNames.name(
            'lib.Library', 'method$fill(java.lang.String,java.util.Map.Entry[],int,java.lang.Number)$param0', Value.name, 'value', "#{ 'a' }")

        when:
        def written = classNames(compileAgainst(classes, 'app.Bean', '''
package app

import jakarta.inject.Singleton

@Singleton
class Bean extends lib.Library
'''))

        then: 'it was compiled without the processor, so its expression is written here'
        written.findAll { it.contains('$Expr') } == [name]
    }

    void 'overloads of a Java class taking a nested class and one with a dollar in its name are told apart'() {
        given:
        Path sources = Files.createDirectories(dir.resolve('src/lib'))
        Files.writeString(sources.resolve('Outer.java'), 'package lib; public class Outer { public static class Tag { } }')
        Files.writeString(sources.resolve('Price$Tag.java'), 'package lib; public class Price$Tag { }')
        Files.writeString(sources.resolve('Library.java'), '''
package lib;

import io.micronaut.context.annotation.Value;
import jakarta.inject.Inject;

public class Library {
    @Inject
    public void set(@Value("#{ null }") Price$Tag tag) {
    }
    @Inject
    public void set(@Value("#{ null }") Outer.Tag tag) {
    }
}
''')
        Path classes = Files.createDirectories(dir.resolve('classes'))
        String[] files = Files.walk(dir.resolve('src')).withCloseable { it.filter { it.toString().endsWith('.java') }*.toString() }
        assert ToolProvider.systemJavaCompiler.run(null, null, null, (['-proc:none', '-d', classes.toString()] + files.toList()) as String[]) == 0

        when:
        def written = classNames(compileAgainst(classes, 'app.Bean', '''
package app

import jakarta.inject.Singleton

@Singleton
class Bean extends lib.Library
''')).findAll { it.contains('$Expr') }

        then:
        written.toSorted() == ['lib.Price$Tag', 'lib.Outer.Tag'].collect {
            EvaluatedExpressionClassNames.name('lib.Library', 'method$set(' + it + ')$param0', Value.name, 'value', '#{ null }')
        }.toSorted()
    }

    private static Path compileAgainst(Path library, String className, String source) {
        ScalaCompiler.compile([ScalaCompiler.SourceFile.scala(className, source)], [], [library], { }).outputDirectory()
    }

    private List<String> expressionClassNames(String className, String source) {
        classNames(precompile(ScalaCompiler.SourceFile.scala(className, source))).findAll { it.contains('$Expr') }.toSorted()
    }

    private static List<String> classNames(Path output) {
        try (def files = Files.walk(output)) {
            return files.filter { it.toString().endsWith('.class') }
                .map { output.relativize(it).toString().replace(File.separatorChar, '.' as char) - '.class' }
                .toList()
        }
    }

    private static boolean hashed(String name, String prefix) {
        name.startsWith(prefix) && name.substring(prefix.length()) ==~ /\p{XDigit}{16}/
    }
}
