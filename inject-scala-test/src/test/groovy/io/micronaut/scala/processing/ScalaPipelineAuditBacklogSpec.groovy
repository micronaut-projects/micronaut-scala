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
import io.micronaut.scala.processing.visitor.ScalaProcessingEngine

import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.function.BiConsumer
import java.util.function.Function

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

    void 'the clean-up after a failed compilation waits for the processing lock'() {
        given: '''an engine whose compilation failed before its bean definitions, leaving an entry in
                  core's static annotation defaults for closing to clear'''
        annotationDefaults().put('locked.Annotation', [:])
        def outputDirectory = Files.createTempDirectory('locked-close').toFile()
        BiConsumer<String, Object> noop = { message, element -> } as BiConsumer<String, Object>
        def engine = new ScalaProcessingEngine(outputDirectory, [], [:], { null } as Function, { null } as Function, noop, noop, noop)
        def closing = new Thread({ engine.close() } as Runnable)
        Thread.State state = null
        boolean keptWhileHeld = false

        when: '''the lock is taken first, as by another compilation that is processing, and the engine
                 is closed while it is held'''
        synchronized (PROCESSING_LOCK.intern()) {
            closing.start()
            long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(1)
            while (System.nanoTime() < deadline) {
                state = closing.state
                if (state == Thread.State.TERMINATED || (state == Thread.State.BLOCKED && closing.stackTrace.any {
                    it.className == ScalaProcessingEngine.name && it.methodName == 'close'
                })) {
                    break
                }
                Thread.sleep(5)
            }
            keptWhileHeld = annotationDefaults().containsKey('locked.Annotation')
        }
        closing.join(TimeUnit.MINUTES.toMillis(1))

        then: '''closing waited for the lock to clear core's static state: clearing it under the other
                 compilation would empty the caches that compilation is writing with'''
        state == Thread.State.BLOCKED
        keptWhileHeld

        and: 'and cleared it once it had the lock'
        closing.state == Thread.State.TERMINATED
        !annotationDefaults().containsKey('locked.Annotation')

        cleanup:
        outputDirectory?.deleteDir()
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
        def constructors = level.getEnclosedElements(ElementQuery.CONSTRUCTORS).sort(false) { it.parameters.length }

        then: 'javac writes them against the parameters of the Signature, not of the descriptor'
        constructors.size() == 2
        constructors[1].parameters*.name == ['label', 'rank']
        constructors[1].parameters[0].hasAnnotation('jakarta.annotation.Nullable')
        constructors[1].parameters[1].intValue(ExternalTagged, 'weight').getAsInt() == 3

        and: '''the no-argument constructor, whose descriptor (String, int) is the written signature
                of the other, is matched as the no-argument one and takes nothing from it'''
        constructors[0].parameters.length == 0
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

    void 'a getter declared beside inherited Scala properties is still a property'() {
        when:
        def element = buildClassElement('getters.Child', '''
package getters

class Parent:
  var parentName: String = null

class Child extends Parent:
  def getNickname(): String = "nick"
''')

        then: '''the getter is a property by the JavaBean convention, as getBeanProperties finds it;
                 inheriting a Scala property must not hide it from a property query'''
        element.beanProperties*.name as Set == ['nickname', 'parentName'] as Set
        element.getEnclosedElements(ElementQuery.of(PropertyElement))*.name as Set == ['nickname', 'parentName'] as Set
        element.getEnclosedElements(ElementQuery.of(PropertyElement).onlyDeclared())*.name == ['nickname']
    }

    void 'an inherited getter is not a property the subclass declares'() {
        when:
        def element = buildClassElement('getters.Heir', '''
package getters

class Ancestor:
  def getNickname(): String = "nick"

class Heir extends Ancestor:
  var heirName: String = null
''')

        then: 'the query for every property finds it'
        element.getEnclosedElements(ElementQuery.of(PropertyElement))*.name as Set == ['heirName', 'nickname'] as Set

        and: 'its getter is declared on the parent, so only the declared ones leave it out'
        element.getEnclosedElements(ElementQuery.of(PropertyElement).onlyDeclared())*.name == ['heirName']
    }

    void 'an array of Unit is modelled as the array of BoxedUnit it erases to'() {
        given:
        def source = '''
package units

import scala.annotation.StaticAnnotation

class Types(val value: Array[Class[?]]) extends StaticAnnotation

@Types(Array(classOf[Array[Unit]], classOf[Array[Array[Unit]]]))
class Target:
  def take(values: Array[Unit]): Unit = ()
'''

        when:
        def element = buildClassElement('units.Target', source)
        def take = element.getEnclosedElement(ElementQuery.ALL_METHODS.named('take')).get()
        def jvmType = buildClassLoader('units.Target', source).loadClass('units.Target').methods.find { it.name == 'take' }.parameterTypes[0]

        then: 'dotty erases a Unit array element to BoxedUnit; `[V` is not a class name at all'
        jvmType.name == '[Lscala.runtime.BoxedUnit;'
        element.getAnnotation('units.Types').getValues().get('value')*.name == ['[Lscala.runtime.BoxedUnit;', '[[Lscala.runtime.BoxedUnit;']

        and: "the parameter is the class file's BoxedUnit[], not a void[]"
        take.parameters[0].type.isArray()
        !take.parameters[0].type.isPrimitive()
        take.parameters[0].type.name == 'scala.runtime.BoxedUnit'
    }

    void 'an array of Unit keeps the type-use annotations written on its element'() {
        when:
        def element = buildClassElement('units.Tagged', '''
package units

import io.micronaut.scala.processing.fixtures.ExternalTagged

class Tagged:
  def strings(values: Array[String @ExternalTagged(weight = 2)]): Unit = ()
  def units(values: Array[Unit @ExternalTagged(weight = 2)]): Unit = ()
''')
        def methods = element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared()).collectEntries { [(it.name): it] }
        ClassElement strings = methods.strings.parameters[0].type
        ClassElement units = methods.units.parameters[0].type

        then: 'an annotated String element carries it'
        strings.hasAnnotation(ExternalTagged)

        and: 'boxing a Unit element does not drop it'
        units.name == 'scala.runtime.BoxedUnit'
        units.isArray()
        units.hasAnnotation(ExternalTagged)
        units.intValue(ExternalTagged, 'weight').getAsInt() == 2
    }

    void "a compilation leaves no annotation type of its processing class loader in core's registry"() {
        given: '''no HTTP annotation registered yet: a context an earlier feature started in this JVM
                  registers its own copies, and the compilation then has no need to add its own'''
        forgetCompilerAnnotationTypes()
        annotationSupportMap('ANNOTATION_TYPES').keySet().removeIf { it.toString().startsWith('io.micronaut.http.annotation.') }
        int registeredDuringCompilation = 0

        when:
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name == 'registry.Routes') {
                registeredDuringCompilation = compilerAnnotationTypes().size()
            }
        }, {
            buildClassElement('registry.Routes', '''
package registry

import io.micronaut.http.annotation.{Controller, Get}

@Controller("/registry")
class Routes:
  @Get("/hello")
  def hello(): String = "hello"
''')
        })

        then: 'processing registered the annotations of the compilation classpath, as it has to'
        registeredDuringCompilation > 0

        and: '''and none survives it: they pin the compilation's class loader in a long-lived
                compiler daemon, and are found ahead of the application's own copies by a
                context started in the same JVM'''
        compilerAnnotationTypes().isEmpty()
        compilerAnnotationProxies().isEmpty()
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

trait Greeting:
  @Get("/hello")
  def hello(): String = "hello from the trait"

@Controller("/inherited")
object InheritedController extends Greeting

trait Api:
  @Get("/hello")
  def hello(): String

@Controller("/implemented")
object ImplementedController extends Api:
  def hello(): String = "hello from the implementation"

  def helper(): String = "not a route"
''')], [])
        def loader = new URLClassLoader([output.toUri().toURL()] as URL[], getClass().classLoader)
        def context = ApplicationContext.builder().classLoader(loader).environments('test').properties(['micronaut.server.port': -1]).start()
        def server = context.getBean(EmbeddedServer).start()
        def client = context.createBean(HttpClient, server.URL)

        when:
        def classBody = client.toBlocking().retrieve(HttpRequest.GET('/class/hello'), String)
        def objectBody = client.toBlocking().retrieve(HttpRequest.GET('/object/hello'), String)
        def inheritedBody = client.toBlocking().retrieve(HttpRequest.GET('/inherited/hello'), String)
        def implementedBody = client.toBlocking().retrieve(HttpRequest.GET('/implemented/hello'), String)

        then: 'an object is routed as a class is'
        classBody == 'hello from the class'
        objectBody == 'hello from the object'

        and: 'a route the object inherits from a trait as well'
        inheritedBody == 'hello from the trait'

        and: 'and the bean serving it is the object itself'
        def objectClass = loader.loadClass('objectroutes.ObjectController$')
        context.getBean(objectClass).is(objectClass.getField('MODULE$').get(null))

        and: '''only the methods a class would have made executable are: a @Controller class gets the
                 routes, not every method it declares'''
        def definition = context.getBeanDefinition(objectClass)
        definition.findMethod('hello').isPresent()
        !definition.findMethod('helper').isPresent()

        and: '''a route the object implements from an abstract method of a trait, without repeating
                 @Get, is one too, and its helper still is not'''
        implementedBody == 'hello from the implementation'
        def implementedDefinition = context.getBeanDefinition(loader.loadClass('objectroutes.ImplementedController$'))
        implementedDefinition.findMethod('hello').isPresent()
        !implementedDefinition.findMethod('helper').isPresent()

        cleanup:
        client?.close()
        server?.close()
        context?.close()
    }

    private static final String PROCESSING_LOCK = 'micronaut.scala.processing.lock'
    private static final String PROCESSING_LOADER = 'io.micronaut.scala.processing.visitor.ScalaProcessingClassLoader'

    /**
     * Removes what an earlier compilation in this JVM may have left in core's registry of
     * annotation types, so that a feature sees only what its own compilation leaves.
     */
    private static void forgetCompilerAnnotationTypes() {
        annotationSupportMap('ANNOTATION_TYPES').entrySet().removeIf { loadedByProcessingLoader(it.value) }
        annotationSupportMap('ANNOTATION_PROXY_CACHE').entrySet().removeIf { loadedByProcessingLoader(it.key) }
    }

    private static List<Class<?>> compilerAnnotationTypes() {
        annotationSupportMap('ANNOTATION_TYPES').values().findAll { loadedByProcessingLoader(it) } as List<Class<?>>
    }

    private static List<Class<?>> compilerAnnotationProxies() {
        annotationSupportMap('ANNOTATION_PROXY_CACHE').keySet().findAll { loadedByProcessingLoader(it) } as List<Class<?>>
    }

    private static boolean loadedByProcessingLoader(Object type) {
        for (ClassLoader loader = (type as Class<?>).classLoader; loader != null; loader = loader.parent) {
            if (loader.getClass().name == PROCESSING_LOADER) {
                return true
            }
        }
        false
    }

    private static Map<?, ?> annotationSupportMap(String name) {
        def field = Class.forName('io.micronaut.inject.annotation.AnnotationMetadataSupport').getDeclaredField(name)
        field.accessible = true
        (Map<?, ?>) field.get(null)
    }

    private static Map<?, ?> annotationDefaults() {
        def field = AbstractAnnotationMetadataBuilder.getDeclaredField('ANNOTATION_DEFAULTS')
        field.accessible = true
        (Map<?, ?>) field.get(null)
    }
}
