package com.roamly.voice.service;

import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

class ModelStreamTest {
    private static final String FIRST = """
            data: {"choices":[{"delta":{"reasoning_content":"内部思考"}}]}

            data: {"choices":[{"delta":{"content":"[1]热乎的泡馍。\\n"}}]}

            """;
    private static final String LAST = """
            data: {"choices":[{"delta":{"content":"[2]也可以吃面。"}}]}
            data: {"choices":[{"delta":{},"finish_reason":"stop"}]}
            data: {"choices":[],"usage":{"total_tokens":71}}
            data: [DONE]
            """;

    @Test
    void emitsBeforeEndEvenWhenUtf8IsSplit() throws Exception {
        var parts = new LinkedBlockingQueue<String>();
        try (var in = new PipedInputStream(); var out = new PipedOutputStream(in);
                var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = workers.submit(() -> ModelStream.read(in,parts::add));
            try {
                for (byte b : FIRST.getBytes(StandardCharsets.UTF_8)) out.write(b);
                out.flush();
                assertEquals("[1]热乎的泡馍。\n",parts.poll(2,TimeUnit.SECONDS));
                assertFalse(result.isDone());
                out.write(LAST.getBytes(StandardCharsets.UTF_8));
                out.flush();
                var response = result.get(2,TimeUnit.SECONDS);
                assertEquals(71,IntentModel.actualTokens(response));
                assertEquals("[1]热乎的泡馍。\n[2]也可以吃面。",IntentModel.parse(response).text());
            } finally {
                result.cancel(true);
            }
        }
    }

    @Test
    void rejectsTruncationToolsAndExcessiveLines() {
        for (String sample : List.of(FIRST,FIRST+LAST.replace("stop","length"),
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{}]}}]}\n", "x".repeat(65537))) {
            var in = new ByteArrayInputStream(sample.getBytes(StandardCharsets.UTF_8));
            assertThrows(IOException.class,() -> ModelStream.read(in,t -> {}));
        }
    }
}
