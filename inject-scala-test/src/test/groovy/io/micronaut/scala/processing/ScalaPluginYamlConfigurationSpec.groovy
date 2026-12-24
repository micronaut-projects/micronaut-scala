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

import io.micronaut.scala.processing.visitor.ScalaProcessingClassLoader
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * A visitor which reads the configuration of the application, as the one of micronaut-openapi does, creates its
 * environment with the classes the plugin bundles, so the plugin has to bundle all it takes to read YAML.
 */
class ScalaPluginYamlConfigurationSpec extends Specification {

    @TempDir
    Path directory

    void "the plugin on its own reads YAML configuration"() {
        given:
        def file = Files.writeString(directory.resolve('application.yml'), 'my:\n  api:\n    title: Hello World\n')
        def plugin = new File(System.getProperty('micronaut.scala.plugin.jar')).toURI().toURL()
        def loader = new URLClassLoader([plugin] as URL[], ClassLoader.platformClassLoader)

        when:
        def yaml = loader.loadClass('io.micronaut.context.env.yaml.YamlPropertySourceLoader').getConstructor().newInstance()

        then:
        yaml.enabled
        yaml.read('application', new ByteArrayInputStream(Files.readAllBytes(file))) == ['my.api.title': 'Hello World']

        cleanup:
        loader.close()
    }

    void "a visitor uses the SnakeYAML of its project, or the one of the plugin if the project has none"() {
        given: 'a project whose SnakeYAML is a class of that package which can be told from the bundled one'
        def yamlClass = 'org/yaml/snakeyaml/Yaml.class'
        def plugin = new File(System.getProperty('micronaut.scala.plugin.jar')).toURI().toURL()
        def parent = new URLClassLoader([plugin] as URL[], ClassLoader.platformClassLoader)
        def project = Files.createDirectories(directory.resolve('project'))
        Files.createDirectories(project.resolve(yamlClass).parent)
        parent.getResourceAsStream(yamlClass).withCloseable { Files.copy(it, project.resolve(yamlClass)) }
        def withYaml = new ScalaProcessingClassLoader([project.toUri().toURL()] as URL[], parent, plugin)
        def withoutYaml = new ScalaProcessingClassLoader([] as URL[], parent, plugin)

        expect:
        withYaml.loadClass('org.yaml.snakeyaml.Yaml').classLoader.is(withYaml)
        withYaml.getResource(yamlClass).protocol == 'file'
        withoutYaml.loadClass('org.yaml.snakeyaml.Yaml').classLoader.is(parent)

        and: 'the YAML loader both sides share still has its own'
        withYaml.loadClass('io.micronaut.context.env.yaml.YamlPropertySourceLoader').classLoader.is(parent)

        cleanup:
        [withYaml, withoutYaml, parent]*.close()
    }
}
