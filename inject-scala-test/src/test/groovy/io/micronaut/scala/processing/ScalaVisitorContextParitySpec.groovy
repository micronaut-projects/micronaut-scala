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

import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.GenericPlaceholderElement
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import io.micronaut.scala.processing.test.ScalaVisitorContextCaptureVisitor
import io.micronaut.scala.processing.visitor.ScalaVisitorContext

import java.nio.file.Files
import java.nio.file.Path

/**
 * Verifies VisitorContext, ElementAnnotationMetadataFactory, and annotation-hierarchy parity.
 */
class ScalaVisitorContextParitySpec extends AbstractScalaTypeElementSpec {

    void 'getClasspathResources discovers classpath resources via the processing classloader'() {
        given:
        List<URL> discovered = []

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            discovered.addAll(ctx.getClasspathResources('META-INF/services/io.micronaut.inject.visitor.TypeElementVisitor'))
        }) {
            ScalaCompiler.buildClassElement('probe.Dummy', '''
package probe
class Dummy
''')
        }

        then:
        !discovered.isEmpty()
        discovered.any { it.toString().contains('META-INF/services/io.micronaut.inject.visitor.TypeElementVisitor') }
    }

    void 'getProjectDir honors micronaut.processing.project.dir compiler option and build directory fallback'() {
        given:
        Path configuredProjectDir = null
        Path tempRoot = Files.createTempDirectory('scala-project-dir-test')
        Path buildOutputDir = Files.createDirectories(tempRoot.resolve('build/classes/scala/main'))

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            configuredProjectDir = ctx.getProjectDir().orElse(null)
        }) {
            ScalaCompiler.buildClassElement('probe.Dummy', '''
package probe
class Dummy
''', ['-P:micronaut-scala:micronaut.processing.project.dir=' + tempRoot.toAbsolutePath()])
        }
        ScalaVisitorContext fallbackContext = new ScalaVisitorContext(
            buildOutputDir.toFile(),
            [],
            [],
            [:],
            { null },
            { null },
            [:],
            { msg, el -> },
            { msg, el -> },
            { msg, el -> }
        )

        then:
        configuredProjectDir.normalize() == tempRoot.toAbsolutePath().normalize()
        fallbackContext.getProjectDir().get().normalize() == tempRoot.toAbsolutePath().normalize()

        cleanup:
        tempRoot.toFile().deleteDir()
    }

    void 'a read-only class element and every member reached through it keep their writes to themselves'() {
        given: 'as in core, where an element built through a read-only factory takes a write for itself'
        Map<String, Boolean> kept = [:]
        Map<String, Boolean> shared = [:]
        String optionalDefault = null

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            def readOnlyFactory = ctx.elementAnnotationMetadataFactory.readOnly()
            def write = { String key, def element, Closure sharedLookup ->
                element.annotate('ro.Marker')
                // Declared: a method also sees the marker through its class, which is written first.
                kept[key] = element.hasDeclaredAnnotation('ro.Marker')
                shared[key] = sharedLookup().hasDeclaredAnnotation('ro.Marker')
            }
            ClassElement target = ctx.getClassElement('ro.Target', readOnlyFactory).orElseThrow()
            def sharedTarget = { ctx.getClassElement('ro.Target').orElseThrow() }
            write('class', target, sharedTarget)
            write('method', target.findMethod('run').orElseThrow()) { sharedTarget().findMethod('run').orElseThrow() }
            write('constructor', target.primaryConstructor.orElseThrow()) { sharedTarget().primaryConstructor.orElseThrow() }
            write('constructorParameter', target.primaryConstructor.orElseThrow().parameters[0]) {
                sharedTarget().primaryConstructor.orElseThrow().parameters[0]
            }

            ClassElement box = ctx.getClassElement('ro.Box', readOnlyFactory).orElseThrow()
                .withTypeArguments([ctx.getClassElement('java.lang.String').orElseThrow()])
            def sharedBox = { ctx.getClassElement('ro.Box').orElseThrow() }
            write('parameterisedClass', box, sharedBox)
            write('parameterisedMethod', box.findMethod('get').orElseThrow()) { sharedBox().findMethod('get').orElseThrow() }

            optionalDefault = ctx.getClassElement('ro.Settings', readOnlyFactory).orElseThrow()
                .findMethod('getName').orElseThrow()
                .methodAnnotationMetadata.stringValue('io.micronaut.core.bind.annotation.Bindable', 'defaultValue')
                .orElse(null)
        }) {
            ScalaCompiler.buildClassElement('ro.Target', '''
package ro

class Marker extends scala.annotation.StaticAnnotation

class Target(val size: Int):
  def run(): Unit = ()

class Box[T]:
  def get(value: T): T = value

@io.micronaut.context.annotation.ConfigurationProperties("settings")
trait Settings:
  def getName(): Option[String]
''')
        }

        then: 'the class, its methods, constructor and parameters, and a parameterised view of it, keep the write'
        def keys = ['class', 'method', 'constructor', 'constructorParameter', 'parameterisedClass', 'parameterisedMethod']
        kept == keys.collectEntries { [it, true] }

        and: 'no later lookup through the context sees it'
        shared == keys.collectEntries { [it, false] }

        and: 'the default an optional configuration accessor gains on first read is there'
        optionalDefault == ''
    }

    void 'a member inherited through a parameterised supertype is declared by the parameterised type'() {
        given: 'a library class Base[T], compiled earlier and read from the classpath'
        Path library = precompile(ScalaCompiler.SourceFile.scala('declib.Base', '''
package declib

class Base[T]:
  def get(value: T): T = value
  var held: T = null.asInstanceOf[T]
'''))

        when:
        ClassElement child = buildClassElementAgainst([library], 'decapp.Child', '''
package decapp

class Child extends declib.Base[String]
''')
        def get = child.findMethod('get').orElseThrow()
        def held = child.findField('held').orElseThrow()

        then: 'the signature is substituted, and so is the type that declares it'
        get.parameters[0].genericType.name == 'java.lang.String'
        get.declaringType.name == 'declib.Base'
        get.declaringType.typeArguments.get('T').name == 'java.lang.String'
        held.declaringType.typeArguments.get('T').name == 'java.lang.String'
    }

    void 'a substituted member is enclosed by the class declaring it, for its type annotations'() {
        given:
        List<String> enclosingClasses = []

        when: '''the member of a parameterised class is a new record, made by the substitution, and
                 was matched to its class by identity alone'''
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            def get = ctx.getClassElement('subst.Child').orElseThrow().findMethod('get').orElseThrow()
            def methodData = get.methodData
            assert methodData.parameters().first().resolvedType().name() == 'java.lang.String'
            enclosingClasses.addAll(ctx.annotationMetadataBuilder.buildHierarchy(methodData, true, false)
                .findAll { it.getClass().simpleName == 'ScalaClassData' }
                .collect { it.name() })
        }) {
            ScalaCompiler.buildClassElement('subst.Child', '''
package subst

@jakarta.inject.Named("base")
class Base[T]:
  def get(value: T): T = value

class Child extends Base[String]
''')
        }

        then:
        enclosingClasses == ['subst.Base']
    }

    void 'element annotation metadata factory preserves type-use and generic placeholder annotations'() {
        given:
        AnnotationMetadata typeMetadata = null
        AnnotationMetadata genericMetadata = null

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            ClassElement target = ctx.getClassElement('probe.Holder').orElseThrow()
            ClassElement returnType = target.findMethod('greet').orElseThrow().returnType
            GenericPlaceholderElement placeholder = target.declaredGenericPlaceholders.first()
            typeMetadata = ctx.elementAnnotationMetadataFactory.buildTypeAnnotations(returnType).annotationMetadata
            genericMetadata = ctx.elementAnnotationMetadataFactory.buildGenericTypeAnnotations(placeholder).annotationMetadata
        }) {
            ScalaCompiler.buildClassElement('probe.Holder', '''
package probe

@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
@java.lang.annotation.Target(Array(java.lang.annotation.ElementType.TYPE_USE))
class TypeMark extends scala.annotation.StaticAnnotation

@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
class BoundMark extends scala.annotation.StaticAnnotation

@BoundMark
trait Bounded

class Holder[T <: Bounded]:
  def greet(): String @TypeMark = "ok"
''')
        }

        then:
        typeMetadata.hasAnnotation('probe.TypeMark')
        genericMetadata.hasAnnotation('probe.BoundMark')
    }

    void 'buildHierarchy includes enclosing class hierarchy only when inheritTypeAnnotations is true'() {
        given:
        List<Object> inheritedHierarchy = []
        List<Object> directHierarchy = []

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            def method = ctx.getClassElement('probe.Service').orElseThrow()
                .findMethod('run')
                .orElseThrow()
            def methodData = ctx.sourceClassData('probe.Service').orElseThrow().methods().first()
            inheritedHierarchy.addAll(ctx.annotationMetadataBuilder.buildHierarchy(methodData, true, false))
            directHierarchy.addAll(ctx.annotationMetadataBuilder.buildHierarchy(methodData, false, false))
            assert method.name == 'run'
        }) {
            ScalaCompiler.buildClassElement('probe.Service', '''
package probe

@jakarta.inject.Singleton
class BaseService

class Service extends BaseService:
  def run(): String = "ok"
''')
        }

        then:
        inheritedHierarchy.any { it.toString().contains('probe.BaseService') }
        inheritedHierarchy.any { it.toString().contains('probe.Service') }
        !directHierarchy.any { it.toString().contains('probe.BaseService') }
        !directHierarchy.any { it.toString().contains('probe.Service') }
    }
}
