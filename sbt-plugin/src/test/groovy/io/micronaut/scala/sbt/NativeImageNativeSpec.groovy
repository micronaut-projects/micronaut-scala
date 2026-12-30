package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

class NativeImageNativeSpec extends Specification {

    private static final String GRAALVM_HOME = System.getenv('GRAALVM_HOME') ?: System.getProperty('java.home')

    @AutoCleanup
    Sbt sbt = new Sbt('application', Sbt.VERSIONS.last(), [GRAALVM_HOME: GRAALVM_HOME])

    HttpServer server = new HttpServer()

    void "a native executable answers a request"() {
        given:
        sbt.enable('NativeImagePlugin')
        sbt.settings('''\
            nativeImageInstalled := true

            nativeImageOptions += "-Ob"
            '''.stripIndent())
        sbt.write('src/main/scala/example/NamesController.scala', '''\
            package example

            import io.micronaut.http.annotation.{Controller, Get, QueryValue}

            import scala.util.Random

            @Controller("/names")
            class NamesController:

              @Get(produces = Array("text/plain"))
              def index(@QueryValue names: List[String], @QueryValue last: Option[String]): String =
                (Random.shuffle(names).sorted ++ last).mkString(", ")
            '''.stripIndent())

        when:
        def result = sbt.run('nativeImage')

        then:
        result.status() == 0
        result.output().contains('The compile configuration is valid')

        when:
        def process = new ProcessBuilder(sbt.output('native-image/application').toString(), "-Dmicronaut.server.port=$server.port")
            .redirectErrorStream(true)
            .start()
        def text = new StringBuffer()
        process.consumeProcessOutputStream(text)

        then:
        new PollingConditions(timeout: 30, delay: 0.1).eventually { assert server.get('/hello') == 'Hello' : "running: $process.alive\n$text" }
        server.get('/names?names=Joe&names=Ann&last=Bob') == 'Ann, Joe, Bob'

        and: 'it logs in the format of logback.xml'
        text.contains('\nINFO  io.micronaut.runtime.Micronaut - Startup completed')

        cleanup:
        process?.destroy()
        process?.waitFor()
    }
}
