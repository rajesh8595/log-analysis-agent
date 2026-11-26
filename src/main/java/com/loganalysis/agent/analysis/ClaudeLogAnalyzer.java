package com.loganalysis.agent.analysis;

import com.anthropic.client.AnthropicClient;
import com.anthropic.errors.BadRequestException;
import com.anthropic.errors.NotFoundException;
import com.anthropic.errors.PermissionDeniedException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.anthropic.models.beta.messages.StructuredMessage;
import com.anthropic.models.beta.messages.StructuredMessageCreateParams;
import com.loganalysis.agent.config.AgentProperties;
import com.loganalysis.agent.model.Incident;
import com.loganalysis.agent.model.LlmAnalysis;
import com.loganalysis.agent.model.LogEvent;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Analyses incidents with Claude, using structured outputs so the answer always matches {@link LlmAnalysis}. */
public class ClaudeLogAnalyzer implements LogAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(ClaudeLogAnalyzer.class);
    private static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";

    private final AnthropicClient client;
    private final AgentProperties.Llm cfg;
    private final PromptBuilder prompts;

    public ClaudeLogAnalyzer(AnthropicClient client, AgentProperties.Llm cfg) {
        this.client = client;
        this.cfg = cfg;
        this.prompts = new PromptBuilder(cfg.maxLogChars());
    }

    @Override
    public Result analyze(Incident incident, List<LogEvent> context) {
        StructuredMessage<LlmAnalysis> message;
        try {
            message = client.beta().messages().create(buildRequest(incident, context));
        } catch (BadRequestException | UnauthorizedException | PermissionDeniedException | NotFoundException e) {
            // Wrong request, credentials or model name: retrying will not help.
            throw new AnalysisException("LLM request rejected: " + e.getMessage(), e);
        }
        // Rate limits, overload, 5xx and network errors are retried by the SDK first and then
        // propagate, so the Kafka error handler redelivers the incident later.

        BetaStopReason stop = message.stopReason().orElse(null);
        if (BetaStopReason.REFUSAL.equals(stop)) {
            throw new AnalysisException("LLM declined to analyse incident " + incident.id());
        }
        if (BetaStopReason.MAX_TOKENS.equals(stop)) {
            throw new AnalysisException("LLM answer for incident " + incident.id()
                    + " was cut off at agent.llm.max-tokens=" + cfg.maxTokens() + "; raise the limit");
        }

        LlmAnalysis analysis = message.content().stream()
                .flatMap(block -> block.text().stream())
                .map(text -> text.text())
                .findFirst()
                .orElseThrow(() -> new AnalysisException("LLM returned no analysis for incident " + incident.id()));

        log.debug("Analysed incident {}: {} input / {} output tokens", incident.id(),
                message.usage().inputTokens(), message.usage().outputTokens());
        return new Result(analysis, message.model().asString());
    }

    StructuredMessageCreateParams<LlmAnalysis> buildRequest(Incident incident, List<LogEvent> context) {
        StructuredMessageCreateParams.Builder<LlmAnalysis> request = MessageCreateParams.builder()
                .model(cfg.model())
                .maxTokens(cfg.maxTokens())
                .system(PromptBuilder.SYSTEM)
                .outputConfig(LlmAnalysis.class, BetaOutputConfig.Effort.of(cfg.effort().toLowerCase()))
                .addUserMessage(prompts.userPrompt(incident, context));
        if (cfg.refusalFallback()) {
            request.addBeta(FALLBACK_BETA).fallbacksDefault();
        }
        return request.build();
    }
}
