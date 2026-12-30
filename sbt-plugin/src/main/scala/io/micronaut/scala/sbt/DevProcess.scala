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

import sbt.ProjectRef

import java.io.File
import java.util.concurrent.TimeUnit
import scala.collection.mutable
import scala.io.Source
import scala.util.Using

/**
 * The development runtime of one project, which runs until sbt stops watching the project.
 */
private[sbt] final class DevProcess(name: String, val description: Any, command: () => JavaProgram.Command):

  // sbt's logger of a task is of no use once the task is done. These are read and written while holding the monitor.
  private var stopping = false
  private var process = start()

  private val supervisor = Thread(() => supervise(), s"micronaut-$name")
  supervisor.setDaemon(true)
  supervisor.start()

  private val shutdownHook = Thread(() => stopProcess(), s"micronaut-$name-shutdown")
  Runtime.getRuntime.addShutdownHook(shutdownHook)

  def isRunning: Boolean = supervisor.isAlive

  def stop(): Unit =
    try Runtime.getRuntime.removeShutdownHook(shutdownHook)
    catch case _: IllegalStateException => () // the JVM is exiting, and the hook does the same
    stopProcess()
    supervisor.join()

  private def stopProcess(): Unit =
    val running = synchronized {
      stopping = true
      process
    }
    running.destroy()
    if !running.waitFor(DevProcess.GracePeriod, TimeUnit.SECONDS) then running.destroyForcibly().waitFor()

  private def supervise(): Unit =
    var status = await()
    while status == DevProcess.Relaunch && synchronized {
        if !stopping then process = start()
        !stopping
      }
    do status = await()
    if !synchronized(stopping) then
      DevProcess.say(s"[warn] $name ended with status $status. It starts again with the next change.")

  /** Shows what the process prints until it ends. */
  private def await(): Int =
    val running = synchronized(process)
    // Not inheritIO: when the user runs sbt's client, the output of the server is not on the user's terminal.
    Using.resource(Source.fromInputStream(running.getInputStream))(_.getLines().foreach(DevProcess.say))
    running.waitFor()

  private def start(): Process =
    val started = command().start()
    started.getOutputStream.close()
    started

private[sbt] object DevProcess:

  /** The project and what runs for it. */
  final case class Key(project: ProjectRef, mode: String)

  /** The status with which the runtime asks to be started again, in a new JVM. */
  private val Relaunch = 3
  private val GracePeriod = 10L

  private val processes = mutable.Map.empty[Key, DevProcess]

  /**
   * Tells the runtime of a project that the build compiled a change, or starts it if it is not running or has to run
   * in another way.
   *
   * @param key the project and mode
   * @param description what it runs. A process with another description is replaced
   * @param command prepares and returns the command that starts the process
   * @param signal tells the running process of the change
   */
  def update(key: Key, description: Any)(command: () => JavaProgram.Command, signal: () => Unit): Unit = synchronized {
    processes.get(key) match
      case Some(process) if process.isRunning && process.description == description => signal()
      case previous =>
        previous.foreach(_.stop())
        processes(key) = DevProcess(s"${key.project.project} (${key.mode})", description, command)
  }

  def stop(key: Key): Unit = synchronized(processes.remove(key)).foreach(_.stop())

  /** Prints to the terminal of whoever is using sbt. */
  private def say(line: String): Unit = System.out.println(line)
