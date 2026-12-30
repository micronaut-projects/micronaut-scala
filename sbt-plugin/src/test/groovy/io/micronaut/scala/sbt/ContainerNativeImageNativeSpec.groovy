package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.Requires
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

@Requires({ Docker.AVAILABLE })
class ContainerNativeImageNativeSpec extends Specification {

    @AutoCleanup
    Sbt sbt = new Sbt('application')

    void "the image of a native executable that a container built answers a request"() {
        given:
        sbt.enable('JavaAppPackaging, GraalVMNativeImagePlugin')
        sbt.settings('''\
            micronautDockerNative := true

            graalVMNativeImageOptions += "-Ob"

            Docker / packageName := "sbt-micronaut-test-native"
            '''.stripIndent())

        when:
        def result = sbt.run('Docker / publishLocal')

        then:
        result.status() == 0
        result.output().contains('The compile configuration is valid')
        Docker.withContainer('sbt-micronaut-test-native:0.1') { server ->
            new PollingConditions(timeout: 60, delay: 0.2).eventually { assert server.get('/hello') == 'Hello' }
            true
        }
    }
}
