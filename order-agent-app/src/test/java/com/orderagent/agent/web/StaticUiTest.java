package com.orderagent.agent.web;

import com.orderagent.agent.support.FakeGatewayConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    private static final Pattern ASSET_JS = Pattern.compile("src=\"(/assets/[^\"]+\\.js)\"");
    private static final Pattern ASSET_CSS = Pattern.compile("href=\"(/assets/[^\"]+\\.css)\"");

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void indexServesVue3ConsoleWithUtf8Charset() {
        ResponseEntity<String> response = restTemplate.getForEntity("/", String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType()).isNotNull();
        assertThat(response.getHeaders().getContentType().toString()).contains("text/html");
        assertThat(response.getHeaders().getContentType().getCharset()).isEqualTo(StandardCharsets.UTF_8);

        String html = response.getBody();
        assertThat(html).isNotNull();
        assertThat(html).contains("<div id=\"app\"></div>");
        assertThat(html).contains("售后理赔台");
        assertThat(ASSET_JS.matcher(html).find()).isTrue();
        assertThat(ASSET_CSS.matcher(html).find()).isTrue();
    }

    @Test
    void builtVueAssetsServeWithUtf8AndPreserveApiAndDecisionContracts() {
        String html = restTemplate.getForObject("/", String.class);
        assertThat(html).isNotNull();

        Matcher cssMatcher = ASSET_CSS.matcher(html);
        assertThat(cssMatcher.find()).as("built CSS asset link in index.html").isTrue();
        String cssPath = cssMatcher.group(1);

        ResponseEntity<String> css = restTemplate.getForEntity(cssPath, String.class);
        assertThat(css.getStatusCode().value()).isEqualTo(200);
        assertThat(css.getHeaders().getContentType()).isNotNull();
        assertThat(css.getHeaders().getContentType().toString()).contains("css");
        assertThat(css.getHeaders().getContentType().getCharset()).isEqualTo(StandardCharsets.UTF_8);

        Matcher jsMatcher = ASSET_JS.matcher(html);
        assertThat(jsMatcher.find()).as("built JS asset script in index.html").isTrue();
        String jsPath = jsMatcher.group(1);

        ResponseEntity<String> js = restTemplate.getForEntity(jsPath, String.class);
        assertThat(js.getStatusCode().value()).isEqualTo(200);
        assertThat(js.getHeaders().getContentType()).isNotNull();
        assertThat(js.getHeaders().getContentType().toString()).contains("javascript");
        assertThat(js.getHeaders().getContentType().getCharset()).isEqualTo(StandardCharsets.UTF_8);
        assertThat(js.getBody())
                .contains("/api/chat/stream", "/api/approvals", "/api/threads/", "/api/config")
                .contains("AUTO_APPROVE_AUDITED")
                .doesNotContain("AUTO_AUDITED");
    }
}
