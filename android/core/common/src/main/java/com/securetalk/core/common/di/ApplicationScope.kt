package com.securetalk.core.common.di

import javax.inject.Qualifier

/**
 * The process-wide coroutine scope owned by the application (T3-5).
 *
 * Long-lived singletons (audio engine, PTT controller, connection monitor,
 * transports) share this scope. Classes that receive it must NOT cancel it on
 * their own release/cancel paths — they only cancel the jobs they started.
 */
@Qualifier
@Retention(AnnotationRetention.RUNTIME)
annotation class ApplicationScope
