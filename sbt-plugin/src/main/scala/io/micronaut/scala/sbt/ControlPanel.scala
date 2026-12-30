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

import io.micronaut.scala.sbt.MicronautPlugin.autoImport.*
import sbt.*

import java.util.Properties

/**
 * Micronaut Control Panel, which development mode adds to the application.
 */
private[sbt] object ControlPanel:

  private val Group = "io.micronaut.controlpanel"
  private val Defaults = "micronaut-control-panel/micronaut-control-panel.properties"

  /** The panels that show something only for an application that uses one of the modules. */
  private val panels: Seq[(String, ModuleID => Boolean)] = Seq(
    "datasource" -> uses("io.micronaut.sql", "micronaut-jdbc"),
    "hibernate" -> uses("org.hibernate.orm", "hibernate-core"),
    "kafka" -> uses("io.micronaut.kafka", "micronaut-kafka"),
    "object-storage" -> uses("io.micronaut.objectstorage", "micronaut-object-storage-"),
    "cache" -> uses("io.micronaut.cache", "micronaut-cache-")
  )

  private def uses(group: String, name: String)(module: ModuleID): Boolean =
    module.organization == group && module.name.startsWith(name)

  /**
   * The modules to add.
   *
   * @param dependencies the dependencies the build declares
   */
  def modules(dependencies: Seq[ModuleID]): Seq[ModuleID] =
    val application = dependencies.filterNot(isOnlyForServer)
    val names = Seq("ui", "management") ++ panels.collect { case (name, used) if application.exists(used) => name }
    names.map(name => Group % s"micronaut-control-panel-$name" % "*" % MicronautDev)

  /** Whether only the Test Resources server has a dependency. Its configurations are like `test,runtime->default;compile`. */
  private def isOnlyForServer(dependency: ModuleID): Boolean =
    dependency.configurations.exists { mappings =>
      val declaredIn = mappings.split(';').flatMap(_.split("->", 2).head.split(',')).map(_.trim)
      declaredIn.forall(_ == TestResourcesService.name)
    }

  /**
   * Writes the settings of development mode, which the configuration of the application overrides.
   *
   * @param directory the directory to add to the classpath
   * @param modules the modules the application uses
   */
  def writeDefaults(directory: File, modules: Seq[ModuleID]): File =
    val properties = Properties()
    properties.setProperty("micronaut.control-panel.enabled", "true")
    properties.setProperty("micronaut.control-panel.path", "/control-panel")
    // The runtime guards the panel with a token of its own. An application with Micronaut Security decides itself.
    if !modules.exists(uses("io.micronaut.security", "micronaut-security")) then
      properties.setProperty("micronaut.control-panel.security.access", "ANONYMOUS")
    IO.write(properties, null, directory / Defaults)
    directory
