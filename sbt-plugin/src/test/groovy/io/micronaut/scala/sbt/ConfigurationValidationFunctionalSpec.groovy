package io.micronaut.scala.sbt

import spock.lang.AutoCleanup
import spock.lang.Specification

import java.nio.file.Files

class ConfigurationValidationFunctionalSpec extends Specification {

    private static final String CONFIGURATION = 'src/main/resources/application.properties'
    private static final String REPORTS = 'target/out/jvm/scala-3.9.0/application/micronaut/validation'

    @AutoCleanup
    Sbt sbt = new Sbt('application')

    void "a property that does not exist fails the build and is reported with its file and line"() {
        given:
        sbt.write(CONFIGURATION, 'micronaut.application.name=application\nmicronaut.server.prot=8080\n')

        when:
        def result = sbt.run(task)
        def report = sbt.file("$REPORTS/$configuration/configuration-errors.json")

        then:
        result.status() != 0
        result.output().contains('micronaut.server.prot')
        result.output().contains("$CONFIGURATION:2")
        !result.output().contains('passed: total')

        and:
        Files.readString(report).contains("micronaut.server.prot")
        Files.exists(report.resolveSibling('configuration-errors.html'))

        where:
        task                           | configuration
        'micronautValidateConfiguration' | 'compile'
        'run'                          | 'compile'
        'test'                         | 'test'
    }

    void "an unchanged configuration is not validated again"() {
        when:
        def result = sbt.run(
            'micronautValidateConfiguration',
            'micronautValidateConfiguration',
            'set micronautValidationOptions += "--deduplicate"',
            'micronautValidateConfiguration'
        )

        then: 'the validator runs a second time only because its options changed'
        result.output().count('The compile configuration is valid') == 1
        result.status() != 0
        result.output().contains('--deduplicate')

        when: 'nothing changes between one sbt and the next'
        assert sbt.run('micronautValidateConfiguration').status() == 0
        result = sbt.run('micronautValidateConfiguration')

        then:
        result.status() == 0
        !result.output().contains('configuration is valid')

        when: 'the validator changes'
        sbt.settings('libraryDependencies += "org.slf4j" % "slf4j-nop" % "2.0.18" % "micronautValidator"')
        result = sbt.run('micronautValidateConfiguration')

        then:
        result.status() == 0
        result.output().contains('The compile configuration is valid')

        when:
        sbt.write(CONFIGURATION, 'micronaut.server.prot=8080\n')

        then:
        sbt.run('micronautValidateConfiguration').status() != 0
    }

    void "validation can be switched off"() {
        given:
        sbt.write(CONFIGURATION, 'micronaut.server.prot=8080\n')
        sbt.settings('micronautValidationEnabled := false')

        when:
        def result = sbt.run('test')

        then:
        result.status() == 0
        result.output().contains('passed: total 1, failed 0')
    }
}
