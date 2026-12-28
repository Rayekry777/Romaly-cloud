package com.roamly.voice.service.agent;

import com.roamly.voice.service.agent.AgentPort.Call;
import com.roamly.voice.service.agent.AgentPort.Step;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.message.*;
import io.agentscope.core.model.*;
import io.agentscope.core.tool.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** 单次提问独立的 ReAct 执行器。模型和业务适配器仍在持有策略及身份的轮次线程执行。 */
final class AgentScopeTurn implements Model {
    private final BlockingQueue<Runnable> ready = new LinkedBlockingQueue<>();
    private final Deque<Call> pending = new ArrayDeque<>();
    private final Supplier<Step> decide;
    private final Function<Call, String> dispatch;
    private final Set<String> allowed;
    private final long deadline;
    private Throwable failure;
    private RuntimeException rejected;
    private boolean finished;
    private int iterations;

    AgentScopeTurn(Set<String> allowed, long deadline, Supplier<Step> decide, Function<Call, String> dispatch) {
        this.allowed = Set.copyOf(allowed);
        this.deadline = deadline;
        this.decide = decide;
        this.dispatch = dispatch;
    }

    /** 每轮只有一个订阅。没有模型重试、预览工具或跨轮复用的记忆。 */
    void execute(String system, String question) {
        ExecutionConfig once = ExecutionConfig.builder().maxAttempts(1).build();
        Toolkit toolkit = new Toolkit(ToolkitConfig.builder().parallel(false).executionConfig(once).build());
        for (String name : allowed) {
            if (!AgentPort.DESCRIPTIONS.containsKey(name) || name.startsWith("preview"))
                throw new IllegalArgumentException("query tool only");
            toolkit.registerAgentTool(new QueryTool(name));
        }
        var ctx = RuntimeContext.builder().sessionId(UUID.randomUUID().toString()).build();
        var agent = ReActAgent.builder().name("Roamly").sysPrompt(system).model(this)
                .toolkit(toolkit).maxIters(4).modelExecutionConfig(once).toolExecutionConfig(once)
                .enableMetaTool(false).enablePendingToolRecovery(false).build();
        try {
            var run = agent.prepareRun(List.of(new UserMessage(question)), ctx);
            var subscription = run.stream()
                    .ofType(AgentResultEvent.class).last()
                    .subscribe(result -> ready.add(() -> finished = true),
                            error -> ready.add(() -> failure = error));
            try {
                while (!finished && failure == null) {
                    Runnable command = ready.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                    if (command == null) throw new IllegalStateException("turn expired");
                    command.run();
                }
                if (rejected != null) throw rejected;
                if (failure instanceof RuntimeException error) throw error;
                if (failure != null) throw new IllegalStateException("agent failed", failure);
                if (!pending.isEmpty()) throw new IllegalStateException("incomplete tool round");
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new CancellationException("turn interrupted");
            } finally {
                if (!finished && failure == null) {
                    // 在订阅仍可接收终态时取消单次运行，避免 dispose 先丢弃取消信号。
                    boolean interrupted = Thread.interrupted();
                    try {
                        run.cancel();
                    } finally {
                        subscription.dispose();
                        if (interrupted) Thread.currentThread().interrupt();
                    }
                }
            }
        } finally {
            agent.close();
        }
    }

    // 订阅可能跨 Reactor 线程。只投递命令，不在回调线程获取 Servlet 凭据或阻塞 I/O。
    private <T> Mono<T> onTurn(Supplier<T> work) {
        return Mono.create(sink -> ready.add(() -> {
            try {
                if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted())
                    throw new CancellationException("turn expired");
                if (rejected != null) throw rejected;
                sink.success(work.get());
            } catch (RuntimeException error) {
                if (rejected == null) rejected = error;
                sink.error(error);
            }
        }));
    }

    @Override public String getModelName() { return AgentPolicy.MODEL; }

    /** 保留 Roamly 的受限模型协议，只有经过校验的一批工具调用可以进入 Toolkit。 */
    @Override public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        return onTurn(() -> {
            if (!pending.isEmpty() || ++iterations > 4) throw new IllegalStateException("agent budget");
            Step step = decide.get();
            List<ContentBlock> content = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (Call call : step.calls()) {
                if (!allowed.contains(call.name()) || !ids.add(call.id()))
                    throw new IllegalArgumentException("invalid tool call");
                pending.add(call);
                content.add(new ToolUseBlock(call.id(), call.name(), new HashMap<>(call.args())));
            }
            if (content.isEmpty()) content.add(TextBlock.builder().text(step.text().isBlank() ? "完成" : step.text()).build());
            return ChatResponse.builder().id(UUID.randomUUID().toString()).content(content)
                    .finishReason(pending.isEmpty() ? "stop" : "tool_calls").build();
        }).flux();
    }

    private final class QueryTool implements AgentTool {
        private final String name;
        QueryTool(String name) { this.name = name; }
        @Override public String getName() { return name; }
        @Override public String getDescription() { return AgentPort.DESCRIPTIONS.get(name); }
        @Override public boolean isReadOnly() { return true; }
        @Override public Map<String, Object> getParameters() {
            Map<String, Object> properties = switch (name) {
                case "searchShops" -> Map.of("keyword", Map.of("type", "string", "maxLength", 30));
                case "listProducts", "readReviews", "readPosts", "planRoute" ->
                        Map.of("ref", Map.of("type", "string", "pattern", "^[1-9][0-9]?$"));
                default -> Map.of();
            };
            return Map.of("type", "object", "properties", properties, "additionalProperties", false);
        }
        @Override public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
            return onTurn(() -> {
                Call next = pending.removeFirst();
                if (!next.name().equals(name) || !next.id().equals(param.getToolUseBlock().getId())
                        || !next.args().equals(param.getInput()))
                    throw new IllegalArgumentException("tool binding");
                return ToolResultBlock.of(next.id(), name, TextBlock.builder().text(dispatch.apply(next)).build());
            });
        }
    }
}
