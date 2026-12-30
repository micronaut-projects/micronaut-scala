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

import io.micronaut.core.propagation.PropagatedContext;
import scala.concurrent.ExecutionContext;
import scala.concurrent.ExecutionContextExecutor;

import java.util.Objects;

/**
 * An {@link ExecutionContext} that keeps Micronaut's {@link PropagatedContext} for the code it
 * runs, so that the current request, the tracing span and the logging context are available in
 * the body and the callbacks of a {@code Future}.
 *
 * <p>The context is the one of the code that calls {@code map}, {@code flatMap} or
 * {@code Future.apply}. The thread that completes a future does not matter: a callback on the
 * response of an HTTP client has the context of its caller, not that of the client's thread.</p>
 *
 * @since 1.0.0
 */
public final class PropagatedExecutionContext implements ExecutionContextExecutor {

    private final ExecutionContext target;

    private PropagatedExecutionContext(ExecutionContext target) {
        this.target = target;
    }

    /**
     * Adds context propagation to an execution context.
     *
     * @param target The execution context that runs the code
     * @return An execution context that runs code on the target with the context of its caller
     */
    public static ExecutionContextExecutor of(ExecutionContext target) {
        Objects.requireNonNull(target, "Execution context cannot be null");
        return target instanceof PropagatedExecutionContext propagated ? propagated : new PropagatedExecutionContext(target);
    }

    @Override
    public void execute(Runnable runnable) {
        // An empty context as well: the target can run the code on a thread that has another
        target.execute(PropagatedContext.getOrEmpty().wrap(runnable));
    }

    @Override
    public void reportFailure(Throwable cause) {
        target.reportFailure(cause);
    }

    /**
     * Captures the context of the caller. {@code Future} calls this when a callback is added, and
     * {@link #execute} only when the callback can run, on the thread that completed the future.
     *
     * @return An execution context for one callback
     */
    @Override
    @SuppressWarnings("deprecation") // Deprecated for callers other than Future, which has no other hook
    public ExecutionContext prepare() {
        return new Prepared(target.prepare(), PropagatedContext.getOrEmpty());
    }

    /**
     * The execution context of one callback, with the context it was added in.
     *
     * @param target  The execution context that runs the callback
     * @param context The context of the code that added the callback
     */
    private record Prepared(ExecutionContext target, PropagatedContext context) implements ExecutionContext {

        @Override
        public void execute(Runnable runnable) {
            target.execute(context.wrap(runnable));
        }

        @Override
        public void reportFailure(Throwable cause) {
            target.reportFailure(cause);
        }
    }
}
