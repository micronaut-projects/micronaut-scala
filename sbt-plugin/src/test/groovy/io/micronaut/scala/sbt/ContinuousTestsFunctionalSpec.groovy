package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.Specification

class ContinuousTestsFunctionalSpec extends Specification {

    private static final String GREETING = 'src/main/scala/example/Greeting.scala'

    @AutoCleanup
    Sbt sbt = new Sbt('application')

    void "the tests that a change affects run again"() {
        given:
        sbt.write('src/test/scala/example/GreetingTest.scala', '''\
            package example

            import org.junit.jupiter.api.Assertions.assertEquals
            import org.junit.jupiter.api.Test

            class GreetingTest:

              @Test
              def greets(): Unit = assertEquals("Hello", Greeting().text)
            '''.stripIndent())

        when:
        sbt.open('micronautTest')
        int first = sbt.waitFor('2 tests passed')
        sbt.replace(GREETING, '"Hello"', '"Good morning"')

        and:
        int second = sbt.waitFor('FAILED GreetingTest.greets()', first)

        and:
        sbt.replace(GREETING, '"Good morning"', '"Hello"')
        sbt.waitFor('PASSED GreetingTest.greets()', second)

        then:
        sbt.output.count('PASSED HelloControllerTest.greets()') == 1

        when:
        sbt.type('\n')

        then:
        sbt.waitForExit() == 0
    }
}
