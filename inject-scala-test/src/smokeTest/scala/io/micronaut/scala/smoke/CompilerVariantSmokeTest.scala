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
package io.micronaut.scala.smoke

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.ConfigurationProperties
import jakarta.inject.Singleton

// Compiled by every published compiler-plugin variant, with that variant's own compiler and
// plugin jar, and then run. The parity suites only ever exercise the primary variant; this is
// what shows the others load in their compiler and produce beans an application can boot.

@ConfigurationProperties("smoke")
case class SmokeConfig(names: List[String] = Nil, greeting: Option[String] = None)

@Singleton
class Greeter(config: SmokeConfig) {
  def greet(): String = {
    val greeting = config.greeting.getOrElse("hello")
    config.names.map(name => s"$greeting $name").mkString(", ")
  }
}

object CompilerVariantSmokeTest {

  def main(args: Array[String]): Unit = {
    val properties = new java.util.LinkedHashMap[String, Object]()
    properties.put("smoke.names", java.util.List.of("scala", "micronaut"))
    properties.put("smoke.greeting", "hi")
    val context = ApplicationContext.run(properties)
    try {
      // The bean exists only if the plugin ran inside this compiler and wrote its definition;
      // the List and Option values only bind if runtime-scala's converters are registered.
      val greeting = context.getBean(classOf[Greeter]).greet()
      if (greeting != "hi scala, hi micronaut") {
        throw new AssertionError(s"Unexpected greeting: $greeting")
      }
      println(s"Compiler variant smoke test passed: $greeting")
    } finally {
      context.close()
    }
  }
}
