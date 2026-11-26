package com.loganalysis.agent;

import com.loganalysis.agent.config.AgentProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(AgentProperties.class)
public class LogAnalysisAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(LogAnalysisAgentApplication.class, args);
    }
}
