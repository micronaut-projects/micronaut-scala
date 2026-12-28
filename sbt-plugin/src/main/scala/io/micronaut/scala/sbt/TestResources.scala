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
import io.micronaut.testresources.buildtools.{
  MavenDependency,
  ModuleIdentifier,
  ServerFactory,
  ServerUtils,
  TestResourcesClasspath,
  VersionInfo
}
import sbt.*
import sbt.Keys.*
import sbt.internal.util.MessageOnlyException
import sbt.librarymanagement.{DependencyResolution, UnresolvedWarningConfiguration, UpdateConfiguration}

import java.io.{File, IOException, PrintWriter}
import java.net.ServerSocket
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.util.UUID
import java.util.concurrent.{TimeUnit, TimeoutException}
import scala.io.Source
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.Using

/**
 * Runs a Micronaut Test Resources server for the tests and for development mode. The server starts what the application
 * needs and does not configure, such as a database.
 */
private[sbt] object TestResources:

  private val Group = "io.micronaut.testresources"
  private val Prefix = "micronaut-test-resources-"
  private val Client = s"${Prefix}client"

  private val server = SettingKey[TestResourcesServer]("micronautTestResourcesServer", "", KeyRanks.Invisible)

  def globalSettings: Seq[Setting[?]] = Seq(
    micronautTestResourcesEnabled := false,
    micronautTestResourcesVersion := VersionInfo.getVersion,
    micronautTestResourcesModules := Nil
  )

  def projectSettings: Seq[Setting[?]] = Seq(
    server := TestResourcesServer(directory.value),
    // Without what is there, a server that runs could no longer be found and stopped.
    cleanKeepFiles += directory.value,
    libraryDependencies ++= {
      val client = Group % Client % micronautTestResourcesVersion.value
      if micronautTestResourcesEnabled.value then Seq(client % Test, client % MicronautDev) else Nil
    },
    micronautTestResourcesStart := Def.uncached {
      val location = server.value.startShared(launch.value)
      streams.value.log.info(s"The Test Resources server runs at $location until micronautTestResourcesStop")
    },
    micronautTestResourcesStop := Def.uncached(server.value.stopShared()),
    // Another sbt uses another port.
    Test / javaOptions ++= Def.uncached(clientOptions.value),
    Test / testOptions ++= {
      if micronautTestResourcesEnabled.value then
        val tests = server.value
        val how = launch.value
        Seq(Tests.Setup(() => tests.acquire("tests", how)), Tests.Cleanup(() => tests.release("tests")))
      else Nil
    }
  )

  private def directory = Def.setting(target.value / "micronaut" / "test-resources")

  def clientJar(report: UpdateReport, c: Configuration): Option[File] = Application.jar(report, c, Group, Client)

  /** The options that lead the application to the server. */
  def clientOptions: Def.Initialize[Task[Seq[String]]] = Def.task {
    if micronautTestResourcesEnabled.value then server.value.clientOptions else Nil
  }

  /** Starts the server, if the build uses it, for as long as something runs. */
  def acquire(user: String): Def.Initialize[Task[Unit]] = Def.taskDyn {
    if micronautTestResourcesEnabled.value then Def.task(server.value.acquire(user, launch.value))
    else Def.task(())
  }

  def release(user: String): Def.Initialize[() => Unit] = Def.setting {
    val running = server.value
    () => running.release(user)
  }

  private def launch: Def.Initialize[Task[TestResourcesServer.Launch]] = Def.task {
    val modules = Application.modules(update.value, Test)
    val version = micronautTestResourcesVersion.value
    val added = micronautTestResourcesModules.value.map(name => Group % s"$Prefix$name" % version)
    val resolution = dependencyResolution.value
    val project = projectID.value
    val log = streams.value.log
    TestResourcesServer.Launch(
      java = JavaProgram.executable(javaHome.value),
      directory = baseDirectory.value,
      classpath = () => classpath(modules, version, added, resolution, project, log)
    )
  }

  /** The server and the modules that the dependencies of the application call for. */
  private def classpath(
      application: Seq[ModuleID],
      version: String,
      added: Seq[ModuleID],
      resolution: DependencyResolution,
      project: ModuleID,
      log: Logger
  ): Seq[File] =
    val inferred = TestResourcesClasspath
      .inferTestResourcesClasspath(
        application.map(module => MavenDependency(module.organization, module.name, module.revision)).asJava,
        version
      )
      .asScala
      .map(dependency => dependency.getGroup % dependency.getArtifact % dependency.getVersion)
    val module = resolution.moduleDescriptor(
      project.withName(s"${project.name}-test-resources"),
      (inferred ++ added).distinct.toVector,
      None
    )
    resolution.update(module, UpdateConfiguration(), UnresolvedWarningConfiguration(), log) match
      case Left(warning) => throw warning.resolveException
      case Right(report) =>
        val allowed =
          for
            resolved <- report.configuration(Runtime).toSeq.flatMap(_.modules).filterNot(_.evicted)
            id = ModuleIdentifier(resolved.module.organization, resolved.module.name)
            if TestResourcesClasspath.isDependencyAllowedOnServerClasspath(id)
            (artifact, file) <- resolved.artifacts
            if artifact.extension == "jar"
          yield file
        allowed.distinct

/**
 * The Test Resources servers of a project: the one that this sbt runs while something uses it, and the one that every sbt
 * shares until it is told to stop.
 *
 * @param directory where the settings and the logs of the servers are
 */
private[sbt] final class TestResourcesServer(directory: File):

  import TestResourcesServer.*

  // Another sbt that works on the same project has a server of its own, because this one ends with what this sbt runs.
  private val own = directory / s"$OwnPrefix${ProcessHandle.current().pid()}"
  private val shared = directory / "shared"
  private val sharedProcess = shared / "process"

  // The same for the whole session, so that the options of the tests stay the same and sbt keeps their JVM.
  private lazy val port: Integer = Using.resource(ServerSocket(0))(_.getLocalPort)
  private val token = UUID.randomUUID().toString

  private var users = Set.empty[String]
  private var process: Option[Process] = None

  def clientOptions: Seq[String] =
    val (serverPort, serverToken) = sharedServer.getOrElse((port, token))
    Seq(
      s"-Dmicronaut.test.resources.server.uri=http://localhost:$serverPort",
      s"-Dmicronaut.test.resources.server.access.token=$serverToken",
      s"-Dmicronaut.test.resources.server.client.read.timeout=$ReadTimeout"
    )

  /**
   * The port and the token of the shared server, if it runs. Another sbt may have started it, and anything may listen on
   * its port once it is gone, so what counts is its process.
   */
  private def sharedServer: Option[(Integer, String)] =
    Option
      .when(running(sharedProcess).isDefined)(shared.toPath)
      .flatMap(ServerUtils.readServerSettings(_).toScala)
      .map(server => (Integer.valueOf(server.getPort), server.getAccessToken.orElse("")))
      .filter((port, _) => ServerUtils.isServerStarted(port))

  def acquire(user: String, launch: Launch): Unit = synchronized {
    if sharedServer.isEmpty && !process.exists(_.isAlive) then
      deleteAbandoned()
      start(launch, own, Some(port), token)
      if !process.exists(_.isAlive) then
        throw MessageOnlyException(s"Another program took port $port. Start sbt again to use another one")
    users += user
  }

  def release(user: String): Unit = synchronized {
    val used = users(user)
    users -= user
    if used && users.isEmpty then
      process.foreach(server => stop(server.toHandle, own))
      process = None
  }

  /** Starts a server that keeps running when sbt exits. */
  def startShared(launch: Launch): String = alone {
    if sharedServer.isEmpty then
      // An sbt that was killed can leave one that has not told its port.
      running(sharedProcess).foreach(stop(_, shared))
      // with the settings of a server that is gone, which would be asked whether it runs
      IO.delete(shared)
      start(launch, shared, None, UUID.randomUUID().toString)
    sharedServer.fold("an unknown port")((port, _) => s"http://localhost:$port")
  }

  def stopShared(): Unit = alone(running(sharedProcess).foreach(stop(_, shared)))

  /** Runs while no other sbt starts or stops the shared server. */
  private def alone[A](action: => A): A = synchronized {
    IO.createDirectory(directory)
    val file = (directory / "shared.lock").toPath
    Using.resource(FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) { channel =>
      Using.resource(channel.lock())(_ => action)
    }
  }

  /** Deletes what is left of each sbt that was killed. */
  private def deleteAbandoned(): Unit =
    for
      directory <- IO.listFiles(directory)
      pid <- directory.getName.stripPrefix(OwnPrefix).toLongOption
      if ProcessHandle.of(pid).isEmpty
    do IO.delete(directory)

  /** Asks a server to stop, which stops its containers first, and ends it if it does not. */
  private def stop(server: ProcessHandle, directory: File): Unit =
    if server.isAlive then
      try
        if ServerUtils.readServerSettings(directory.toPath).isPresent then ServerUtils.stopServer(directory.toPath)
        else server.destroy()
      catch case _: IOException => server.destroy()
      try server.onExit().get(StopTimeout, TimeUnit.SECONDS)
      catch case _: TimeoutException => if server.destroyForcibly() then server.onExit().join()

  private def start(launch: Launch, directory: File, port: Option[Integer], token: String): Unit =
    IO.createDirectory(directory)
    val log = directory / "server.log"
    var server = Option.empty[Process]
    val factory = new ServerFactory:

      override def startServer(parameters: ServerUtils.ProcessParameters): Unit =
        val properties = parameters.getSystemProperties.asScala.toSeq.map {
          case (name, null)  => s"-D$name"
          case (name, value) => s"-D$name=$value"
        }
        val program = JavaProgram(
          java = launch.java,
          options = parameters.getJvmArguments.asScala.toSeq ++ properties,
          classpath = parameters.getClasspath.asScala.toSeq,
          mainClass = parameters.getMainClass,
          arguments = parameters.getArguments.asScala.toSeq,
          directory = launch.directory
        )
        val started =
          if directory == shared then
            // A pipe to this sbt would break when it exits.
            val detached = program.command(directory / "arguments").builder.redirectOutput(log).start()
            IO.write(sharedProcess, identity(detached.toHandle))
            detached
          else
            val owned = program.ownedBySbt(directory / "owned").command(directory / "arguments").start()
            mirror(owned, log)
            process = Some(owned)
            owned
        started.getOutputStream.close()
        server = Some(started)
        port.foreach { port =>
          val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(StartTimeout)
          while !ServerUtils.isServerStarted(port) && System.nanoTime() < deadline do waitFor(Duration.ofMillis(100))
        }

      override def waitFor(duration: Duration): Unit =
        Thread.sleep(duration.toMillis)
        if server.exists(!_.isAlive) then
          throw MessageOnlyException(s"The Test Resources server did not start. Its log is in $log")

    try
      ServerUtils.startOrConnectToExistingServer(
        port.orNull,
        (directory / "port").toPath,
        directory.toPath,
        token,
        launch.classpath().asJava,
        ReadTimeout,
        null,
        factory
      )
    catch
      case e: Throwable =>
        // Nothing knows how to stop it.
        server.foreach(_.destroy())
        throw e

  /** Writes what the server prints to a file, and shows it: downloading an image can take minutes. */
  private def mirror(server: Process, log: File): Unit =
    val thread = Thread(
      () =>
        Using.resource(PrintWriter(log)) { out =>
          Source.fromInputStream(server.getInputStream).getLines().foreach { line =>
            out.println(line)
            out.flush()
            System.out.println(s"[test-resources] $line")
          }
        },
      "micronaut-test-resources"
    )
    thread.setDaemon(true)
    thread.start()

private[sbt] object TestResourcesServer:

  private val OwnPrefix = "sbt-"

  // Systems compute when a process started from the time of their clock, which may have been set since.
  private val ClockTolerance = Duration.ofMinutes(1)

  private def startTime(process: ProcessHandle): Long = process.info().startInstant().toScala.fold(0L)(_.toEpochMilli)

  /** What [[running]] needs to tell a process from a later one with the same id. */
  private def identity(process: ProcessHandle): String = s"${process.pid()} ${startTime(process)}"

  /** The process that a file identifies, if it runs. */
  private def running(file: File): Option[ProcessHandle] =
    val written = if file.isFile then IO.read(file).split(' ').flatMap(_.toLongOption) else Array.empty[Long]
    written match
      case Array(pid, started) =>
        ProcessHandle.of(pid).toScala.filter { process =>
          process.isAlive && (startTime(process) - started).abs < ClockTolerance.toMillis
        }
      case _ => None

  /** How to start the server. Its classpath is only resolved when it starts. */
  final case class Launch(java: String, directory: File, classpath: () => Seq[File])

  // In seconds. The first question a client asks is only answered once the container runs.
  private val ReadTimeout: Integer = 300
  private val StartTimeout = 120L
  private val StopTimeout = 30L
