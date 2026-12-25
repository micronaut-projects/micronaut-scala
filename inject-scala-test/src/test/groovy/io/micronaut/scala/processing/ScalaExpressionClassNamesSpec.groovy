/*
 * Copyright 2017-2026 original authors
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

import io.micronaut.scala.processing.test.ScalaCompiler
import io.micronaut.scala.processing.test.ScalaCompiler.SourceFile
import spock.lang.Specification

import java.nio.file.Files
import java.nio.file.Path

class ScalaExpressionClassNamesSpec extends Specification {

    // https://github.com/micronaut-projects/micronaut-scala/issues/88
    void "recompiling a bean in the same JVM preserves its generated class names"() {
        given:
        def sources = [SourceFile.scala('expressionnames.Limits', '''
package expressionnames

import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton

@Singleton
class Limits(
  @Value("#{ 12 * 2 }") val upper: Int,
  @Value("#{ 8 - 3 }") val lower: Int
)
''')]

        when:
        def first = classNames(ScalaCompiler.compileToDirectory(sources, []))
        def second = classNames(ScalaCompiler.compileToDirectory(sources, []))

        then:
        first.contains('$Limits$Definition.class')
        first == second
    }

    private static List<String> classNames(Path output) {
        Files.list(output.resolve('expressionnames')).withCloseable { files ->
            files.map { path -> path.fileName.toString() }
                .filter { name -> name.endsWith('.class') }
                .sorted()
                .toList()
        }
    }
}
