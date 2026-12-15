package com.qiming.ai.ai;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "qiming.ai")
public class AiProperties {
    private String baseUrl;
    private String apiKey;
    private String model;
    private double temperature = 0.6;
    private int maxTokens = 1200;
    private int timeoutSeconds = 60;

    public boolean configured() {
        return apiKey != null && !apiKey.isBlank();
    }
}
