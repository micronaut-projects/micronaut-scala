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
import dotty.tools.dotc.core.Contexts
import dotty.tools.io.VirtualDirectory
import io.micronaut.context.ApplicationContext
import io.micronaut.core.annotation.Introspected
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.inject.annotation.AbstractAnnotationMetadataBuilder
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.PropertyElement
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.scala.processing.fixtures.ExternalTagged
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import io.micronaut.scala.processing.test.ScalaPipelineProbeVisitor

import java.nio.file.Files

/**
 * The audit items left open after the first pass, each held against what inject-java or
 * inject-kotlin does with the same shape.
 */
class ScalaPipelineAuditBacklogSpec extends AbstractScalaTypeElementSpec {

    private static final String SOURCE_BOUNDS = '''
package bounds

@io.micronaut.core.annotation.Introspected
class Plain

trait Marker

class Generic:
  def classFirst[T <: Plain & Marker](value: T): Unit = ()
  def traitFirst[T <: Marker & Plain](value: T): Unit = ()
'''

    void 'a property query lists inherited properties unless only the declared ones are asked for'() {
        when:
        def element = buildClassElement('props.Child', '''
package props

class Parent:
  var parentName: String = null

class Child extends Parent:
  var childName: String = null
''')

        then: '''KotlinClassElement answers a PropertyElement query from the whole hierarchy, as
                 ElementQuery's other element types are answered'''
        element.getEnclosedElements(ElementQuery.of(PropertyElement))*.name as Set == ['childName', 'parentName'] as Set
        element.getEnclosedElements(ElementQuery.of(PropertyElement).onlyDeclared())*.name == ['childName']

        and: 'getBeanProperties already did, as JavaClassElement does'
        element.beanProperties*.name as Set == ['childName', 'parentName'] as Set
    }

    void 'the annotation defaults cache does not outlive a compilation that failed in the visitors'() {
        given:
        AbstractAnnotationMetadataBuilder.clearCaches()
        Integer sizeDuringCompilation = null

        when:
        def diagnostics = null
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name == 'defaults.Probe') {
                sizeDuringCompilation = annotationDefaults().size()
                context.fail('probe failure', element)
            }
        }, {
            diagnostics = ScalaCompiler.buildAndGetDiagnostics('defaults.Probe', '''
package defaults

@io.micronaut.core.annotation.Introspected
class Probe(val name: String)
''')
        })

        then: 'the compilation used the cache and failed in the type visitors'
        sizeDuringCompilation > 0
        diagnostics.errors().any { it.contains('probe failure') }

        and: '''as BeanDefinitionWriter.finish leaves it after a successful one: javac runs the
                final round, and the clean-up in it, whether or not the round before failed'''
        annotationDefaults().isEmpty()
    }

    void 'an in-memory output is reported rather than written to the working directory'() {
        given:
        String name = 'virtual-output-' + UUID.randomUUID()
        def workDirectory = Files.createTempDirectory('virtual-output')
        def source = workDirectory.resolve('Bean.scala')
        Files.writeString(source, '''
package virtualout

@jakarta.inject.Singleton
class Bean
''')
        def rootContext = new Contexts.ContextBase().initialCtx().fresh()
        rootContext.setSetting(rootContext.settings().outputDir(), new VirtualDirectory(name, scala.Option.empty()))
        def arguments = [
            '-classpath', System.getProperty('micronaut.scala.test.classpath'),
            '-Xplugin:' + System.getProperty('micronaut.scala.plugin.jar'),
            source.toString()
        ] as String[]

        when: 'the REPL, worksheets and other embedded drivers compile to a VirtualDirectory'
        def reporter = Main.process(arguments, rootContext)
        List<String> errors = []
        def diagnostics = reporter.allErrors().iterator()
        while (diagnostics.hasNext()) {
            errors << diagnostics.next().message()
        }

        then: '''its path is a name, not a directory: generated classes went to a directory of that
                 name under the working directory, where nothing would ever load them'''
        !new File(name).exists()
        errors.size() == 1
        errors[0].contains('in-memory output')

        cleanup:
        new File(name).deleteDir()
        workDirectory.toFile().deleteDir()
    }

    void 'no Scala method can be declared with the name of a package-private method of another package'(String modifier, String error) {
        when: '''so ScalaMethodElement.overrides never meets the case javac\'s Elements.overrides
                 answers no to: a package-private Java method seen from another package. A Scala
                 private[pkg] member is public in the class file, and overridden as one'''
        def result = ScalaCompiler.buildAndGetDiagnostics('elsewhere.Child', """
package elsewhere

import io.micronaut.scala.processing.fixtures.ExternalBase

class Child extends ExternalBase:
  ${modifier}def basePackagePrivate(): String = "child"
""")

        then: 'dotty rejects it written either way'
        result.errors().any { it.contains(error) }

        where:
        modifier    | error
        ''          | 'needs `override` modifier'
        'override ' | 'overrides nothing'
    }

    void 'the constructor parameters of a Java enum keep their annotations'() {
        when:
        def element = buildClassElement('enums.Uses', '''
package enums

import io.micronaut.scala.processing.fixtures.ExternalAnnotatedLevel

class Uses:
  def level: ExternalAnnotatedLevel = null
''')
        def level = element.getEnclosedElement(ElementQuery.ALL_METHODS.named('level')).get().returnType
        def constructors = level.getEnclosedElements(ElementQuery.CONSTRUCTORS)

        then: 'javac writes them against the parameters of the Signature, not of the descriptor'
        constructors.size() == 1
        constructors[0].parameters*.name == ['label', 'rank']
        constructors[0].parameters[0].hasAnnotation('jakarta.annotation.Nullable')
        constructors[0].parameters[1].intValue(ExternalTagged, 'weight').getAsInt() == 3
    }

    void 'a type variable bounded by an intersection has the metadata of the bound it erases to'() {
        when:
        def element = buildClassElement('bounds.Generic', SOURCE_BOUNDS)
        def methods = element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared()).collectEntries { [(it.name): it] }
        ClassElement classFirst = methods.classFirst.parameters[0].genericType
        ClassElement traitFirst = methods.traitFirst.parameters[0].genericType

        def generic = buildClassLoader('bounds.Generic', SOURCE_BOUNDS).loadClass('bounds.Generic')
        def jvmType = { String name -> generic.methods.find { it.name == name }.parameterTypes[0].name }

        then: 'the JVM type of the parameter is the class, whichever way round the bound is written'
        jvmType('classFirst') == 'bounds.Plain'
        jvmType('traitFirst') == 'bounds.Plain'
        classFirst.name == 'bounds.Plain'
        classFirst.name == 'bounds.Plain'
        traitFirst.name == 'bounds.Plain'

        and: '''JavaGenericPlaceholderElement takes its metadata from the type it represents, and
                javac requires that type -- the class -- to come first'''
        classFirst.hasAnnotation(Introspected)
        traitFirst.hasAnnotation(Introspected)
    }

    void 'a nullable primitive array return type carries its nullability'() {
        when:
        def element = buildClassElement('arrays.Holder', '''
package arrays

class Holder:
  def nums(): Array[Int] | Null = null
  def names(): Array[String] | Null = null
''')
        def methods = element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared()).collectEntries { [(it.name): it] }
        def nullable = 'jakarta.annotation.Nullable'

        then: 'a String[] carried it'
        methods.names.returnType.hasAnnotation(nullable)

        and: 'an int[] is as much a reference, and carries it too'
        methods.nums.isNullable()
        methods.nums.returnType.isArray()
        methods.nums.returnType.isPrimitive()
        methods.nums.returnType.hasAnnotation(nullable)
        methods.nums.genericReturnType.hasAnnotation(nullable)
    }

    void 'a controller object serves its routes'() {
        given: 'an application context that loads the compiled beans the way an application does'
        def output = ScalaCompiler.compileToDirectory([ScalaCompiler.SourceFile.scala('objectroutes.ObjectController', '''
package objectroutes

import io.micronaut.http.annotation.{Controller, Get}

@Controller("/object")
object ObjectController:
  @Get("/hello")
  def hello(): String = "hello from the object"

  def helper(): String = "not a route"

@Controller("/class")
class ClassController:
  @Get("/hello")
  def hello(): String = "hello from the class"
''')], [])
        forgetCompilerAnnotationTypes()
        def loader = new URLClassLoader([output.toUri().toURL()] as URL[], getClass().classLoader)
        def context = ApplicationContext.builder().classLoader(loader).environments('test').properties(['micronaut.server.port': -1]).start()
        def server = context.getBean(EmbeddedServer).start()
        def client = context.createBean(HttpClient, server.URL)

        when:
        def classBody = client.toBlocking().retrieve(HttpRequest.GET('/class/hello'), String)
        def objectBody = client.toBlocking().retrieve(HttpRequest.GET('/object/hello'), String)

        then: 'an object is routed as a class is'
        classBody == 'hello from the class'
        objectBody == 'hello from the object'

        and: 'and the bean serving it is the object itself'
        def objectClass = loader.loadClass('objectroutes.ObjectController$')
        context.getBean(objectClass).is(objectClass.getField('MODULE$').get(null))

        cleanup:
        client?.close()
        server?.close()
        context?.close()
    }

    /**
     * The compilation ran in this JVM, and core's static registry of annotation types kept the
     * copies the compiler's processing class loader defined. The router looks the annotation of
     * a route up there, gets the compiler's {@code Get} rather than its own, and registers no
     * route for any controller, class or object. An application never compiles in the JVM it
     * runs in, so the registry is cleared of them before the server starts.
     */
    private static void forgetCompilerAnnotationTypes() {
        def support = Class.forName('io.micronaut.inject.annotation.AnnotationMetadataSupport')
        def field = support.getDeclaredField('ANNOTATION_TYPES')
        field.accessible = true
        Map<String, Class<?>> types = (Map<String, Class<?>>) field.get(null)
        types.entrySet().removeIf { it.value.classLoader?.getClass()?.name == 'io.micronaut.scala.processing.visitor.ScalaProcessingClassLoader' }
    }

    private static Map<?, ?> annotationDefaults() {
        def field = AbstractAnnotationMetadataBuilder.getDeclaredField('ANNOTATION_DEFAULTS')
        field.accessible = true
        (Map<?, ?>) field.get(null)
    }
}
