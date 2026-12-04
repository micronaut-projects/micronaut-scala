package io.micronaut.scala.processing

import jdk.jfr.Recording
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path

/**
 * The benchmark's profile report, run with the ordinary tests: the benchmark itself runs only on
 * request, so a report that fails to format would otherwise surface only at the end of a
 * several-minute run.
 */
class ScalaCompilerBenchmarkProfileSpec extends Specification {

    @TempDir
    Path scratch

    void "a recording with no attributable samples still reports, whatever the default locale (#locale)"() {
        given: 'a recording with no execution samples in it'
        Path jfr = scratch.resolve('empty.jfr')
        new Recording().withCloseable { recording ->
            recording.start()
            recording.stop()
            recording.dump(jfr)
        }

        and: 'a default formatting locale, which for ar-EG writes digits other than ASCII ones'
        Locale previous = Locale.getDefault(Locale.Category.FORMAT)
        Locale.setDefault(Locale.Category.FORMAT, locale)

        when:
        String report
        try {
            report = ScalaCompilerBenchmark.profile(jfr, 5)
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, previous)
        }

        then: 'the share inside the plugin is zero rather than a format error'
        report.startsWith('Profile: 0 samples, 0 (0%) inside the plugin, 0 without a stack trace')

        where:
        locale << [Locale.ROOT, Locale.forLanguageTag('ar-EG')]
    }
}
