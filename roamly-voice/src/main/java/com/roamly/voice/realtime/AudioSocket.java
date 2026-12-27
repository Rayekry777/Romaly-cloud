package com.roamly.voice.realtime;

import com.alibaba.dashscope.audio.asr.recognition.*;
import com.alibaba.dashscope.audio.tts.SpeechSynthesisResult;
import com.alibaba.dashscope.audio.ttsv2.*;
import com.alibaba.dashscope.common.ResultCallback;
import com.google.gson.Gson;
import com.roamly.voice.service.VoiceSessions;

import io.reactivex.disposables.Disposable;
import io.reactivex.processors.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** 有界 PCM 上行和下行。仅转写及播报，业务调用留在带登录态的请求内。 */
@Component
@lombok.RequiredArgsConstructor
@lombok.extern.slf4j.Slf4j
public class AudioSocket extends AbstractWebSocketHandler {
    private static final Gson JSON = new Gson();
    private final VoiceSessions sessions;

    @Value("${voice.api-key:}")
    private String key;

    record Control(String type, String turnId) {}

    static final class Stream {
        final String turn;
        final com.roamly.voice.service.agent.AgentPolicy.Audio profile;
        volatile boolean done;
        final FlowableProcessor<ByteBuffer> frames =
                PublishProcessor.<ByteBuffer>create().toSerialized();
        final StringBuilder words = new StringBuilder();
        int size, seq;
        Disposable input;
        SpeechSynthesizer output;

        Stream(String turn, com.roamly.voice.service.agent.AgentPolicy.Audio profile) {
            this.turn = turn;
            this.profile = profile;
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession ws) throws IOException {
        if (!permitted(ws)) {
            ws.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        ws.setBinaryMessageSizeLimit(65536);
        ws.setTextMessageSizeLimit(512);
        ws.sendMessage(new TextMessage("{\"type\":\"ready\"}"));
    }

    private boolean permitted(WebSocketSession ws) {
        var policy = sessions.audioPolicy();
        return policy.config().enabled() && policy.stamp().equals(ws.getAttributes().get("voice.policy"));
    }

    private Stream current(WebSocketSession ws) {
        return (Stream) ws.getAttributes().get("voice.stream");
    }

    private void send(WebSocketSession ws, Stream s, String type, String text) {
        synchronized (ws) {
            if (current(ws) != s || !ws.isOpen() || !permitted(ws)) return;
            try {
                ws.sendMessage(
                        new TextMessage(
                                JSON.toJson(
                                        Map.of(
                                                "type", type, "turnId", s.turn, "seq", ++s.seq,
                                                "text", text))));
            } catch (IOException e) {
                log.debug("[语音助手] 音频通道已关闭");
            }
        }
    }

    private void stop(WebSocketSession ws) {
        Stream s = (Stream) ws.getAttributes().remove("voice.stream");
        if (s == null) return;
        if (s.input != null) s.input.dispose();
        s.frames.onComplete();
        if (s.output != null) {
            try {
                s.output.streamingCancel();
            } catch (Exception ignored) {
                log.debug("[语音助手] 播报已结束");
            }
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession ws, CloseStatus status) {
        stop(ws);
    }

    @Override
    protected void handleTextMessage(WebSocketSession ws, TextMessage msg) throws Exception {
        Control c = JSON.fromJson(msg.getPayload(), Control.class);
        if (c == null || c.turnId() == null || !c.turnId().matches("[A-Za-z0-9_-]{1,64}")) {
            ws.close(CloseStatus.BAD_DATA);
            return;
        }
        if ("interrupt".equals(c.type())) {
            stop(ws);
            return;
        }
        if ("turn.end".equals(c.type())) {
            Stream s = current(ws);
            if (s != null && s.turn.equals(c.turnId())) s.frames.onComplete();
            return;
        }
        stop(ws);
        var policy = sessions.audioPolicy();
        if (!policy.stamp().equals(ws.getAttributes().get("voice.policy"))
                || !policy.config().enabled()) {
            ws.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        Stream s = new Stream(c.turnId(), policy.config().audio());
        ws.getAttributes().put("voice.stream", s);
        String sid = (String) ws.getAttributes().get("voice.sid");
        try {
            if (!"speak".equals(c.type()) && !"turn.start".equals(c.type())) {
                ws.close(CloseStatus.BAD_DATA);
                return;
            }
            sessions.audioLimit(sid, "speak".equals(c.type()));
            if (!permitted(ws)) throw new IllegalStateException("audio changed");
            java.util.concurrent.CompletableFuture.delayedExecutor(s.profile.timeoutMs(), TimeUnit.MILLISECONDS)
                    .execute(() -> {
                        synchronized (ws) {
                            if (current(ws) == s && !s.done) {
                                send(ws, s, "error", "音频超时，请使用文字");
                                stop(ws);
                            }
                        }
                    });
            if ("turn.start".equals(c.type())) recognize(ws, s);
            else if ("speak".equals(c.type())) speak(ws, s, sessions.speech(sid, s.turn));
            else ws.close(CloseStatus.BAD_DATA);
        } catch (Exception e) {
            log.warn("[语音助手] 音频服务不可用，原因={}", e.getClass().getSimpleName());
            send(ws, s, "error", "音频暂不可用，请使用文字");
            stop(ws);
        }
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession ws, BinaryMessage msg) throws IOException {
        var s = current(ws);
        if (!sessions.audioPolicy().stamp().equals(ws.getAttributes().get("voice.policy"))) {
            stop(ws);
            ws.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        if (s == null
                || s.input == null
                || (s.size += msg.getPayloadLength()) > 960000
                || msg.getPayloadLength() % 2 != 0) {
            ws.close(CloseStatus.BAD_DATA);
            return;
        }
        byte[] data = new byte[msg.getPayloadLength()];
        msg.getPayload().get(data);
        s.frames.onNext(ByteBuffer.wrap(data));
    }

    private void recognize(WebSocketSession ws, Stream s) throws Exception {
        var param =
                RecognitionParam.builder()
                        .apiKey(key)
                        .model(s.profile.asrModel())
                        .format("pcm")
                        .sampleRate(16000)
                        .build();
        var stream = new Recognition().streamCall(param, s.frames);
        s.input =
                stream.timeout(s.profile.timeoutMs(), TimeUnit.MILLISECONDS)
                        .subscribe(
                                result -> {
                                    if (result.getSentence() == null
                                            || result.getSentence().getText() == null) return;
                                    String text = result.getSentence().getText();
                                    send(ws, s, "asr.partial", s.words.toString() + text);
                                    if (result.isSentenceEnd()) s.words.append(text);
                                },
                                e -> send(ws, s, "error", "识别失败，请重试或输入文字"),
                                () -> { s.done = true; send(ws, s, "asr.final", s.words.toString()); });
    }

    private void speak(WebSocketSession ws, Stream s, String message) throws Exception {
        var param =
                SpeechSynthesisParam.builder()
                        .apiKey(key)
                        .model(s.profile.ttsModel())
                        .voice(s.profile.speaker())
                        .format(SpeechSynthesisAudioFormat.PCM_16000HZ_MONO_16BIT)
                        .build();
        var callback =
                new ResultCallback<SpeechSynthesisResult>() {
                    @Override
                    public void onEvent(SpeechSynthesisResult event) {
                        var audio = event.getAudioFrame();
                        if (audio == null || !audio.hasRemaining()) return;
                        synchronized (ws) {
                            if (current(ws) != s || !ws.isOpen() || !permitted(ws)) return;
                            try {
                                ws.sendMessage(new BinaryMessage(audio));
                            } catch (IOException e) {
                                log.debug("[语音助手] 播放已中断");
                            }
                        }
                    }

                    @Override
                    public void onComplete() {
                        s.done = true;
                        s.output = null;
                        send(ws, s, "audio.end", "");
                    }

                    @Override
                    public void onError(Exception e) {
                        s.done = true;
                        send(ws, s, "error", "播报失败，可查看文字");
                    }
                };
        s.output = new SpeechSynthesizer(param, callback);
        send(ws, s, "audio.start", "");
        if (!permitted(ws)) {
            stop(ws);
            return;
        }
        s.output.streamingCall(message);
        s.output.asyncStreamingComplete();
    }
}
