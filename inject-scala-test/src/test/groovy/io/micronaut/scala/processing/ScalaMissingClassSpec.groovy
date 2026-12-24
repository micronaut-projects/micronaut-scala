package io.micronaut.scala.processing

import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Consumer
import javax.tools.ToolProvider

/**
 * A library class which refers to classes that are not on the compile classpath, as one with an
 * optional dependency does. The Scala compiler reports such a class only when the source needs
 * it, and the plugin reads more of a library than the source does.
 */
class ScalaMissingClassSpec extends AbstractScalaTypeElementSpec {

    @TempDir
    Path library

    void "a class whose optional dependencies are missing can be used"() {
        given:
        def classes = compileWithout(['optional/JsonMapper', 'optional/Base'],
            'optional.JsonMapper': 'public interface JsonMapper<T> { }',
            'optional.Base': 'public class Base { }',
            'geo.OracleJsonMapper': 'public class OracleJsonMapper implements optional.JsonMapper<String>, java.io.Serializable { }',
            'geo.Extended': 'public class Extended extends optional.Base { public String name() { return null; } }',
            'geo.Converter': '''public class Converter {
                public final optional.Base base = null;
                public Converter(OracleJsonMapper mapper, java.util.List<optional.JsonMapper<String>> mappers) { }
                public optional.JsonMapper<String> mapper() { return null; }
                public <T extends optional.Base> T find(T value, Extended extended, optional.Base[] all) throws RuntimeException { return value; }
                private optional.Base hidden(optional.JsonMapper<? extends optional.Base> mapper) { return null; }
            }''',
            'geo.TypeDef': '''@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
                public @interface TypeDef { Class<?> converter(); }''',
            'geo.Point': '@TypeDef(converter = Converter.class) public class Point { public double x; public Converter converter() { return null; } }'
        )

        when:
        Map<String, Object> read = [:]
        ScalaCompiler.compile([ScalaCompiler.SourceFile.scala('example.Place', '''
package example

import geo.Point

class Place(val point: Point)
''')], options, [classes], { ClassElement element ->
            def point = element.beanProperties.find { it.name == 'point' }.type
            def converter = point.findMethod('converter').get().returnType
            def methods = converter.getEnclosedElements(ElementQuery.ALL_METHODS)
            def mapper = converter.primaryConstructor.get().parameters[0].type
            read.annotated = point.hasAnnotation('geo.TypeDef')
            read.constructor = converter.primaryConstructor.get().parameters*.type*.name
            read.mapper = [mapper.isAssignable(Serializable), mapper.isAssignable('optional.JsonMapper'), mapper.interfaces*.name, mapper.interfaces*.interface]
            read.mappers = converter.primaryConstructor.get().parameters[1].genericType.firstTypeArgument.get().name
            read.result = methods.find { it.name == 'mapper' }.returnType.name
            read.find = methods.find { it.name == 'find' }.with { [it.returnType.name, it.genericReturnType.name, *it.parameters*.type*.name] }
            read.base = converter.fields.find { it.name == 'base' }.type.with { [it.name, it.interface, it.superType.present, it.methods.size()] }
            read.extended = methods.find { it.name == 'find' }.parameters[1].type.with { [it.superType.map { it.name }.orElse(null), it.findMethod('name').get().returnType.name] }
        } as Consumer<ClassElement>)

        then:
        read == [
            annotated  : true,
            constructor: ['geo.OracleJsonMapper', 'java.util.List'],
            mapper     : [true, true, ['optional.JsonMapper', 'java.io.Serializable'], [true, true]],
            mappers    : 'optional.JsonMapper',
            result     : 'optional.JsonMapper',
            find       : ['optional.Base', 'optional.Base', 'optional.Base', 'geo.Extended', 'optional.Base'],
            base       : ['optional.Base', false, false, 0],
            extended   : ['optional.Base', 'java.lang.String']
        ]

        where: 'with the second the compiler throws an error of its own for a missing class'
        options << [[], ['-Ydebug']]
    }

    void "a missing class the source needs is still an error"() {
        given:
        def classes = compileWithout(['optional/JsonMapper'],
            'optional.JsonMapper': 'public interface JsonMapper { String write(Object value); }',
            'geo.Converter': 'public class Converter { public optional.JsonMapper mapper() { return null; } }'
        )

        when:
        ScalaCompiler.compile([ScalaCompiler.SourceFile.scala('example.Writer', '''
package example

import geo.Converter

class Writer(val converter: Converter):
  def write(value: String): String = converter.mapper().write(value)
''')], [], [classes], { ClassElement element -> } as Consumer<ClassElement>)

        then:
        def e = thrown(IllegalStateException)
        e.message.contains('JsonMapper')
    }

    void "a library class which extends Any or AnyVal has no superclass, as in the source"() {
        given:
        def library = precompile(ScalaCompiler.SourceFile.scala('library.UserId', '''
package library

trait Universal extends Any
class UserId(val value: String) extends AnyVal, Universal
'''))

        when:
        def element = buildClassElementAgainst([library], 'example.User', '''
package example

import library.{Universal, UserId}

class User:
  def ids: java.util.List[UserId] = null
  def universal: Universal = null
''')
        def id = element.findMethod('ids').get().genericReturnType.firstTypeArgument.get()
        def universal = element.findMethod('universal').get().returnType

        then:
        id.name == 'library.UserId'
        id.superType.empty
        id.interfaces*.name == ['library.Universal']
        universal.superType.empty
        universal.interfaces.empty
    }

    private Path compileWithout(Map<String, String> sources, List<String> missing) {
        def sourceDirectory = library.resolve('src')
        def files = sources.collect { name, source ->
            def file = sourceDirectory.resolve(name.replace('.', '/') + '.java')
            Files.createDirectories(file.parent)
            Files.writeString(file, "package ${name.substring(0, name.lastIndexOf('.'))};\n" + source)
            file.toString()
        }
        def classes = Files.createDirectories(library.resolve('classes'))
        assert ToolProvider.systemJavaCompiler.run(null, null, null, '-d', classes.toString(), *files) == 0
        missing.each { Files.delete(classes.resolve(it + '.class')) }
        classes
    }
}
