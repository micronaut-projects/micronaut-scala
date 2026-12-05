/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.scala.processing

import io.micronaut.core.beans.BeanIntrospector
import io.micronaut.scala.processing.test.AbstractScalaTypeElementSpec
import io.micronaut.scala.processing.test.ScalaCompiler
import io.micronaut.scala.processing.test.ScalaDiagnosticVisitor
import io.micronaut.scala.processing.test.ScalaPipelineProbeBeanElementVisitor
import io.micronaut.scala.processing.test.ScalaPipelineProbeVisitor

/**
 * The processing engine's contract with Micronaut, held against what {@code inject-java} does
 * for the same input: which classes a package query returns, which system properties are in
 * force while the visitors and the bean-definition writers run, where the bean element visitors
 * come from, and how often a failure is reported.
 */
class ScalaPipelineAuditEngineSpec extends AbstractScalaTypeElementSpec {

    private static final String PACKAGE_SOURCE = '''
package pkgquery

import jakarta.inject.Singleton

@Singleton
class Annotated

class Plain

class Anchor
'''

    void 'a package query for every class answers the wildcard the way javac does'() {
        given:
        Set<String> wildcard = null
        Set<String> byPackageElement = null

        when: '''VisitorUtils.collectImportedElements and VisitorContext.getClassElements(PackageElement)
                 both ask for the stereotype "*", which JavaVisitorContext reads as "every class"'''
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name == 'pkgquery.Anchor') {
                wildcard = context.getClassElements('pkgquery', '*')*.name as Set
                byPackageElement = context.getClassElements(element.package)*.name as Set
            }
        }, {
            buildClassLoader('pkgquery.Anchor', PACKAGE_SOURCE)
        })

        then:
        wildcard == ['pkgquery.Annotated', 'pkgquery.Plain', 'pkgquery.Anchor'] as Set
        byPackageElement == wildcard
    }

    void 'a package query by stereotype still filters'() {
        given:
        Set<String> singletons = null

        when:
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name == 'pkgquery.Anchor') {
                singletons = context.getClassElements('pkgquery', 'jakarta.inject.Singleton')*.name as Set
            }
        }, {
            buildClassLoader('pkgquery.Anchor', PACKAGE_SOURCE)
        })

        then:
        singletons == ['pkgquery.Annotated'] as Set
    }

    void 'a package query reaches classes the compilation reads from the classpath'() {
        given: 'a package compiled earlier, as a library or an earlier incremental build provides it'
        def library = precompile(ScalaCompiler.SourceFile.scala('lib.Model', '''
package lib

class Model:
  var name: String = null

class Other
'''))
        Set<String> found = null

        when:
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name == 'app.Anchor') {
                found = context.getClassElements('lib', '*')*.name as Set
            }
        }, {
            buildClassElementAgainst([library], 'app.Anchor', 'package app\n\nclass Anchor\n')
        })

        then: 'javac lists a classpath package as well as a source one'
        found != null
        found.containsAll(['lib.Model', 'lib.Other'])
    }

    void 'ClassImport by package introspects every class of the package'() {
        when:
        def classLoader = buildClassLoader('classimport.pkg.Importer', '''
package classimport.pkg

import io.micronaut.context.annotation.ClassImport
import io.micronaut.core.annotation.Introspected

class First:
  var name: String = null

class Second:
  var size: Int = 0

@ClassImport(packages = Array("classimport.pkg"), annotate = Array(classOf[Introspected]))
class Importer
''')
        def introspector = BeanIntrospector.forClassLoader(classLoader)

        then:
        introspector.findIntrospection(classLoader.loadClass('classimport.pkg.First')).isPresent()
        introspector.findIntrospection(classLoader.loadClass('classimport.pkg.Second')).isPresent()
    }

    void 'an explicit use.context.classloader=false option is not overridden'() {
        given:
        String seen = null

        when:
        ScalaPipelineProbeVisitor.probing({ element, context ->
            seen = System.getProperty('micronaut.processing.use.context.classloader')
        }, {
            buildClassElement('probe.X', 'package probe\n\nclass X\n',
                ['-P:micronaut-scala:micronaut.processing.use.context.classloader=false'])
        })

        then: 'inject-java promotes the option to a system property as given'
        seen == 'false'
    }

    void 'micronaut options are system properties while bean element visitors run, as in inject-java'() {
        given:
        List<String> events = []

        when:
        ScalaPipelineProbeBeanElementVisitor.listening({ events << it }, {
            buildBeanDefinition('probe.Bean', '''
package probe

@jakarta.inject.Singleton
class Bean
''', ['-P:micronaut-scala:micronaut.probe.option=on'])
        })

        then: '''the visitor is discovered from the compilation classpath, once although the jar is
                 on both the compilation and the compiler classpath, and sees the option'''
        events == ['start|on', 'visit:probe.Bean|on', 'finish|on']

        and: 'and the property is gone again afterwards'
        System.getProperty('micronaut.probe.option') == null
    }

    void 'a visitor failure is reported once'() {
        when:
        ScalaCompiler.Diagnostics result = null
        ScalaDiagnosticVisitor.reporting(ScalaDiagnosticVisitor.Severity.FAIL, ScalaDiagnosticVisitor.Target.NONE, 'reported exactly once', {
            result = ScalaCompiler.buildAndGetDiagnostics('probe.X', 'package probe\n\nclass X\n')
        })

        then:
        result.errors().count { it.contains('reported exactly once') } == 1
    }

    void 'a failure reported for each class is reported for each class, whichever file it is in'() {
        given: 'two files laid out identically, so both classes sit at the same offset'
        def sources = ['A', 'B'].collect {
            ScalaCompiler.SourceFile.scala("same.${it}", "package same\n\nclass ${it}\n")
        }

        when:
        ScalaCompiler.Diagnostics result = null
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name.startsWith('same.')) {
                context.fail("rejected ${element.simpleName}", element)
            }
        }, {
            result = ScalaCompiler.buildAndGetDiagnostics(sources, [])
        })

        then:
        result.errors().any { it.contains('rejected A') }
        result.errors().any { it.contains('rejected B') }
    }

    void 'a failing visitor does not stop later visitors from visiting the class, as in inject-java'() {
        given:
        List<String> visited = []

        when: 'VisitorContext.fail reports; in javac, Groovy and KSP it does not throw'
        ScalaPipelineProbeVisitor.probing({ element, context ->
            if (element.name.startsWith('cont.')) {
                context.fail("first ${element.simpleName}", element)
                visited << element.simpleName
            }
        }, {
            ScalaCompiler.buildAndGetDiagnostics([
                ScalaCompiler.SourceFile.scala('cont.A', 'package cont\n\nclass A\n'),
            ], [])
        })

        then:
        visited == ['A']
    }

    void 'a singleton object in the default package is rejected the way core rejects any default-package bean'() {
        when: '''AbstractBeanElementCreator refuses a bean in the default package for every language,
                 so the suppressed self-definition name of a default-package object is never reached'''
        def result = ScalaCompiler.buildAndGetDiagnostics('DefaultConfig', '''
import jakarta.inject.Singleton

@Singleton
object DefaultConfig {
  def name(): String = "config"
}
''')

        then: 'one error, at the object'
        result.errors().count { it.contains('Micronaut beans cannot be in the default package') } == 1
        result.errors().find { it.contains('Micronaut beans cannot be in the default package') }.startsWith('DefaultConfig.scala:5:')
    }
}
