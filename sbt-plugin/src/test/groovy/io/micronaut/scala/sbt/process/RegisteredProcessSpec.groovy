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
        Files.writeString(file, 'first')
        program = start(file, 'first')

        then:
        program.inputReader().readLine() == 'started with one, two'
        RegisteredProcess.find(file).get() == program.toHandle()

        when: 'another one is started in its place'
        def second = start(file, 'second')

        then:
        isRefused(second)
        RegisteredProcess.find(file).get() == program.toHandle()

        when: 'it cannot say that it ends'
        program.destroyForcibly().waitFor()

        then:
        RegisteredProcess.find(file).empty
    }

    void "another process that got the id is not taken for the program"() {
        given:
        def file = directory.resolve('process')
        def other = Files.writeString(directory.resolve('other'), 'first')
        program = start(other, 'first')
        Files.writeString(file, program.pid().toString())

        expect:
        program.alive
        RegisteredProcess.find(file).empty
    }

    void "a program does not run once it was looked for before it registered"() {
        given:
        def file = Files.writeString(directory.resolve('process'), 'first')

        when: 'sbt is killed after it started the program, and another one looks for it'
        def found = RegisteredProcess.find(file)
        def delayed = start(file, 'first')

        then:
        found.empty
        isRefused(delayed)

        when: 'the other one starts the program again'
        Files.writeString(file, 'second')
        delayed = start(file, 'first')

        then:
        isRefused(delayed)

        when:
        program = start(file, 'second')

        then:
        program.inputReader().readLine() == 'started with one, two'
        RegisteredProcess.find(file).get() == program.toHandle()
    }

    /** Waits for a program that ends before its main class is reached. */
    private static void isRefused(Process process) {
        try {
            assert process.waitFor(30, TimeUnit.SECONDS): 'the program runs'
            assert process.exitValue() != 0
            assert process.inputReader().readLines().join('\n').contains('This start was cancelled')
        } finally {
            process.destroyForcibly()
        }
    }

    private Process start(Path file, String start) {
        // The classpath is longer than what Windows accepts on a command line.
        def arguments = Files.write(directory.resolve("arguments-$start"), [
            '-cp', System.getProperty('java.class.path'),
            RegisteredProcess.name, file.toString(), start, Waiting.name, 'one', 'two'
        ].collect { '"' + it.replace('\\', '\\\\') + '"' })
        new ProcessBuilder(Path.of(System.getProperty('java.home'), 'bin', 'java').toString(), "@$arguments")
            .redirectErrorStream(true)
            .start()
    }

    static class Waiting {

        static void main(String[] args) {
            println("started with ${args.join(', ')}")
            System.in.read()
        }
    }
}
