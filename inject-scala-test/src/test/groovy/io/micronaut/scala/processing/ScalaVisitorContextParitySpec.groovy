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

    void 'getClassElement honors custom ElementAnnotationMetadataFactory without mutating shared metadata'() {
        given:
        boolean threwUnsupported = false
        boolean sharedMutated = true
        boolean methodThrewUnsupported = false
        boolean sharedMethodMutated = true

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            def readOnlyFactory = ctx.elementAnnotationMetadataFactory.readOnly()
            ClassElement readOnlyElement = ctx.getClassElement('probe.Target', readOnlyFactory).orElseThrow()
            try {
                readOnlyElement.annotate('probe.Marker')
            } catch (UnsupportedOperationException ignored) {
                threwUnsupported = true
            }
            sharedMutated = ctx.getClassElement('probe.Target').orElseThrow().hasAnnotation('probe.Marker')
            try {
                readOnlyElement.findMethod('run').orElseThrow().annotate('probe.Marker')
            } catch (UnsupportedOperationException ignored) {
                methodThrewUnsupported = true
            }
            sharedMethodMutated = ctx.getClassElement('probe.Target').orElseThrow()
                .findMethod('run').orElseThrow().hasAnnotation('probe.Marker')
        }) {
            ScalaCompiler.buildClassElement('probe.Target', '''
package probe
class Target:
  def run(): Unit = ()
''')
        }

        then:
        threwUnsupported
        !sharedMutated

        and: 'its methods are read-only too, and the shared method is left as it was'
        methodThrewUnsupported
        !sharedMethodMutated
    }

    void 'every member reached through a read-only class element is read-only and readable'() {
        given:
        Map<String, Boolean> threw = [:]
        Map<String, Boolean> sharedMutated = [:]
        String optionalDefault = null

        when:
        ScalaVisitorContextCaptureVisitor.withConsumer({ VisitorContext ctx ->
            def readOnlyFactory = ctx.elementAnnotationMetadataFactory.readOnly()
            def attempt = { String key, Closure write ->
                try {
                    write()
                    threw[key] = false
                } catch (UnsupportedOperationException ignored) {
                    threw[key] = true
                }
            }
            ClassElement target = ctx.getClassElement('ro.Target', readOnlyFactory).orElseThrow()
            attempt('constructor') { target.primaryConstructor.orElseThrow().annotate('ro.Marker') }
            sharedMutated.constructor = ctx.getClassElement('ro.Target').orElseThrow()
                .primaryConstructor.orElseThrow().hasAnnotation('ro.Marker')

            ClassElement box = ctx.getClassElement('ro.Box', readOnlyFactory).orElseThrow()
                .withTypeArguments([ctx.getClassElement('java.lang.String').orElseThrow()])
            attempt('parameterised') { box.findMethod('get').orElseThrow().annotate('ro.Marker') }
            sharedMutated.parameterised = ctx.getClassElement('ro.Box').orElseThrow()
                .findMethod('get').orElseThrow().hasAnnotation('ro.Marker')

            optionalDefault = ctx.getClassElement('ro.Settings', readOnlyFactory).orElseThrow()
                .findMethod('getName').orElseThrow()
                .methodAnnotationMetadata.stringValue('io.micronaut.core.bind.annotation.Bindable', 'defaultValue')
                .orElse(null)
        }) {
            ScalaCompiler.buildClassElement('ro.Target', '''
package ro

class Marker extends scala.annotation.StaticAnnotation

class Target(val size: Int)

class Box[T]:
  def get(value: T): T = value

@io.micronaut.context.annotation.ConfigurationProperties("settings")
trait Settings:
  def getName(): Option[String]
''')
        }

        then: 'a constructor, and a method of a parameterised view, cannot be annotated'
        threw.constructor
        threw.parameterised
        !sharedMutated.constructor
        !sharedMutated.parameterised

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
