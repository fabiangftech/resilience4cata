package dev.resilience4cata.nativeimage.micronaut4;

import io.micronaut.runtime.Micronaut;

/** A Micronaut 4 application that serves the shared scenarios, built as a native image. */
public final class NativeMicronaut4App {

    private NativeMicronaut4App() {
    }

    public static void main(String[] args) {
        Micronaut.run(NativeMicronaut4App.class, args);
    }
}
