package com.roamly.voice.service;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/** 解码兼容入口的 SSE。只允许最终回答中的 content 进入受控的候选解析器。 */
final class ModelStream {
    private ModelStream() {}

    static JsonObject read(InputStream input, Consumer<String> delta) throws IOException {
        var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()));
        var response = new JsonObject();
        var content = new StringBuilder();
        var line = new StringBuilder();
        boolean stopped = false;
        boolean done = false;
        for (int count = 0; count < 1_000_000; count++) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            int c = reader.read();
            if (c < 0 && line.isEmpty()) break;
            if (c >= 0 && c != '\n') {
                if (line.length() >= 65536) throw new IOException("overlong model frame");
                line.append((char) c);
                continue;
            }
            String frame = line.toString().strip();
            line.setLength(0);
            if (!frame.startsWith("data:")) continue;
            String data = frame.substring(5).strip();
            if ("[DONE]".equals(data)) {
                done = true;
                break;
            }
            var json = JsonParser.parseString(data).getAsJsonObject();
            if (json.has("error")) throw new IOException("model stream error");
            if (json.has("usage") && json.get("usage").isJsonObject()) response.add("usage", json.get("usage"));
            var choices = json.getAsJsonArray("choices");
            if (choices == null || choices.isEmpty()) continue;
            if (stopped || choices.size() != 1) throw new IOException("unexpected choice");
            var choice = choices.get(0).getAsJsonObject();
            var finish = choice.get("finish_reason");
            if (finish != null && !finish.isJsonNull()) {
                if (!"stop".equals(finish.getAsString())) throw new IOException("incomplete model stream");
                stopped = true;
            }
            var chunk = choice.getAsJsonObject("delta");
            if (chunk == null) continue;
            if (chunk.has("tool_calls") && !chunk.get("tool_calls").isJsonNull()
                    || chunk.has("function_call") && !chunk.get("function_call").isJsonNull())
                throw new IOException("unexpected tool");
            var token = chunk.get("content");
            if (token == null || token.isJsonNull()) continue;
            if (!token.isJsonPrimitive() || !token.getAsJsonPrimitive().isString())
                throw new IOException("invalid model content");
            String part = token.getAsString();
            if (content.length() + part.length() > 16384) throw new IOException("overlong summary");
            content.append(part);
            if (!part.isEmpty()) delta.accept(part);
        }
        if (!stopped || !done || content.isEmpty()) throw new IOException("truncated model stream");
        var message = new JsonObject();
        message.addProperty("content", content.toString());
        var choice = new JsonObject();
        choice.add("message", message);
        choice.addProperty("finish_reason", "stop");
        var choices = new JsonArray();
        choices.add(choice);
        response.add("choices", choices);
        return response;
    }
}
