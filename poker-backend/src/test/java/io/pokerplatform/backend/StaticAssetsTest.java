package io.pokerplatform.backend;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@TestExecutionListeners(
        listeners = DependencyInjectionTestExecutionListener.class,
        inheritListeners = false
)
class StaticAssetsTest {

    @Autowired
    private WebApplicationContext context;

    @Test
    void servesIndexWithRelativeAssetPathsAndGeneratedAssets() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();

        String html = mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertTrue(html.contains("./assets/"), "index.html should use relative ./assets/ URLs for reverse-proxy compatibility");

        Matcher matcher = Pattern.compile("(?:src|href)=\"\\./(assets/[^\"]+)\"").matcher(html);
        int assetCount = 0;
        while (matcher.find()) {
            String assetPath = "/" + matcher.group(1);
            assetCount++;
            String expectedType = assetPath.endsWith(".css") ? "text/css" : "text/javascript";
            mockMvc.perform(get(assetPath))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(expectedType));
        }
        assertTrue(assetCount >= 2, "Expected at least CSS and JS assets referenced from index.html");
    }
}
