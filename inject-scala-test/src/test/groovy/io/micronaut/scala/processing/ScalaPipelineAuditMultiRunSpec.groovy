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

import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import io.micronaut.scala.processing.test.ScalaPipelineProbeVisitor

import java.nio.file.Files

/**
 * One compiler invocation can be several dotty {@code Run}s. A macro implemented in the same
 * compilation as a call to it suspends the calling unit, and {@code Driver.finish} compiles the
 * suspended units in a second {@code Run} of the same {@code ContextBase} -- the same shape an
 * IDE or REPL driver takes on every edit. dotty asks the plugin for its phases again for every
 * {@code Run} ({@code Plugins.addPluginPhases}, from {@code Run.compileUnits}), so each run must
 * process its own units in full, and nothing a run creates should outlive it.
 */
class ScalaPipelineAuditMultiRunSpec extends AbstractScalaTypeElementSpec {

    private static final List<ScalaCompiler.SourceFile> SUSPENDING = [
        ScalaCompiler.SourceFile.scala('multirun.Macros', '''
package multirun

import scala.quoted.*

object Macros:
  inline def greeting: String = ${ greetingImpl }
  def greetingImpl(using Quotes): Expr[String] = Expr("hello")

@jakarta.inject.Singleton
class First
'''),
        ScalaCompiler.SourceFile.scala('multirun.Second', '''
package multirun

@jakarta.inject.Singleton
class Second:
  def greet: String = Macros.greeting
''')
    ]

    void 'a unit compiled in a later run of the same compilation is still processed'() {
        given:
        Map<String, VisitorContext> contexts = [:]

        when:
        def output = null
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name.startsWith('multirun.')) {
                contexts[element.name] = context
            }
        }, {
            output = ScalaCompiler.compileToDirectory(SUSPENDING, ['-Xprint-suspension'])
        })

        then: 'both definitions were written'
        Files.exists(output.resolve('multirun/$First$Definition.class'))
        Files.exists(output.resolve('multirun/$Second$Definition.class'))

        and: 'by two runs, each with a visitor context of its own -- the suspension really happened'
        contexts.keySet().containsAll(['multirun.First', 'multirun.Second'])
        !contexts['multirun.First'].is(contexts['multirun.Second'])

        and: 'and the plugin implementation was loaded once for the compiler, not once per run'
        contexts['multirun.First'].getClass().classLoader.is(contexts['multirun.Second'].getClass().classLoader)
    }

    void 'the classloader a run processes with is released when the run is done'() {
        given:
        ClassLoader processingLoader = null

        when:
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name == 'released.Thing') {
                processingLoader = context.processingClassLoader
            }
        }, {
            buildClassLoader('released.Thing', 'package released\n\n@jakarta.inject.Singleton\nclass Thing\n')
        })

        then: 'it read the compilation classpath while processing'
        processingLoader instanceof URLClassLoader

        and: 'and it has been closed since, so the jars it opened are not held until a collection'
        processingLoader.findResource('jakarta/inject/Singleton.class') == null
    }
}
