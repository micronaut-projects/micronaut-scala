package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.Requires
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Requires({ Docker.AVAILABLE })
class TestResourcesFunctionalSpec extends Specification {

    @AutoCleanup
    Sbt sbt = new Sbt('application')

    HttpServer server = new HttpServer()
    PollingConditions eventually = new PollingConditions(timeout: 60, delay: 0.5)

    void setup() {
        sbt.settings('''\
            micronautTestResourcesEnabled := true

            libraryDependencies ++= Seq(
              "io.micronaut.data" % "micronaut-data-jdbc" % "*",
              "io.micronaut.sql" % "micronaut-jdbc-hikari" % "*",
              "org.postgresql" % "postgresql" % "*" % Runtime
            )
            '''.stripIndent())
        sbt.write('src/main/resources/application.properties', """\
            micronaut.server.port=$server.port
            datasources.default.db-type=postgres
            """.stripIndent())
        // the application may be running while it is tested
        sbt.write('src/test/resources/application-test.properties', 'micronaut.server.port=-1\n')
        sbt.write('src/main/scala/example/Database.scala', '''\
            package example

            import io.micronaut.context.annotation.{Context, Property}

            @Context
            class Database(@Property(name = "datasources.default.url") url: String):

              println(s"The database is $url")
            '''.stripIndent())
    }

    void "the tests get a database, which is gone afterwards"() {
        when:
        def result = sbt.run('test', 'test')

        then:
        result.status() == 0
        result.output().contains('passed 1, cached 0')
        result.output().contains('passed 1, cached 1')

        and:
        def port = databasePort(result.output())
        eventually.eventually { assert !HttpServer.isListening(port) }
    }

    void "development mode gets a database, which is gone once sbt is"() {
        when:
        sbt.open('micronautDev')
        sbt.waitFor('Development pages: http://localhost')
        def port = databasePort(sbt.output.toString())

        then:
        server.get('/hello') == 'Hello'
        HttpServer.isListening(port)

        when: 'another sbt tests the application meanwhile'
        def tests = sbt.run('test')

        then: 'its tests get a database that does not depend on the one of development mode, nor the other way round'
        tests.status() == 0
        databasePort(tests.output()) != port
        HttpServer.isListening(port)

        when:
        sbt.kill()

        then:
        eventually.eventually { assert !HttpServer.isListening(port) && !server.listening }
    }

    void "the database stays while the build is asked to keep it"() {
        given: 'an application whose libraries do not tell which databases it uses'
        sbt.replace('settings.sbt', '"io.micronaut.data" % "micronaut-data-jdbc" % "*",', '')
        sbt.replace('settings.sbt', 'libraryDependencies', 'micronautTestResourcesModules += "jdbc-postgresql"\n\nlibraryDependencies')

        when:
        def started = sbt.run('micronautTestResourcesStart')
        def first = sbt.run('test')
        def port = databasePort(first.output())

        then:
        started.status() == 0
        first.status() == 0
        HttpServer.isListening(port)

        when:
        sbt.replace('src/main/scala/example/Database.scala', 'The database is', 'The database is still')
        def second = sbt.run('clean', 'test')

        then:
        second.status() == 0
        databasePort(second.output()) == port

        when:
        def stopped = sbt.run('micronautTestResourcesStop')

        then:
        stopped.status() == 0
        eventually.eventually { assert !HttpServer.isListening(port) }
        sbt.leftRunning.empty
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
        sbt.run('micronautTestResourcesStop')

        then:
        sbt.leftRunning.empty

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

        when:
        Files.writeString(settings(), '')
        def stopped = sbt.run('micronautTestResourcesStop')

        then:
        stopped.status() == 0
        sbt.leftRunning.empty
    }

    void "a shared server does not start any more after it was stopped"() {
        given: 'the command of a server that is gone'
        sbt.run('micronautTestResourcesStart')
        def arguments = sbt.output('test-resources/shared/arguments')
        sbt.leftRunning.each {
            it.destroyForcibly()
            it.onExit().get()
        }

        when: 'sbt was killed when it had started the server, and the server has not registered when another sbt stops it'
        def start = Files.readAllLines(arguments).find { it ==~ /"[0-9a-f-]{36}"/ }.replace('"', '')
        Files.writeString(sbt.output('test-resources/shared/process'), start)
        def stopped = sbt.run('micronautTestResourcesStop')
        def server = new ProcessBuilder(Path.of(System.getProperty('java.home'), 'bin', 'java').toString(), "@$arguments")
            .redirectErrorStream(true)
            .start()

        then:
        stopped.status() == 0
        server.waitFor(30, TimeUnit.SECONDS)
        server.exitValue() != 0
        server.inputReader().text.contains('This start was cancelled')

        cleanup:
        server?.destroy()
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

    private static int databasePort(String output) {
        def url = (output =~ /The database is.* jdbc:postgresql:\/\/[^:]+:(\d+)/)
        assert url.find(): output
        url.group(1) as int
    }
}
