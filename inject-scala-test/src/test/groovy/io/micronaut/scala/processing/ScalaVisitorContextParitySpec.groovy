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
        }) {
            ScalaCompiler.buildClassElement('probe.Target', '''
package probe
class Target
''')
        }

        then:
        threwUnsupported
        !sharedMutated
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
