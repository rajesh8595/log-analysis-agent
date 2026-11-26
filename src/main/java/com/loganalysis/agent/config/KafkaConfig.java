package com.loganalysis.agent.config;

import com.loganalysis.agent.analysis.AnalysisException;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

@Configuration
class KafkaConfig {

    @Bean
    NewTopic incidentTopic(AgentProperties props) {
        return topic(props.kafka().incidentTopic(), props.kafka());
    }

    @Bean
    NewTopic incidentDeadLetterTopic(AgentProperties props) {
        return topic(props.kafka().incidentTopic() + "-dlt", props.kafka());
    }

    @Bean
    NewTopic reportTopic(AgentProperties props) {
        return topic(props.kafka().reportTopic(), props.kafka());
    }

    /**
     * Failed incidents are retried with a growing delay (LLM or search outage), then parked on
     * {@code <incident-topic>-dlt}. Failures that a retry cannot fix go there straight away.
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        ExponentialBackOff backOff = new ExponentialBackOff(5_000, 2.0);
        backOff.setMaxInterval(60_000);
        backOff.setMaxElapsedTime(10 * 60_000);
        DefaultErrorHandler handler = new DefaultErrorHandler(new DeadLetterPublishingRecoverer(template), backOff);
        handler.addNotRetryableExceptions(AnalysisException.class);
        return handler;
    }

    private static NewTopic topic(String name, AgentProperties.Kafka cfg) {
        return TopicBuilder.name(name).partitions(cfg.partitions()).replicas(cfg.replicationFactor()).build();
    }
}
