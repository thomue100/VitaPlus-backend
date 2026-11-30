package de.vitaplus;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class VitaPlusBackendApplication {

    public static void main(String[] args) {
        SpringApplication.run(VitaPlusBackendApplication.class, args);
    }
}
