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
import io.micronaut.scala.sbt.process.RegisteredProcess
import io.micronaut.testresources.buildtools.{
  MavenDependency,
  ModuleIdentifier,
  ServerFactory,
  ServerSettings,
  ServerUtils,
  TestResourcesClasspath,
  VersionInfo
}
import sbt.*
import sbt.Keys.*
import sbt.internal.util.MessageOnlyException
import sbt.librarymanagement.{DependencyResolution, UnresolvedWarningConfiguration, UpdateConfiguration}
import sbt.util.Digest

import java.io.{File, PrintWriter}
import java.lang.ProcessBuilder.Redirect
import java.net.{HttpURLConnection, ServerSocket, URI}
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.util.UUID
import java.util.concurrent.{TimeUnit, TimeoutException}
import scala.io.Source
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.{Try, Using}

/**
 * Runs a Micronaut Test Resources server for the tests and for development mode. The server starts what the application
 * needs and does not configure, such as a database.
 */
private[sbt] object TestResources:

  private val Group = "io.micronaut.testresources"
  private val Prefix = "micronaut-test-resources-"
  private val Client = s"${Prefix}client"

  private val server = SettingKey[TestResourcesServer]("micronautTestResourcesServer", "", KeyRanks.Invisible)

  /** The shared server, if the build uses it and it runs. A task, so that all that a command runs sees the same one. */
  @transient
  private val sharedServer =
    TaskKey[Option[TestResourcesServer.Connection]]("micronautTestResourcesSharedServer", "", KeyRanks.Invisible)

  def globalSettings: Seq[Setting[?]] = Seq(
    micronautTestResourcesEnabled := false,
    micronautTestResourcesVersion := VersionInfo.getVersion,
    micronautTestResourcesModules := Nil
  )

  def projectSettings: Seq[Setting[?]] = Seq(
    server := TestResourcesServer(directory.value),
    sharedServer := Def.uncached(if micronautTestResourcesEnabled.value then server.value.findSharedServer else None),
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
    Test / testOptions ++= aroundTests.value,
    // sbt takes the result of a test from its cache as long as the application is the same. The server is not part of it.
    Test / extraTestDigests ++= Def.uncached(identity.value.map(id => Digest.sha256Hash(id.getBytes(UTF_8))))
  )

  private def directory = Def.setting(target.value / "micronaut" / "test-resources")

  def clientJar(report: UpdateReport, c: Configuration): Option[File] = Application.jar(report, c, Group, Client)

  /** The options that lead the application to the server. */
  def clientOptions: Def.Initialize[Task[Seq[String]]] = Def.task {
    if micronautTestResourcesEnabled.value then server.value.clientOptions(sharedServer.value) else Nil
  }

  private def aroundTests: Def.Initialize[Task[Seq[TestOption]]] = Def.taskDyn {
    if micronautTestResourcesEnabled.value then
      Def.task {
        val tests = server.value
        val how = launch.value
        Seq(Tests.Setup(() => tests.acquire("tests", how)), Tests.Cleanup(() => tests.release("tests")))
      }
    else Def.task(Nil)
  }

  /** Identifies the server that the tests use, if they use one. */
  private def identity: Def.Initialize[Task[Option[String]]] = Def.taskDyn {
    sharedServer.value match
      // It keeps what it was started with, whatever the build says by now.
      case Some(shared)                                => Def.task(Some(shared.token))
      case None if micronautTestResourcesEnabled.value => Def.task(Some(contents.value.mkString("\n")))
      case None                                        => Def.task(None)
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
    val parts = modules.value
    val resolution = dependencyResolution.value
    val project = projectID.value
    val log = streams.value.log
    TestResourcesServer.Launch(
      java = JavaProgram.executable(javaHome.value),
      directory = baseDirectory.value,
      classpath = () => classpath(parts, resolution, project, log)
    )
  }

  /** The server, the modules that the dependencies of the application call for, and what the build adds. */
  private def modules: Def.Initialize[Task[Seq[ModuleID]]] = Def.task {
    val report = update.value
    val version = micronautTestResourcesVersion.value
    val application = Application.modules(report, Test)
    val inferred = TestResourcesClasspath
      .inferTestResourcesClasspath(
        application.map(module => MavenDependency(module.organization, module.name, module.revision)).asJava,
        version
      )
      .asScala
      .map(dependency => dependency.getGroup % dependency.getArtifact % dependency.getVersion)
      .toSeq
    val added = micronautTestResourcesModules.value.map(name => Group % s"$Prefix$name" % version)
    (inferred ++ added ++ libraries(report)).distinct
  }

  /** Identifies what a server that starts now consists of, without resolving it, which only happens when it starts. */
  private def contents: Def.Initialize[Task[Seq[String]]] = Def.task {
    modules.value.map(module => s"${module.organization}:${module.name}:${module.revision}") ++
      // The contents too, because a library that is being worked on keeps its version.
      Application.managedJars(TestResourcesService).value.map(_.data.contentHashStr)
  }

  /**
   * The libraries that the build adds, and what they depend on, with the versions of the platform. The server is resolved
   * without the platform, so none of them brings its dependencies again: those would have other versions.
   */
  private def libraries(report: UpdateReport): Seq[ModuleID] =
    for
      resolved <- report.configuration(ConfigRef(TestResourcesService.name)).toSeq.flatMap(_.modules)
      // Every configuration has the other projects of the build, which no repository has.
      if !resolved.evicted && resolved.artifacts.nonEmpty
    yield resolved.module.withConfigurations(None).intransitive()

  private def classpath(
      modules: Seq[ModuleID],
      resolution: DependencyResolution,
      project: ModuleID,
      log: Logger
  ): Seq[File] =
    val module = resolution.moduleDescriptor(
      project.withName(s"${project.name}-test-resources"),
      modules.toVector,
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

  def clientOptions(shared: Option[Connection]): Seq[String] =
    val connection = shared.getOrElse(Connection(port, token))
    Seq(
      s"-Dmicronaut.test.resources.server.uri=http://localhost:${connection.port}",
      s"-Dmicronaut.test.resources.server.access.token=${connection.token}",
      s"-Dmicronaut.test.resources.server.client.read.timeout=$ReadTimeout"
    )

  def findSharedServer: Option[Connection] = alone(sharedServer)

  /**
   * How to reach the shared server, if it runs. Another sbt may have started it, and anything may listen on
   * its port once it is gone, so what counts is its process.
   */
  private def sharedServer: Option[Connection] =
    findShared
      .flatMap(_ => settings(shared))
      .map(server => Connection(server.getPort, server.getAccessToken.orElse("")))
      .filter(server => ServerUtils.isServerStarted(server.port))

  private def findShared: Option[ProcessHandle] = RegisteredProcess.find(sharedProcess.toPath).toScala

  def acquire(user: String, launch: Launch): Unit = synchronized {
    if alone(sharedServer).isEmpty && !process.exists(_.isAlive) then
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
      forget(own)
  }

  /** Starts a server that keeps running when sbt exits. */
  def startShared(launch: Launch): String = alone {
    if sharedServer.isEmpty then
      // An sbt that was killed can leave one that no other sbt can reach.
      findShared.foreach(stop(_, shared))
      start(launch, shared, None, UUID.randomUUID().toString)
    sharedServer.fold("an unknown port")(server => s"http://localhost:${server.port}")
  }

  def stopShared(): Unit = alone {
    findShared.foreach(stop(_, shared))
    forget(shared)
  }

  /** Runs while no other sbt looks for, starts or stops the shared server. */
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
      if directory.getName.startsWith(OwnPrefix)
      pid <- directory.getName.stripPrefix(OwnPrefix).toLongOption
      if ProcessHandle.of(pid).isEmpty
    do IO.delete(directory)

  /** Asks a server to stop, which stops its containers first, and ends it if it does not. */
  private def stop(server: ProcessHandle, directory: File): Unit =
    if server.isAlive then
      val stops = Try(settings(directory).exists(requestStop)).getOrElse(false)
      if !stops then server.destroy()
      awaitExit(server)

  /** Deletes the files that have the token of a server that is gone. The sbt that started it may be gone as well. */
  private def forget(directory: File): Unit =
    IO.delete(directory / ServerUtils.PROPERTIES_FILE_NAME)
    JavaProgram.deleteArguments(directory)

  /** Does what `ServerUtils.stopServer` does, which would wait forever for a server that hangs. */
  private def requestStop(server: ServerSettings): Boolean =
    URI(s"http://localhost:${server.getPort}/stop").toURL.openConnection() match
      case connection: HttpURLConnection =>
        try
          connection.setConnectTimeout(AnswerTimeout)
          connection.setReadTimeout(AnswerTimeout)
          connection.setRequestMethod("POST")
          connection.setRequestProperty("Content-Type", MediaType)
          connection.setRequestProperty("Accept", MediaType)
          server.getAccessToken.ifPresent(connection.setRequestProperty("Access-Token", _))
          connection.setFixedLengthStreamingMode(0)
          connection.setDoOutput(true)
          connection.getOutputStream.close()
          connection.getResponseCode == HttpURLConnection.HTTP_OK
        finally connection.disconnect()

  private def awaitExit(server: ProcessHandle): Unit =
    try server.onExit().get(StopTimeout, TimeUnit.SECONDS)
    catch case _: TimeoutException => if server.destroyForcibly() then server.onExit().join()

  private def start(launch: Launch, directory: File, port: Option[Integer], token: String): Unit =
    // A server that is gone may have left its settings, and whatever has its port now would be asked for an answer.
    IO.delete(directory)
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
        val starter = directory / "starter"
        val started =
          if directory == shared then
            // A pipe to this sbt would break when it exits.
            program.registeredIn(sharedProcess, starter).command(directory).start(Redirect.to(log))
          else program.ownedBySbt(starter).command(directory).start()
        server = Some(started)
        if directory == own then
          process = server
          mirror(started, log)
        started.getOutputStream.close()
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
        server.foreach { server =>
          server.destroy()
          awaitExit(server.toHandle)
        }
        throw e

  /** Writes what the server prints to a file, and shows it: downloading an image can take minutes. */
  private def mirror(server: Process, log: File): Unit =
    val thread = Thread(
      () =>
        Using.resources(PrintWriter(log), Source.fromInputStream(server.getInputStream)) { (out, input) =>
          input.getLines().foreach { line =>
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

  /** How to reach the server in a directory, if the sbt that started it wrote all of it. */
  private def settings(directory: File): Option[ServerSettings] =
    // An empty file cannot be read. The timeout is what comes last.
    Try(ServerUtils.readServerSettings(directory.toPath).toScala).toOption.flatten
      .filter(server => server.getClientTimeout.isPresent && Ports.contains(server.getPort))

  /** How to reach a server. Each has a token of its own. */
  final class Connection(val port: Int, val token: String)

  /** How to start the server. Its classpath is only resolved when it starts. */
  final case class Launch(java: String, directory: File, classpath: () => Seq[File])

  private val Ports = 1 to 65535
  // In seconds. The first question a client asks is only answered once the container runs.
  private val ReadTimeout: Integer = 300
  private val StartTimeout = 120L
  // In milliseconds. The server answers before it stops.
  private val AnswerTimeout = 5000
  private val MediaType = "application/x-test-resources+binary"
  private val StopTimeout = 30L
