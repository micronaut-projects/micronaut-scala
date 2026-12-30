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

import io.micronaut.scala.sbt.process.{OwnedProcess, RegisteredProcess}
import sbt.*
import sbt.Keys.*

import java.io.File.pathSeparator
import java.lang.ProcessBuilder.Redirect
import java.util.UUID
import scala.io.Source
import scala.util.Using

/**
 * A Java program with its own process.
 *
 * @param java the executable
 * @param options the options of the JVM
 * @param classpath the classpath
 * @param mainClass the class to start
 * @param arguments the arguments of the program
 * @param directory the working directory
 * @param environment the variables added to sbt's own environment
 */
private[sbt] final case class JavaProgram(
    java: String,
    options: Seq[String],
    classpath: Seq[File],
    mainClass: String,
    arguments: Seq[String],
    directory: File,
    environment: Map[String, String] = Map.empty
):

  /**
   * The command that starts the program. Everything but the executable goes into a file, because a classpath can be
   * longer than what Windows accepts on a command line. Each command has a file of its own: a program that is slow to
   * start may outlive the sbt that started it, and must not read what another sbt has written since.
   *
   * @param directory where the file is written
   */
  def command(directory: File): JavaProgram.Command =
    val argumentFile = directory / s"${JavaProgram.ArgumentFile}${UUID.randomUUID()}"
    val all = (options :+ "-cp" :+ classpath.mkString(pathSeparator) :+ mainClass) ++ arguments
    IO.writeLines(argumentFile, all.map(JavaProgram.quoted))
    JavaProgram.Command(java, argumentFile, this.directory, environment)

  /**
   * The same program, which exits when sbt does, even when sbt is killed.
   *
   * @param directory where the class that watches sbt is written
   */
  def ownedBySbt(directory: File): JavaProgram =
    startedBy(classOf[OwnedProcess], directory, Seq(ProcessHandle.current().pid().toString))

  /**
   * The same program, for one start. `RegisteredProcess.find` finds it for as long as it runs.
   *
   * @param file the file to find the program by
   * @param directory where the class that registers the program is written
   */
  def registeredIn(file: File, directory: File): JavaProgram =
    val start = UUID.randomUUID().toString
    IO.write(file, start)
    startedBy(classOf[RegisteredProcess], directory, Seq(file.getAbsolutePath, start))

  private def startedBy(starter: Class[?], directory: File, starterArguments: Seq[String]): JavaProgram =
    val name = starter.getName
    val path = name.replace('.', '/') + ".class"
    val classFile = starter.getClassLoader.getResourceAsStream(path)
    try IO.transfer(classFile, directory / path)
    finally classFile.close()
    copy(
      classpath = classpath :+ directory,
      mainClass = name,
      arguments = (starterArguments :+ mainClass) ++ arguments
    )

private[sbt] object JavaProgram:

  private val ArgumentFile = "arguments-"

  /** Deletes the argument files that are left in a directory. */
  def deleteArguments(directory: File): Unit = IO.delete(IO.listFiles(directory, GlobFilter(s"$ArgumentFile*")))

  /** How to start a process whose output and errors arrive in one stream. */
  final case class Command(java: String, argumentFile: File, directory: File, environment: Map[String, String]):

    def start(output: Redirect = Redirect.PIPE): Process =
      val builder = ProcessBuilder(java, s"@$argumentFile").directory(directory).redirectErrorStream(true).redirectOutput(output)
      environment.foreach(builder.environment().put(_, _))
      val process =
        try builder.start()
        catch
          case e: Throwable =>
            IO.delete(argumentFile)
            throw e
      process.onExit().thenRun(() => IO.delete(argumentFile))
      process

    /** Runs the program to its end, and returns its status and what it printed. */
    def run(): (Int, Seq[String]) =
      val process = start()
      process.getOutputStream.close()
      val lines = Using.resource(Source.fromInputStream(process.getInputStream))(_.getLines().toList)
      (process.waitFor(), lines)

  /** An argument as a line of an argument file. */
  def quoted(argument: String): String =
    "\"" + argument.flatMap {
      case '\\' => "\\\\"
      case '"'  => "\\\""
      case '\n' => "\\n"
      case '\r' => "\\r"
      case c    => c.toString
    } + "\""

  /** The `java` of the project's `javaHome`, or of the JVM that runs sbt. */
  def executable(home: Option[File]): String =
    val name = if scala.util.Properties.isWin then "java.exe" else "java"
    (home.getOrElse(file(sys.props("java.home"))) / "bin" / name).getAbsolutePath
