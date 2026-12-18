package com.orderagent.agent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "order-agent")
public class AgentProperties {

    private Llm llm = new Llm();
    private Hitl hitl = new Hitl();
    private String mcpAdminBaseUrl = "http://localhost:8081";

    public Llm getLlm() {
        return llm;
    }

    public void setLlm(Llm llm) {
        this.llm = llm;
    }

    public Hitl getHitl() {
        return hitl;
    }

    public void setHitl(Hitl hitl) {
        this.hitl = hitl;
    }

    public String getMcpAdminBaseUrl() {
        return mcpAdminBaseUrl;
    }

    public void setMcpAdminBaseUrl(String mcpAdminBaseUrl) {
        this.mcpAdminBaseUrl = mcpAdminBaseUrl;
    }

    public static class Llm {

        private String mode = "auto";
        private int maxSteps = 8;
        private int maxTokensPerThread = 20000;
        private String model = "MiniMax-M3.1-Flash";
        private int timeoutMs = 15000;

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public int getMaxSteps() {
            return maxSteps;
        }

        public void setMaxSteps(int maxSteps) {
            this.maxSteps = maxSteps;
        }

        public int getMaxTokensPerThread() {
            return maxTokensPerThread;
        }

        public void setMaxTokensPerThread(int maxTokensPerThread) {
            this.maxTokensPerThread = maxTokensPerThread;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public int getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(int timeoutMs) {
            this.timeoutMs = timeoutMs;
        }
    }

    public static class Hitl {

        private long fastAutoMaxCents = 5000;
        private long auditedAutoMaxCents = 20000;

        public long getFastAutoMaxCents() {
            return fastAutoMaxCents;
        }

        public void setFastAutoMaxCents(long fastAutoMaxCents) {
            this.fastAutoMaxCents = fastAutoMaxCents;
        }

        public long getAuditedAutoMaxCents() {
            return auditedAutoMaxCents;
        }

        public void setAuditedAutoMaxCents(long auditedAutoMaxCents) {
            this.auditedAutoMaxCents = auditedAutoMaxCents;
        }
    }
}
