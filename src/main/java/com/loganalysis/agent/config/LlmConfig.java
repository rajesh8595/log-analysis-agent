package com.loganalysis.agent.config;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.loganalysis.agent.analysis.ClaudeLogAnalyzer;
import com.loganalysis.agent.analysis.LogAnalyzer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

@Configuration
class LlmConfig {

    /**
     * To plug in a different LLM provider, set {@code agent.llm.provider} to another value and
     * define your own {@link LogAnalyzer} bean.
     */
    @Bean
    @ConditionalOnProperty(name = "agent.llm.provider", havingValue = "claude", matchIfMissing = true)
    LogAnalyzer logAnalyzer(AgentProperties props) {
        AnthropicOkHttpClient.Builder builder = AnthropicOkHttpClient.builder().fromEnv();
        if (StringUtils.hasText(props.llm().apiKey())) {
            builder.apiKey(props.llm().apiKey());
        }
        AnthropicClient client = builder.build();
        return new ClaudeLogAnalyzer(client, props.llm());
    }
}
