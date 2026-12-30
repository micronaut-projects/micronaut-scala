package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.Specification

import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

/**
 * Libraries that a build adds to the Test Resources server. The one here starts no container, so this needs no Docker.
 */
class TestResourcesServiceFunctionalSpec extends Specification {

    private static final String LIBRARY = 'greeting-testresource'
    private static final String DEPENDENCY = 'greeting-texts'
    private static final String CLASSES = 'example/testresources/'

    @AutoCleanup
    Sbt sbt = new Sbt('application')

    void setupSpec() {
        publishLibrary([:])
        publish(DEPENDENCY, '', [(CLASSES + 'Greetings.class'): classFile('Greetings')])
    }

    void setup() {
        // a build with several projects, which are in what each configuration of the application resolves to
        sbt.replace('build.sbt', 'lazy val root = (project in file("."))', '''\
            lazy val texts = project.settings(scalaVersion := "3.9.0")

            lazy val root = (project in file("."))
              .dependsOn(texts)'''.stripIndent())
        sbt.settings('micronautTestResourcesEnabled := true\n')
        sbt.write('src/main/scala/example/Greeting.scala', '''\
            package example

            import io.micronaut.context.annotation.Property
            import jakarta.inject.Singleton

            @Singleton
            class Greeting(@Property(name = "greeting.text", defaultValue = "Nothing") val text: String)
            '''.stripIndent())
    }

    void "a library supplies what the application needs, and only the server has it"() {
        when:
        def without = sbt.run('test')

        then:
        without.status() != 0
        without.output().contains('expected: <Hello> but was: <Nothing>')

        when: 'the build adds a library whose version is in the platform'
        sbt.settings("""\
            micronautTestResourcesEnabled := true

            libraryDependencies += "example" % "$LIBRARY" % "*" % TestResourcesService
            """.stripIndent())
        def result = sbt.run(
            'test',
            'show Runtime / fullClasspath',
            'show Test / fullClasspath',
            'makePom'
        )

        then:
        result.status() == 0
        result.output().contains('passed 1')

        and: 'neither the application nor its tests have it, nor does its description for others'
        result.output().readLines().count { it.contains('/micronaut-http-client-5') } == 2
        !result.output().contains('greeting-')
        def pom = Files.readString(sbt.output('application_3-0.1.pom'))
        pom.contains('micronaut-http-client')
        !pom.contains('greeting-')
    }

    void "a library in #configurations adds a panel to the application: #added"() {
        given:
        sbt.settings("libraryDependencies += \"io.micronaut.sql\" % \"micronaut-jdbc-hikari\" % \"*\" % $configurations\n")

        when:
        def result = sbt.run('show allDependencies')

        then:
        result.output().contains('micronaut-control-panel-ui')
        result.output().contains('micronaut-control-panel-datasource') == added

        where:
        configurations                                     | added
        'TestResourcesService'                             | false
        '"testResourcesService->default"'                  | false
        '"testResourcesService->default;runtime->default"' | true
        '"runtime,testResourcesService"'                   | true
    }

    void "tests that passed run again once the server has other modules or libraries"() {
        given:
        def modules = 'set micronautTestResourcesModules += "hashicorp-consul"'
        def library = """libraryDependencies += "example" % "$LIBRARY" % "*" % TestResourcesService\n"""
        sbt.settings("micronautTestResourcesEnabled := true\n\n$library")

        when:
        def first = sbt.run('test')
        def second = sbt.run('test', modules, 'test')

        then: 'another sbt, whose server would have another port, still knows the result'
        first.output().contains('passed 1, cached 0')
        def (same, changed) = second.output().split('Defining micronautTestResourcesModules')
        same.contains('passed 1, cached 1')
        changed.contains('passed 1, cached 0')

        when: 'the library is published again with the same version'
        publishLibrary('changes.txt': 'It is different now'.bytes)
        def published = sbt.run('test')

        then:
        published.output().contains('passed 1, cached 0')

        when:
        sbt.replace('settings.sbt', library, '')
        def without = sbt.run('test')

        then:
        without.status() != 0
        without.output().contains('expected: <Hello> but was: <Nothing>')
    }

    void "a test that passed with the shared server runs again without it"() {
        given:
        def library = """libraryDependencies += "example" % "$LIBRARY" % "*" % TestResourcesService\n"""
        sbt.settings("micronautTestResourcesEnabled := true\n\n$library")

        when:
        def shared = sbt.run('micronautTestResourcesStart', 'test')

        then:
        shared.status() == 0

        when: 'the build has no library any more, but the server still does'
        sbt.replace('settings.sbt', library, '')
        def other = sbt.run('test')

        then:
        other.status() == 0

        when:
        def without = sbt.run('micronautTestResourcesStop', 'test')

        then:
        without.status() != 0
        without.output().contains('expected: <Hello> but was: <Nothing>')
    }

    private static void publishLibrary(Map<String, byte[]> more) {
        // Nothing has that version of the dependency. The platform has another one.
        publish(LIBRARY, "<dependency><groupId>example</groupId><artifactId>$DEPENDENCY</artifactId><version>2.0</version></dependency>", [
            (CLASSES + 'GreetingResolver.class'): classFile('GreetingResolver'),
            'META-INF/services/io.micronaut.testresources.core.TestResourcesResolver': 'example.testresources.GreetingResolver'.bytes
        ] + more)
    }

    private static byte[] classFile(String name) {
        TestResourcesServiceFunctionalSpec.getResourceAsStream("/$CLASSES${name}.class").withCloseable { it.bytes }
    }

    /** Puts a library into the repository that the builds use. */
    private static void publish(String name, String dependencies, Map<String, byte[]> contents) {
        def directory = Path.of(System.getProperty('micronaut.scala.repository'), 'example', name, '1.0')
        Files.createDirectories(directory)
        new JarOutputStream(Files.newOutputStream(directory.resolve("$name-1.0.jar"))).withCloseable { jar ->
            contents.each { path, bytes ->
                jar.putNextEntry(new JarEntry(path))
                jar.write(bytes)
            }
        }
        Files.writeString(directory.resolve("$name-1.0.pom"), """\
            <project xmlns="http://maven.apache.org/POM/4.0.0">
                <modelVersion>4.0.0</modelVersion>
                <groupId>example</groupId>
                <artifactId>$name</artifactId>
                <version>1.0</version>
                <dependencies>$dependencies</dependencies>
            </project>
            """.stripIndent())
    }
}
