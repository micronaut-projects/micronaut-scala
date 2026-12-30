package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.IgnoreIf
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * How the shared server starts and stops, which needs no Docker as long as nobody asks it for a database.
 */
class SharedTestResourcesFunctionalSpec extends Specification {

    @AutoCleanup
    Sbt sbt = new Sbt('application')

    PollingConditions eventually = new PollingConditions(timeout: 60, delay: 0.5)

    void setup() {
        sbt.settings('micronautTestResourcesEnabled := true\n')
    }

    void "every sbt uses one shared server, and nothing else that listens on its port"() {
        when: 'two are asked to start it at the same time'
        sbt.run('update')
        def started = (1..2).collect { CompletableFuture.supplyAsync { sbt.run('micronautTestResourcesStart') } }*.get()
        def locations = started.collect { location(it) }
        def servers = sbt.leftRunning

        then:
        locations.toSet().size() == 1
        servers.size() == 1

        when: 'the server is killed, and its port goes to another program'
        servers.first().destroyForcibly()
        servers.first().onExit().get()
        def requests = new AtomicInteger()
        def other = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress('localhost', locations.first().port), 0)
        other.createContext('/') { exchange ->
            requests.incrementAndGet()
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        other.start()
        def stopped = sbt.run('micronautTestResourcesStop')
        def restarted = sbt.run('micronautTestResourcesStart')

        then: 'that program is not asked anything'
        stopped.status() == 0
        location(restarted) != locations.first()
        requests.get() == 0

        when:
        def settings = settings()
        sbt.run('micronautTestResourcesStop')

        then:
        sbt.leftRunning.empty
        !Files.exists(settings)
        arguments(settings.parent).empty

        cleanup:
        other?.stop(0)
    }

    void "a shared server whose settings were lost is replaced or stopped"() {
        given:
        sbt.run('micronautTestResourcesStart')

        when:
        def lost = sbt.leftRunning
        Files.delete(settings())
        sbt.run('micronautTestResourcesStart')
        def replacement = sbt.leftRunning

        then:
        lost.size() == 1
        replacement.size() == 1
        lost != replacement

        when: 'sbt was killed before it wrote them'
        Files.writeString(settings(), '')
        def started = sbt.run('micronautTestResourcesStart')
        def second = sbt.leftRunning

        then:
        started.status() == 0
        second.size() == 1
        second != replacement

        when: 'they have a port that does not exist'
        def settings = settings()
        def damaged = Files.readString(settings).replaceFirst(/localhost\\:\d+/, 'localhost\\\\:99999')
        Files.writeString(settings, damaged)
        def stopped = sbt.run('micronautTestResourcesStop')

        then:
        damaged.contains('localhost\\:99999')
        stopped.status() == 0
        sbt.leftRunning.empty
        !Files.exists(settings)
    }

    @IgnoreIf({ os.windows })
    void "a shared server that hangs is stopped, and the next one is not"() {
        given:
        sbt.run('micronautTestResourcesStart')
        def server = sbt.leftRunning.first()
        assert ['kill', '-STOP', server.pid().toString()].execute().waitFor() == 0

        when:
        def restarted = sbt.run('micronautTestResourcesStop', 'micronautTestResourcesStart')
        def next = sbt.leftRunning

        then:
        !server.alive
        next.size() == 1

        when:
        def again = sbt.run('micronautTestResourcesStart')

        then:
        location(again) == location(restarted)
        sbt.leftRunning == next
    }

    void "a server that cannot be started leaves no arguments"() {
        given:
        sbt.write('java.sbt', 'javaHome := Some(file("no-java"))')

        when:
        def started = sbt.run('micronautTestResourcesStart')

        then:
        started.status() == 1
        started.output().contains('Cannot run program')
        arguments(sbt.file('target/')).empty
    }

    void "a shared server does not start any more after it was stopped"() {
        given: 'sbt was killed when it had started the server, and the server has not registered'
        def arguments = startAndKill()
        def delayed = Files.copy(arguments, sbt.file('delayed'))

        when: 'another sbt stops it, and it has read its arguments by then'
        def stopped = sbt.run('micronautTestResourcesStop')
        def server = java(delayed)

        then:
        stopped.status() == 0
        !Files.exists(arguments)
        server.waitFor(30, TimeUnit.SECONDS)
        server.exitValue() != 0
        server.inputReader().text.contains('This start was cancelled')

        cleanup:
        server?.destroy()
    }

    void "a shared server that is slow to start does not take the place of the next one"() {
        given: 'sbt was killed twice when it had started the server, and neither server has registered'
        def first = startAndKill()
        def firstRead = Files.copy(first, sbt.file('delayed'))
        def second = startAndKill()
        def registration = sbt.output('test-resources/shared/process')
        def expected = Files.readString(registration)

        when: 'the first server goes on, whether it has read its arguments by then or not'
        def unread = java(first)
        def read = java(firstRead)

        then:
        unread.waitFor(30, TimeUnit.SECONDS)
        unread.exitValue() != 0
        read.waitFor(30, TimeUnit.SECONDS)
        read.exitValue() != 0
        read.inputReader().text.contains('This start was cancelled')
        Files.readString(registration) == expected

        when:
        def server = java(second)

        then:
        eventually.eventually { assert Files.readString(registration) == server.pid().toString() }

        when:
        def stopped = sbt.run('micronautTestResourcesStop')

        then:
        stopped.status() == 0
        !server.alive

        cleanup:
        unread?.destroy()
        read?.destroy()
        server?.destroy()
    }

    void "cleaning abandoned Test Resources directories leaves directories without the sbt prefix"() {
        given:
        assert sbt.run('micronautTestResourcesStart', 'micronautTestResourcesStop').status() == 0
        def base = Files.walk(sbt.file('target')).withCloseable { paths ->
            paths.filter { it.fileName.toString() == 'shared.lock' }.findFirst().orElseThrow().parent
        }
        def foreign = Files.createDirectories(base.resolve('999999999'))
        def abandoned = Files.createDirectories(base.resolve('sbt-999999999'))

        when:
        def result = sbt.run('test')

        then:
        result.status() == 0
        Files.isDirectory(foreign)
        !Files.exists(abandoned)
    }

    /**
     * Leaves what an sbt leaves that is killed when it has started the shared server, and before the server registers.
     *
     * @return The file with the arguments of the server
     */
    private Path startAndKill() {
        assert sbt.run('micronautTestResourcesStart').status() == 0
        sbt.leftRunning.each {
            it.destroyForcibly()
            it.onExit().get()
        }
        def registration = sbt.output('test-resources/shared/process')
        def arguments = arguments(registration.parent)
        assert arguments.size() == 1
        def start = Files.readAllLines(arguments.first()).find { it ==~ /"[0-9a-f-]{36}"/ }
        Files.writeString(registration, start.replace('"', ''))
        arguments.first()
    }

    private static List<Path> arguments(Path directory) {
        Files.walk(directory).withCloseable { files ->
            files.filter { it.fileName.toString().startsWith('arguments-') }.toList()
        }
    }

    private static Process java(Path arguments) {
        new ProcessBuilder(Path.of(System.getProperty('java.home'), 'bin', 'java').toString(), "@$arguments")
            .redirectErrorStream(true)
            .start()
    }

    private Path settings() {
        sbt.output('test-resources/shared/test-resources.properties')
    }

    private static URI location(Sbt.Result started) {
        assert started.status() == 0
        def message = (started.output() =~ /The Test Resources server runs at (\S+) until/)
        assert message.find(): started.output()
        new URI(message.group(1))
    }
}
