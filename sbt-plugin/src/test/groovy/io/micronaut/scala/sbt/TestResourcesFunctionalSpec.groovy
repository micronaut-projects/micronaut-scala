package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.Requires
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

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
        eventually.eventually { assert !HttpServer.isListening(port) }
        !server.listening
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

        cleanup:
        sbt.run('micronautTestResourcesStop')
    }

    private static int databasePort(String output) {
        def url = (output =~ /The database is.* jdbc:postgresql:\/\/[^:]+:(\d+)/)
        assert url.find(): output
        url.group(1) as int
    }
}
