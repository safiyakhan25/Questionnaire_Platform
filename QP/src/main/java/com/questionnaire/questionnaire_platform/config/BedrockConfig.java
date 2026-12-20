package com.questionnaire.questionnaire_platform.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

import java.time.Duration;

// Built unconditionally (not gated behind ai.extraction.provider=bedrock) because constructing
// this client never connects or resolves credentials by itself - the SDK's default credentials
// provider chain only runs lazily, on the first real call - so it stays harmless on a machine
// that only ever uses the local-Ollama provider and has no AWS credentials configured at all.
@Configuration
public class BedrockConfig {

    @Bean
    public BedrockRuntimeClient bedrockRuntimeClient(
            @Value("${ai.extraction.bedrock.region}") String region,
            @Value("${ai.extraction.bedrock.timeout-ms}") long timeoutMs) {
        return BedrockRuntimeClient.builder()
                .region(Region.of(region))
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .apiCallTimeout(Duration.ofMillis(timeoutMs))
                        .build())
                .build();
    }
}
