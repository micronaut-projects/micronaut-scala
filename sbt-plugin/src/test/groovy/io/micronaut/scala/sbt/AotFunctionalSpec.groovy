package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

class AotFunctionalSpec extends Specification {

    private static final String GENERATED = 'io.micronaut.aot.generated.AOTApplicationContextConfigurer'
    private static final String CONFIGURERS = 'META-INF/services/io.micronaut.context.ApplicationContextConfigurer'

    Map<String, String> environment = [:]

    @AutoCleanup
    Sbt sbt = new Sbt('application', Sbt.VERSIONS.last(), environment)

    HttpServer server = new HttpServer()

    void "the application is optimised when it is packaged and not when it is tested"() {
        given: 'an application that has a configurer, as the optimised one does'
        sbt.enable('JavaAppPackaging')
        sbt.settings('''\
            micronautAotEnabled := true

            micronautAotSettings += "logback.xml.to.java.enabled" -> "true"
            '''.stripIndent())
        sbt.write("src/main/resources/$CONFIGURERS", 'example.Configurer\n')
        sbt.write('src/main/scala/example/Configurer.scala', '''\
            package example

            import io.micronaut.context.{ApplicationContextBuilder, ApplicationContextConfigurer}

            class Configurer extends ApplicationContextConfigurer:

              override def configure(builder: ApplicationContextBuilder): Unit =
                builder.banner(false)
                System.out.println("The application configured itself")
            '''.stripIndent())
        sbt.write('src/test/scala/example/PlainTest.scala', """\
            package example

            import org.junit.jupiter.api.Assertions.{assertNotNull, assertThrows}
            import org.junit.jupiter.api.Test

            class PlainTest:

              @Test
              def isNotOptimised(): Unit =
                assertThrows(classOf[ClassNotFoundException], () => Class.forName("$GENERATED"))
                assertNotNull(getClass.getResource("/logback.xml"))
            """.stripIndent())

        when:
        def result = sbt.run('test', 'micronautAot', 'stage', 'micronautAot', 'stage')

        then: 'once, however often it is packaged'
        result.status() == 0
        result.output().contains('passed: total 2, failed 0')
        result.output().count('Optimising the application') == 1

        when:
        def jar = new ZipFile(sbt.output('stage/lib/example.application-0.1.jar').toFile())
        def names = jar.entries()*.name
        def configurers = jar.getInputStream(jar.getEntry(CONFIGURERS)).readLines()
        jar.close()

        then: 'what the application has is kept, unless the generated classes replace it'
        configurers.containsAll('example.Configurer', GENERATED)
        names.contains('application.properties')
        !names.contains('logback.xml')
        names.toSet().size() == names.size()

        when: 'a source changes'
        sbt.replace('src/main/scala/example/Greeting.scala', '"Hello"', '"Good morning"')
        result = sbt.run('stage')

        then:
        result.status() == 0
        result.output().count('Optimising the application') == 1

        when: 'a generated class is gone'
        Files.delete(sbt.output("aot/output/classes/${GENERATED.replace('.', '/')}.class"))
        result = sbt.run('stage')

        then:
        result.status() == 0
        result.output().count('Optimising the application') == 1

        when: 'it is packaged for another environment'
        environment.MICRONAUT_ENVIRONMENTS = 'prod'
        result = sbt.run('stage')

        then:
        result.status() == 0
        result.output().count('Optimising the application') == 1

        when:
        def loaded = sbt.file('loaded.txt')
        def libraries = sbt.output('stage/lib/example.application-0.1.jar').parent
        def process = new ProcessBuilder(
            Path.of(System.getProperty('java.home'), 'bin', 'java').toString(),
            '-Xlog:class+load:file=loaded.txt',
            "-Dmicronaut.server.port=$server.port",
            '-cp', "$libraries/*",
            'example.Application'
        ).directory(sbt.directory.toFile()).redirectErrorStream(true).start()
        def text = new StringBuffer()
        process.consumeProcessOutputStream(text)

        then:
        new PollingConditions(timeout: 60, delay: 0.2).eventually { assert server.get('/hello') == 'Good morning' : text }
        text.contains('The application configured itself')
        Files.readString(loaded).contains(GENERATED)

        cleanup:
        process?.destroy()
        process?.waitFor()
    }

    void "asking for the optimised classes says how to turn them on"() {
        when:
        def result = sbt.run('micronautAot')

        then:
        result.status() != 0
        result.output().contains('micronautAotEnabled := true')
    }
}
