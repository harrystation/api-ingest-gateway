package com.harrystation.ingest;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AiIngestGatewayApplication {

	public static void main(String[] args) {
		SpringApplication.run(AiIngestGatewayApplication.class, args);
	}

}
