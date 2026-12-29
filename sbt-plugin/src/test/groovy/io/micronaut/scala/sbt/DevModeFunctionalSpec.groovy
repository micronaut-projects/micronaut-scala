package io.micronaut.scala.sbt

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files

import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

class DevModeFunctionalSpec extends Specification {

    private static final String GREETING = 'src/main/scala/example/Greeting.scala'

    @AutoCleanup
    Sbt sbt = new Sbt('application')

    HttpServer server = new HttpServer()
    PollingConditions eventually = new PollingConditions(timeout: 120, delay: 0.2)

    void setup() {
        listen()
    }

    void "a change reaches the running application and an error does not stop it with sbt #version"() {
        given:
        sbt.close()
        sbt = new Sbt('application', version)
        listen()

        when:
        sbt.open('micronautDev')
        sbt.waitFor('Development pages: http://localhost')

        then:
        hello() == 'Hello'

        when: 'the body of a method changes'
        int position = sbt.position()
        sbt.replace(GREETING, '"Hello"', '"Good morning"')

        then: 'it is there without starting the application or validating the configuration again'
        eventually.eventually { assert hello() == 'Good morning' }
        sbt.waitFor('Redefined 1 class(es) in place', position)
        !sbt.output.substring(position).contains('configuration is valid')

        when: 'a source does not compile'
        int before = sbt.position()
        sbt.replace(GREETING, 'def text: String = "Good morning"', 'def text: String = 42')
        sbt.waitFor('Required: String', before)

        then:
        hello() == 'Good morning'

        when: 'it compiles again, and there is a new bean'
        sbt.replace(GREETING, 'class Greeting:', 'class Greeting(name: Name):')
        sbt.replace(GREETING, 'def text: String = 42', 'def text: String = s"Hello ${name.value}"')
        sbt.write('src/main/scala/example/Name.scala', '''\
            package example

            import io.micronaut.context.annotation.Value
            import jakarta.inject.Singleton

            @Singleton
            class Name(@Value("${name:nobody}") val value: String)
            '''.stripIndent())

        then:
        eventually.eventually { assert hello() == 'Hello nobody' }

        when: 'the configuration changes'
        sbt.write('src/main/resources/application.properties', "micronaut.server.port=$server.port\nname=Scala\n")

        then:
        eventually.eventually { assert hello() == 'Hello Scala' }

        when: 'the user presses Enter'
        sbt.type('\n')

        then:
        sbt.waitForExit() == 0
        !server.listening

        where:
        version << Sbt.VERSIONS
    }

    void "the application is started again once the development runtime has reloaded it often enough"() {
        given:
        sbt.settings('micronautDevSettings += "max-generations" -> "2"')

        when:
        sbt.open('micronautDev')
        int started = sbt.waitFor('Development pages: http://localhost')
        sbt.replace(GREETING, 'def text: String = "Hello"', 'def text: String = "one"\n\n  def one = 1')
        eventually.eventually { assert hello() == 'one' }
        sbt.replace(GREETING, 'def text: String = "one"', 'def text: String = "two"\n\n  def two = 2')

        then:
        eventually.eventually { assert hello() == 'two' }
        sbt.waitFor('Development pages: http://localhost', started) > started
    }

    void "the application stops with an sbt that is killed"() {
        when:
        sbt.open('micronautDev')
        sbt.waitFor('Development pages: http://localhost')

        then:
        hello() == 'Hello'

        when:
        sbt.kill()

        then:
        eventually.eventually { assert !server.listening }
    }

    void "a change to a project that the application depends on reaches the running application"() {
        given:
        def greeting = 'greeting/src/main/scala/example/Greeting.scala'
        sbt.move(GREETING, greeting)
        sbt.move('src', 'app/src')
        sbt.replace('build.sbt', 'lazy val root = (project in file("."))', '''\
            ThisBuild / micronautVersion := "0-test"

            lazy val smokeTests = project
              .dependsOn(app % Test)
              .settings(scalaVersion := "3.9.0")

            lazy val greeting = project
              .enablePlugins(MicronautPlugin)
              .settings(
                scalaVersion := "3.9.0",
                libraryDependencies += "io.micronaut" % "micronaut-inject" % "*"
              )

            lazy val app = project
              .dependsOn(greeting)'''.stripIndent())

        when:
        sbt.open('micronautDev')
        sbt.waitFor('Development pages: http://localhost')

        then:
        hello() == 'Hello'

        when:
        sbt.replace(greeting, '"Hello"', '"Good morning"')

        then:
        eventually.eventually { assert hello() == 'Good morning' }

        when:
        sbt.type('\n')
        sbt.waitForExit()

        then: 'the tests see the other project too'
        sbt.run('app/test').output().contains('expected: <Hello> but was: <Good morning>')
    }

    void "a file takes the place of a directory, and what the user asked for next runs afterwards"() {
        given:
        sbt.write('src/main/resources/greeting/text', 'Hello')
        sbt.replace(GREETING, 'def text: String = "Hello"', """\
            def text: String =
                String(getClass.getResourceAsStream("/greeting/text").readAllBytes)""".stripIndent())

        when:
        sbt.open('micronautDev', '~Test/compile', 'print version')
        sbt.waitFor('Development pages: http://localhost')

        then:
        hello() == 'Hello'

        when:
        sbt.file('src/main/resources/greeting').toFile().deleteDir()
        sbt.write('src/main/resources/greeting', 'Good morning')
        sbt.replace(GREETING, '/greeting/text', '/greeting')

        then:
        eventually.eventually { assert hello() == 'Good morning' }

        when:
        int position = sbt.position()
        sbt.type('\n')
        sbt.waitFor('Monitoring source files for root/Test/compile', position)

        then:
        !server.listening

        when:
        sbt.type('\n')

        then:
        sbt.waitForExit() == 0
        sbt.output.toString().readLines().contains('0.1')
    }

    void "a changed build is loaded again, and the application starts once for it"() {
        given:
        sbt.write('reload.sbt', 'Global / onChangedBuildSource := ReloadOnSourceChanges')

        when:
        sbt.open('micronautDev', 'print version')
        int position = sbt.waitFor('Development pages: http://localhost')
        sbt.replace('build.sbt', 'version := "0.1"', 'version := "0.2"')
        sbt.waitFor('Development pages: http://localhost', position)

        then:
        eventually.eventually { assert hello() == 'Hello' }

        when:
        sbt.type('\n')

        then:
        sbt.waitForExit() == 0
        sbt.output.toString().readLines().contains('0.2')
        sbt.output.toString().count('Development pages: http://localhost') == 2
        sbt.output.toString().count('welcome to sbt') == 2
        !server.listening
    }

    void "an application of an included build runs, whatever the projects are called"() {
        given:
        sbt.move('src', 'service/src')
        sbt.move('build.sbt', 'service/build.sbt')
        Files.createDirectories(sbt.file('service/project'))
        Files.copy(sbt.file('project/plugins.sbt'), sbt.file('service/project/plugins.sbt'))
        sbt.write('build.sbt', '''\
            lazy val root = (project in file("."))
              .dependsOn(ProjectRef(file("service"), "root") % Test)
              .settings(scalaVersion := "3.9.0")
            '''.stripIndent())

        when:
        sbt.open('micronautDev')
        sbt.waitFor('Development pages: http://localhost')

        then:
        hello() == 'Hello'

        when:
        sbt.replace("service/$GREETING", '"Hello"', '"Good morning"')

        then:
        eventually.eventually { assert hello() == 'Good morning' }
    }

    void "an application of the outer build runs from a project of an included build"() {
        given:
        sbt.write('library/build.sbt', 'lazy val root = (project in file(".")).settings(scalaVersion := "3.9.0")')
        sbt.replace('build.sbt', '.enablePlugins(MicronautPlugin)', '''\
            .enablePlugins(MicronautPlugin)
              .dependsOn(ProjectRef(file("library"), "root"))'''.stripIndent())

        when:
        sbt.open("project {${sbt.file('library').toFile().toURI()}}root", 'micronautDev')
        sbt.waitFor('Development pages: http://localhost')

        then:
        hello() == 'Hello'
    }

    void "the control panel is added to development mode only"() {
        when:
        sbt.open('micronautDev')
        int end = sbt.waitFor('Development pages: http://localhost')
        sbt.waitFor('\n', end)
        String link = sbt.output.substring(end - 'http://localhost'.length()).readLines().first()

        then:
        link.contains('/control-panel?token=')
        browse(link).contains('Control Panel')

        when:
        sbt.type('\n')
        sbt.waitForExit()
        def classpath = sbt.run('print Runtime / fullClasspath').output()

        then:
        classpath.contains('micronaut-http-server-netty')
        !classpath.contains('control-panel')
        !classpath.contains('micronaut-dev')
    }

    void "invalid configuration stops development mode before starting Test Resources"() {
        given:
        sbt.settings('micronautTestResourcesEnabled := true')
        sbt.write('src/main/resources/application.properties', 'micronaut.server.prot=8080\n')

        when:
        def result = sbt.run('micronautDevReload')

        then:
        result.status() != 0
        result.output().contains('micronaut.server.prot')
        Files.walk(sbt.file('target')).withCloseable { paths ->
            paths.noneMatch { it.fileName.toString().startsWith('sbt-') && it.parent?.fileName?.toString() == 'test-resources' }
        }
    }

    /** Follows the link as a browser does, which keeps the cookie that the link sets. */
    private static String browse(String link) {
        HttpClient.newBuilder()
            .cookieHandler(new CookieManager())
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()
            .send(HttpRequest.newBuilder(new URI(link)).header('Accept', 'text/html,*/*;q=0.8').build(), HttpResponse.BodyHandlers.ofString())
            .body()
    }

    private String hello() {
        server.get('/hello')
    }

    private void listen() {
        sbt.write('src/main/resources/application.properties', "micronaut.server.port=$server.port\n")
    }
}
