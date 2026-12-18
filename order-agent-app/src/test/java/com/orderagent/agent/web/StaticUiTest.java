package com.orderagent.agent.web;

import com.orderagent.agent.support.FakeGatewayConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:postgresql://localhost:5432/order_agent_test",
        "spring.flyway.clean-disabled=false",
        "spring.ai.mcp.client.enabled=false",
        "order-agent.llm.mode=offline-rule",
        "order-agent.rag.embedding.provider=hash"
})
@Import(FakeGatewayConfig.class)
class StaticUiTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void indexServesThreePaneConsoleWithThreeScripts() {
        ResponseEntity<String> response = restTemplate.getForEntity("/", String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).contains("text/html");
        String html = response.getBody();
        assertThat(html).contains("id=\"pane-dialog\"", "id=\"pane-trace\"", "id=\"pane-ledger\"");
        assertThat(html).contains("data-script=\"fast\"", "data-script=\"hitl\"", "data-script=\"deny\"");
        assertThat(html).contains("/styles.css", "/app.js");
        assertThat(html).contains("售后理赔台");
    }

    @Test
    void staticAssetsAreServedForTheConsole() {
        ResponseEntity<String> css = restTemplate.getForEntity("/styles.css", String.class);
        assertThat(css.getStatusCode().value()).isEqualTo(200);
        assertThat(css.getHeaders().getContentType().toString()).contains("css");

        ResponseEntity<String> js = restTemplate.getForEntity("/app.js", String.class);
        assertThat(js.getStatusCode().value()).isEqualTo(200);
        assertThat(js.getHeaders().getContentType().toString()).contains("javascript");
        assertThat(js.getBody())
                .contains("/api/chat/stream", "/api/approvals", "/api/threads/", "/api/config")
                .contains("'AUTO_APPROVE_AUDITED'")
                .doesNotContain("'AUTO_AUDITED'");
    }
}
