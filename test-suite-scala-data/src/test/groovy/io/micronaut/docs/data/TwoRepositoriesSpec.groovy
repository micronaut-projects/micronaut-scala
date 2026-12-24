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
package io.micronaut.docs.data

import io.micronaut.context.ApplicationContext
import io.micronaut.data.intercept.annotation.DataMethod
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

/**
 * Two repositories which inherit the same methods from {@code CrudRepository}. Micronaut Data
 * annotates each inherited method with the query for the repository it visits, and the methods of
 * one repository must not end up with the query, and the entity, of the other.
 */
class TwoRepositoriesSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run([
        'datasources.default.url'              : 'jdbc:h2:mem:two;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE',
        'datasources.default.username'         : 'sa',
        'datasources.default.password'         : '',
        'datasources.default.driver-class-name': 'org.h2.Driver',
        'datasources.default.schema-generate'  : 'CREATE_DROP',
        'datasources.default.dialect'          : 'H2'
    ])

    @Shared
    BookRepository books = context.getBean(BookRepository)

    @Shared
    AuthorRepository authors = context.getBean(AuthorRepository)

    void "every method of a repository is for the entity of that repository"() {
        expect:
        rootEntities(BookRepository) == [Book] as Set
        rootEntities(AuthorRepository) == [Author] as Set
    }

    void "each repository reads and writes its own table"() {
        given:
        books.save(new Book(0L, 'Dune', 412))
        def author = authors.save(new Author(0L, 'Frank Herbert'))

        expect:
        books.findAll()*.title() == ['Dune']
        authors.findAll()*.name() == ['Frank Herbert']
        authors.findById(author.id()).get().name() == 'Frank Herbert'

        when:
        authors.deleteAll()

        then:
        authors.count() == 0
        books.count() == 1

        cleanup:
        books.deleteAll()
    }

    private Set<Class<?>> rootEntities(Class<?> repository) {
        context.getBeanDefinition(repository).executableMethods
            .findAll { it.hasAnnotation(DataMethod) }
            .collect { it.classValue(DataMethod, 'rootEntity').get() } as Set
    }
}
