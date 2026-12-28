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
package io.micronaut.scala.sbt

import java.util.Properties

/**
 * The versions this plugin was built with.
 */
private[sbt] object Versions:

  private val versions: Properties =
    val properties = Properties()
    val resource = getClass.getResourceAsStream("versions.properties")
    try properties.load(resource)
    finally resource.close()
    properties

  val micronautScala: String = versions.getProperty("micronaut-scala")
  val reachabilityMetadata: String = versions.getProperty("graalvm-reachability-metadata")
