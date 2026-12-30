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
package io.micronaut.scala.concurrent;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.scheduling.TaskExecutors;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import scala.concurrent.ExecutionContext;

import java.util.concurrent.ExecutorService;

/**
 * Provides the {@link ExecutionContext} of applications that do not declare one.
 */
@Internal
@Factory
@Requires(classes = TaskExecutors.class)
final class ExecutionContextFactory {

    /**
     * @param executor The executor for blocking work, which starts a virtual thread for each task
     *                 unless configured otherwise
     * @return An execution context that keeps the propagated context
     */
    @Singleton
    @Requires(missingBeans = ExecutionContext.class)
    ExecutionContext executionContext(@Named(TaskExecutors.BLOCKING) ExecutorService executor) {
        return PropagatedExecutionContext.of(ExecutionContext.fromExecutor(executor));
    }
}
