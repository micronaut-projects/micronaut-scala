package io.micronaut.scala.sbt.process

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class RegisteredProcessSpec extends Specification {

    @TempDir
    Path directory

    @AutoCleanup('destroyForcibly')
    Process program

    void "a program is found while it runs"() {
        given:
        def file = directory.resolve('process')

        expect:
        RegisteredProcess.find(file).empty

        when:
        program = start(file)

        then:
        program.inputReader().readLine() == 'started with one, two'
        RegisteredProcess.find(file).get() == program.toHandle()

        when: 'another one is started in its place'
        def second = start(file)

        then:
        second.waitFor(30, TimeUnit.SECONDS)
        second.exitValue() != 0
        RegisteredProcess.find(file).get() == program.toHandle()

        when: 'it cannot say that it ends'
        program.destroyForcibly().waitFor()

        then:
        RegisteredProcess.find(file).empty
    }

    void "another process that got the id is not taken for the program"() {
        given:
        def file = directory.resolve('process')
        program = start(directory.resolve('other'))
        Files.writeString(file, program.pid().toString())

        expect:
        program.alive
        RegisteredProcess.find(file).empty
    }

    private static Process start(Path file) {
        new ProcessBuilder(
            Path.of(System.getProperty('java.home'), 'bin', 'java').toString(),
            '-cp', System.getProperty('java.class.path'),
            RegisteredProcess.name, file.toString(), Waiting.name, 'one', 'two'
        ).redirectErrorStream(true).start()
    }

    static class Waiting {

        static void main(String[] args) {
            println("started with ${args.join(', ')}")
            System.in.read()
        }
    }
}
