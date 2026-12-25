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
package io.micronaut.scala.processing

import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec

class ScalaIntrospectionDeclaringTypesSpec extends AbstractScalaTypeElementSpec {

    // https://github.com/micronaut-projects/micronaut-scala/issues/86
    void 'introspection includes overridden executable declarations in hierarchy order'() {
        given:
        def introspection = buildBeanIntrospection('test.StringHandler', '''
package test

import io.micronaut.context.annotation.Executable
import io.micronaut.core.annotation.Introspected

trait Described:
  def describe(): String

abstract class Handler[A] extends Described:
  @Executable
  override def describe(): String = "handler"

  @Executable
  def handle(argument: A): A

@Introspected(hierarchy = true)
class StringHandler extends Handler[String]:
  @Executable
  override def handle(argument: String): String = argument.trim
''')
        def hierarchy = introspection.getTypeHierarchy().orElseThrow()
        def child = introspection.beanType
        def base = child.classLoader.loadClass('test.Handler')
        def contract = child.classLoader.loadClass('test.Described')
        def methods = introspection.beanMethods.collectEntries { [(it.name): it] }

        expect:
        hierarchy.getDeclaringTypes(methods.handle) == [child, base]
        hierarchy.getDeclaringTypes(methods.describe) == [base, contract]
    }
}
