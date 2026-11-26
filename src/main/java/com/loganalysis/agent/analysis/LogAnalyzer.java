package com.loganalysis.agent.analysis;

import com.loganalysis.agent.model.Incident;
import com.loganalysis.agent.model.LlmAnalysis;
import com.loganalysis.agent.model.LogEvent;
import java.util.List;

/** Turns an incident into an analysis. The single place where the LLM provider is plugged in. */
public interface LogAnalyzer {

    Result analyze(Incident incident, List<LogEvent> context);

    /** @param model the model that actually produced the answer */
    record Result(LlmAnalysis analysis, String model) {}
}
