package com.troubleshoot.agent.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

@Configuration
public class ElasticsearchConfig {

    @Value("${elasticsearch.url:http://localhost:9200}")
    private String elasticsearchUrl;

    @Bean(name = "esRestTemplate")
    public RestTemplate esRestTemplate() {
        return new RestTemplate();
    }

    @Bean
    public String elasticsearchUrl() {
        return elasticsearchUrl;
    }
}
