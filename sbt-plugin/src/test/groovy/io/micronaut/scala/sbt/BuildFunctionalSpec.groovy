package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.Specification

class BuildFunctionalSpec extends Specification {

    @AutoCleanup
    Sbt sbt

    void "an application is compiled, validated and tested with sbt #version"() {
        given:
        sbt = new Sbt('application', version)

        when:
        def result = sbt.run('test', 'test')

        then:
        result.status() == 0
        result.output().contains('passed 1, cached 0')
        result.output().contains('passed 1, cached 1')

        when: 'a bean changes that the test uses but does not refer to'
        sbt.replace('src/main/scala/example/Greeting.scala', '"Hello"', '"Good morning"')
        result = sbt.run('test')

        then:
        result.status() != 0
        result.output().contains('expected: <Hello> but was: <Good morning>')

        where:
        version << Sbt.VERSIONS
    }

    void "a project that only the tests depend on is not part of the application"() {
        given:
        sbt = new Sbt('application')
        sbt.replace('build.sbt', 'lazy val root = (project in file("."))', '''\
            lazy val fixtures = project
              .enablePlugins(MicronautPlugin)
              .settings(
                scalaVersion := "3.9.0",
                micronautVersion := "0-test",
                libraryDependencies += "io.micronaut" % "micronaut-inject" % "*"
              )

            lazy val root = (project in file("."))
              .dependsOn(fixtures % "test->test")'''.stripIndent())
        sbt.write('fixtures/src/test/scala/example/Fixture.scala', '''\
            package example

            object Fixture:
              val greeting = "Hello"
            '''.stripIndent())
        sbt.write('fixtures/src/test/resources/application-test.properties', 'micronaut.server.prt=8080\n')
        sbt.replace('src/test/scala/example/HelloControllerTest.scala', '"Hello"', 'Fixture.greeting')

        when:
        def application = sbt.run('micronautValidateConfiguration')

        then:
        application.status() == 0

        when:
        def tests = sbt.run('test')

        then:
        tests.status() != 0
        tests.output().contains('micronaut.server.prt')

        when:
        sbt.write('fixtures/src/test/resources/application-test.properties', 'micronaut.server.port=-1\n')
        tests = sbt.run('test')

        then:
        tests.status() == 0
        tests.output().contains('passed 1')
    }
}
