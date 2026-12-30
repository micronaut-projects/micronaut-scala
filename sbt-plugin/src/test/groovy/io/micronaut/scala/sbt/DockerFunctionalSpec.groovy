package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.Requires
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

@Requires({ Docker.AVAILABLE })
class DockerFunctionalSpec extends Specification {

    @AutoCleanup
    Sbt sbt = new Sbt('application')

    void "the image of the application answers a request"() {
        given:
        sbt.enable('JavaAppPackaging')
        sbt.settings('Docker / packageName := "sbt-micronaut-test-jvm"')

        when:
        def result = sbt.run('Docker / publishLocal', 'Docker / publishLocal')

        then:
        result.status() == 0
        Docker.withContainer('sbt-micronaut-test-jvm:0.1') { server ->
            new PollingConditions(timeout: 60, delay: 0.2).eventually { assert server.get('/hello') == 'Hello' }
            true
        }
    }
}
