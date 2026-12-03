package dev.resilience4cata.nativeimage.micronaut4;

import io.micronaut.runtime.Micronaut;

/**
 * A Micronaut 4 application, built as a native image: native:micronaut's shop and reactive beans, on
 * resilience4cata-micronaut4, and the shared scenarios.
 */
public final class NativeMicronaut4App {

    private NativeMicronaut4App() {
    }

    public static void main(String[] args) {
        Micronaut.run(NativeMicronaut4App.class, args);
    }
}
