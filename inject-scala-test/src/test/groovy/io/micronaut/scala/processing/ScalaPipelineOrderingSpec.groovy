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

import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaVisitorOrderRecorder
import io.micronaut.scala.processing.visitor.ScalaProcessingEngine
import io.micronaut.scala.processing.visitor.ScalaUnchangedClasses

import java.nio.file.Files
import java.util.function.BiConsumer
import java.util.function.Function

/**
 * Bean definitions must never be generated without the type visitors having run.
 * Generating them first produces beans with no AOP, no introspections, no validation and
 * no user visitors -- and reports nothing at all, so the damage is silent.
 *
 * This is asserted against the engine rather than through a compilation because the
 * ordering used to depend on a unit-count heuristic in the phase wiring, and the point of
 * the fix is that no caller can get the order wrong any more.
 */
class ScalaPipelineOrderingSpec extends AbstractScalaTypeElementSpec {

    void 'a class which is not compiled again and cannot be read is an error, unless its source is compiled next (#invalidated, #failure)'() {
        given:
        def outputDirectory = Files.createTempDirectory('scala-unchanged').toFile()
        List<String> errors = []
        def engine = new ScalaProcessingEngine(
            outputDirectory,
            System.getProperty('micronaut.scala.test.classpath').split(File.pathSeparator).collect { new File(it) },
            [:],
            { null },
            { name -> if (name == 'demo.Broken') throw failure; null },
            { message, element -> },
            { message, element -> },
            { message, element -> errors << message }
        )
        engine.unchangedClasses = [
            names        : { ['demo.Broken'] },
            packageObject: { null },
            documentation: { null },
            constantValue: { nativeType, value -> value },
            isInvalidated: { invalidated }
        ] as ScalaUnchangedClasses

        when:
        engine.processTypeVisitors()

        then:
        errors == expected

        cleanup:
        engine.close()
        outputDirectory.deleteDir()

        where:
        invalidated | failure                            | expected
        true        | new IllegalStateException('odd')   | []
        false       | new IllegalStateException('odd')   | ['Error reading [demo.Broken], which is not compiled again: java.lang.IllegalStateException: odd']
        false       | new AssertionError((Object) 'odd') | ['Error reading [demo.Broken], which is not compiled again: java.lang.AssertionError: odd']
    }

    void 'generating bean definitions runs the type visitors first'() {
        given:
        def outputDirectory = Files.createTempDirectory('micronaut-scala-pipeline').toFile()
        def classpath = System.getProperty('micronaut.scala.test.classpath')
                .split(File.pathSeparator)
                .findAll { it }
                .collect { new File(it) }
        def noop = { String message, Object element -> } as BiConsumer<String, Object>
        // No compiler Context here, so neither an annotation type nor a classpath class can be
        // resolved on demand.
        def noAnnotationTypes = { String name -> null } as Function
        def noClasspathClasses = { String name -> null } as Function

        when: 'bean definition generation is driven without processTypeVisitors() ever being called'
        def events = ScalaVisitorOrderRecorder.withRecording {
            def engine = new ScalaProcessingEngine(outputDirectory, classpath, [:], noAnnotationTypes, noClasspathClasses, noop, noop, noop)
            engine.processBeanDefinitions()
            ScalaVisitorOrderRecorder.events()
        }

        then: 'the visitor pass ran anyway'
        events.contains('high-start')
        events.contains('high-finish')

        cleanup:
        outputDirectory.deleteDir()
    }

    void 'the type visitor pass runs only once'() {
        given:
        def outputDirectory = Files.createTempDirectory('micronaut-scala-pipeline').toFile()
        def classpath = System.getProperty('micronaut.scala.test.classpath')
                .split(File.pathSeparator)
                .findAll { it }
                .collect { new File(it) }
        def noop = { String message, Object element -> } as BiConsumer<String, Object>
        // No compiler Context here, so neither an annotation type nor a classpath class can be
        // resolved on demand.
        def noAnnotationTypes = { String name -> null } as Function
        def noClasspathClasses = { String name -> null } as Function

        when: 'the visitor pass is requested explicitly and then again through generation'
        def events = ScalaVisitorOrderRecorder.withRecording {
            def engine = new ScalaProcessingEngine(outputDirectory, classpath, [:], noAnnotationTypes, noClasspathClasses, noop, noop, noop)
            engine.processTypeVisitors()
            engine.processBeanDefinitions()
            ScalaVisitorOrderRecorder.events()
        }

        then: 'visitors are not started twice'
        events.count { it == 'high-start' } == 1
        events.count { it == 'high-finish' } == 1

        cleanup:
        outputDirectory.deleteDir()
    }
}
