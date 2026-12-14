package com.influencermatch.backend;

import jakarta.annotation.PostConstruct;
import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * Application entry point for the InfluencerMatch Backend.
 *
 * <p>Bootstraps the Spring context with UTC default timezone, JPA auditing and async task execution support.
 */
@SpringBootApplication
@EnableAsync
public class BackendApplication {

  static {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
  }

  @PostConstruct
  public void initTimeZone() {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
  }

  public static void main(String[] args) {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    SpringApplication.run(BackendApplication.class, args);
  }
}
