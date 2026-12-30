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
import io.micronaut.scala.sbt.process.ClassFiles
import sbt.*
import sbt.Keys.*
import sbt.internal.util.MessageOnlyException
import sbt.nio.Keys.watchOnTermination
import sbt.nio.Watch

import java.io.File.pathSeparator
import java.nio.file.Files
import java.util.{Arrays, Properties}

/**
 * Runs the application, or its tests, in the development runtime of Micronaut Core.
 *
 * The runtime has no Scala compiler. sbt compiles each change, and tells the runtime by touching a file that the
 * change is in the class directories.
 */
private[sbt] object DevMode:

  private val Micronaut = "io.micronaut"
  private val MainClass = "io.micronaut.dev.MicronautDevMain"
  private val Prefix = "micronaut.dev."
  private val TestLiveReloadPort = "35730"
  private val Dev = "dev"
  private val ContinuousTests = "test"

  def globalSettings: Seq[Setting[?]] = Seq(
    micronautDevSettings := Map.empty,
    micronautLiveReloadEnabled := true,
    micronautControlPanelEnabled := true,
    commands ++= Seq(
      watch(
        "micronautDev",
        "Runs the application in development mode and reloads it on every change.",
        micronautDevReload
      ),
      watch("micronautTest", "Runs the tests, and the affected ones again on every change.", micronautTestReload)
    )
  )

  def projectSettings: Seq[Setting[?]] = Seq(
    libraryDependencies ++= {
      val launcher =
        "micronaut-dev" +:
          (if scala.util.Properties.isMac then Seq("micronaut-runtime-osx") else Nil) ++:
          (if micronautLiveReloadEnabled.value then Seq("micronaut-dev-livereload") else Nil)
      launcher.map(Micronaut % _ % "*" % MicronautDev) ++
        (launcher :+ "micronaut-dev-test-report").map(Micronaut % _ % "*" % MicronautDevTest) :+
        "org.junit.platform" % "junit-platform-launcher" % "*" % MicronautDevTest
    },
    // Not libraryDependencies: what the build adds to those is only known once every setting has been evaluated.
    allDependencies ++= {
      if micronautControlPanelEnabled.value then ControlPanel.modules(allDependencies.value) else Nil
    },
    micronautDevReload := Def.uncached(reloadAfter(MicronautDev, Dev, application).value),
    micronautTestReload := Def.uncached(reloadAfter(Test, ContinuousTests, tests).value),
    micronautDevReload / watchOnTermination := stop(Dev).value,
    micronautTestReload / watchOnTermination := stop(ContinuousTests).value
  )

  /**
   * Validates the configuration, acquires Test Resources, and starts or signals the development runtime in order,
   * so that invalid configuration does not start a Test Resources server and the launcher sees the acquired server.
   */
  private def reloadAfter(
      configuration: Configuration,
      mode: String,
      launch: Def.Initialize[Task[Launch]]
  ): Def.Initialize[Task[Unit]] = Def.taskDyn {
    ConfigurationValidation.automatic(configuration).value
    Def.taskDyn {
      TestResources.acquire(mode).value
      Def.task(reload(DevProcess.Key(thisProjectRef.value, mode), launch.value))
    }
  }

  /**
   * How to start the runtime.
   *
   * @param classes where the build compiles to
   */
  private final case class Launch(
      program: JavaProgram,
      manifest: Map[String, String],
      classes: Seq[File],
      directory: File
  ):
    val trigger: File = directory / "reload"

    /**
     * What the runtime loads: a copy of the classes without TASTy, which only a compiler reads. A TASTy file changes with
     * every edit and is a resource to the runtime, which any test may use, so all of them would run every time. Each
     * class file has the identifier of its TASTy file, so the runtime would never find that just the body of a method
     * changed, which it can replace without starting the application again.
     */
    val reloadable: Seq[(File, File)] = classes.distinct.zipWithIndex.map { (compiled, index) =>
      compiled -> directory / "classes" / index.toString
    }

  private def reload(key: DevProcess.Key, launch: Launch): Unit =
    val directory = launch.directory
    IO.createDirectory(directory)
    launch.reloadable.foreach(copyWithoutTasty)
    val manifest = directory / "dev.properties"
    val entries = launch.manifest ++ Map(
      "reloadable" -> paths(launch.reloadable.map(_._2)),
      "build-tool" -> "sbt",
      "build-tool.trigger" -> launch.trigger.toString,
      "generations" -> (directory / "generations").toString
    )
    val program = launch.program.copy(arguments = Seq("--manifest", manifest.toString))
    DevProcess.update(key, program -> entries)(
      command = () =>
        val properties = Properties()
        entries.foreach((name, value) => properties.setProperty(Prefix + name, value))
        IO.write(properties, "Written by sbt-micronaut", manifest)
        IO.touch(launch.trigger)
        program.ownedBySbt(directory / "owned").command(directory)
      ,
      signal = () => IO.touch(launch.trigger)
    )

  private def copyWithoutTasty(from: File, to: File): Unit =
    def paths(directory: File) = directory.allPaths.get().flatMap(IO.relativize(directory, _)).filter(_.nonEmpty)
    IO.createDirectory(to)
    // Directories too, because a file can take the place of one.
    for path <- paths(to) if (from / path).isFile != (to / path).isFile || !(from / path).exists do IO.delete(to / path)
    for path <- paths(from) if (from / path).isFile && !path.endsWith(".tasty") do
      val contents = Files.readAllBytes((from / path).toPath)
      val reloadable = if path.endsWith(".class") then ClassFiles.withoutTasty(contents) else contents
      val target = to / path
      // not by the time of the file, which says nothing about one that sbt takes from its cache
      if !target.isFile || !Arrays.equals(Files.readAllBytes(target.toPath), reloadable) then
        IO.write(target, reloadable)

  private def application: Def.Initialize[Task[Launch]] = Def.task {
    val directory = target.value / "micronaut" / Dev
    val controlPanel =
      if micronautControlPanelEnabled.value then
        Seq(ControlPanel.writeDefaults(directory / "control-panel", Application.modules(update.value, MicronautDev)))
      else Nil
    val entries = common.value ++ Map(
      "main-class" -> (Compile / mainClass).value.getOrElse(
        throw MessageOnlyException("The application has no main class, or several: set Compile / mainClass")
      )
    )
    val program = launcher(MicronautDev).value
    Launch(
      program.copy(classpath = controlPanel ++ program.classpath),
      entries ++ micronautDevSettings.value,
      Application.classDirectories(Runtime).value,
      directory
    )
  }

  private def tests: Def.Initialize[Task[Launch]] = Def.task {
    val directory = target.value / "micronaut" / ContinuousTests
    val testClasses = (Test / classDirectory).value
    val entries = common.value ++ Map(
      "mode" -> "test",
      "test.sources.java" -> paths((Test / unmanagedSourceDirectories).value.filter(_.isDirectory)),
      "test.resources.config" -> paths((Test / unmanagedResourceDirectories).value.filter(_.isDirectory)),
      "test.reports" -> (directory / "reports").toString,
      "test.html-report" -> (directory / "html").toString,
      // apart from the one of micronautDev, which may be running
      "livereload.port" -> TestLiveReloadPort
    )
    val launch = Launch(
      launcher(MicronautDevTest).value,
      entries.filter((_, value) => value.nonEmpty) ++ micronautDevSettings.value,
      testClasses +: Application.classDirectories(Test).value,
      directory
    )
    // the directory in which the runtime looks for tests
    launch.copy(manifest = launch.manifest + ("test.compile.java.output" -> launch.reloadable.head._2.toString))
  }

  private def common: Def.Initialize[Task[Map[String, String]]] = Def.task {
    val resources = Application.resourceDirectories(Runtime).value
    def kind(name: String, directories: String*): (String, String) =
      s"resources.$name" -> paths(for r <- resources; d <- directories if (r / d).isDirectory yield r / d)
    val entries = Map(
      "project-dir" -> baseDirectory.value.toString,
      "compile.mode" -> "build-tool",
      // The runtime knows the languages it has a compiler for, and Scala is not among them. It only uses these
      // directories to tell that there is something for the build tool to compile.
      "sources.java" -> paths(Application.sourceDirectories(Runtime).value),
      "resources.config" -> paths(resources),
      kind("views", "views"),
      kind("static", "static", "public"),
      kind("i18n", "i18n")
    )
    entries.filter((_, value) => value.nonEmpty)
  }

  private def launcher(c: Configuration): Def.Initialize[Task[JavaProgram]] = Def.task {
    val libraries = Application.files(Application.libraries(c).value, fileConverter.value)
    val agent = Application
      .jar(update.value, c, Micronaut, "micronaut-dev")
      .getOrElse(throw MessageOnlyException("Development mode needs Micronaut 5.3 or later"))
    // The options of the tests already lead to the Test Resources server.
    val applicationOptions = TestResources.clientOptions.value ++ (Compile / run / javaOptions).value
    val testOptions = (Test / javaOptions).value
    val applicationVariables = (Compile / run / envVars).value
    val testVariables = (Test / envVars).value
    JavaProgram(
      java = JavaProgram.executable(javaHome.value),
      // As the JVM's agent, the runtime replaces the body of a method in the running application.
      options = Seq("--enable-native-access=ALL-UNNAMED", s"-javaagent:$agent") ++
        (if c == MicronautDev then applicationOptions else testOptions),
      classpath = libraries,
      mainClass = MainClass,
      arguments = Nil,
      directory = baseDirectory.value,
      environment = if c == MicronautDev then applicationVariables else testVariables
    )
  }

  private def paths(directories: Seq[File]): String = directories.distinct.mkString(pathSeparator)

  /** Ends what runs once sbt stops watching, and then goes on as sbt does, but keeps every command that is still to run. */
  private def stop(mode: String): Def.Initialize[(Watch.Action, String, Int, State) => State] = Def.setting {
    val key = DevProcess.Key(thisProjectRef.value, mode)
    val releaseTestResources = TestResources.release(mode).value
    (action, _, _, state) =>
      DevProcess.stop(key)
      releaseTestResources()
      action match
        case _: Watch.HandleError => state.fail
        // Before a reload, sbt has queued the reload and this watch.
        case _                    => state
  }

  private def watch(name: String, description: String, task: TaskKey[Unit]): Command =
    Command.command(name, description, description) { state =>
      val extracted = Project.extract(state)
      // sbt looks for a name in the build of the current project. Another build can have a project with the same one.
      def name(project: ProjectRef) =
        if project.build == extracted.currentRef.build then project.project else s"{${project.build}}${project.project}"
      // by the task, which only the plugin defines: a build can have its settings for all projects
      val micronaut = extracted.structure.allProjectRefs.filter(project => (project / task).get(extracted.structure.data).isDefined)
      // The root of a build with several projects usually is not an application itself, and a project that another one
      // depends on is a part of an application.
      val parts = micronaut.flatMap(extracted.get(buildDependencies).classpathTransitiveRefs(_)).toSet
      val applications = micronaut.filter(_ == extracted.currentRef) match
        case Nil     => micronaut.filterNot(parts)
        case current => current
      applications match
        case Seq(project) => s"~${name(project)}/${task.key.label}" :: state
        case Nil          => throw MessageOnlyException("No project of this build enables MicronautPlugin")
        case several      =>
          val names = several.map(project => s"project ${name(project)}").mkString(", ")
          throw MessageOnlyException(s"This build has several Micronaut applications. Choose one first: $names")
    }
