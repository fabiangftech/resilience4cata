package dev.resilience4cata.nativeimage.springboot3;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** A Spring Boot 3 application that serves the shared scenarios, built as a native image. */
@SpringBootApplication
public class NativeBoot3App {

    public static void main(String[] args) {
        SpringApplication.run(NativeBoot3App.class, args);
    }
}
