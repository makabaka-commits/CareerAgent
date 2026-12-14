package dev.careeragent.agent;

import dev.careeragent.domain.Models.*;
import org.bsc.langgraph4j.*;
import org.bsc.langgraph4j.state.AgentState;
import java.util.*;
import java.util.function.*;
import static org.bsc.langgraph4j.StateGraph.*;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;

final class CareerWorkflow {
    record Draft(String focus,String previous) {}
    record Result(String answer,String reason,List<String> steps,List<RetrievedKnowledge> refs) {}
    // Each graph captures only one request's callbacks. No tools or emitters enter serialized state.
    static Result run(String prompt,String intent,Supplier<String> focus,
                      Function<String,List<RetrievedKnowledge>> retrieve,
                      BiFunction<List<RetrievedKnowledge>,Draft,String> generate,
                      Function<List<RetrievedKnowledge>,String> fallback,Consumer<String> status) {
        List<String> steps=new ArrayList<>();
        List<RetrievedKnowledge> refs=new ArrayList<>();
        Consumer<String> step=name->{steps.add(name);status.accept(name);};
        try {
            var graph=new StateGraph<>(AgentState::new)
                .addNode("route",node_async(s->{
                    step.accept("意图识别 · "+intent);
                    return Map.of("intent",intent);
                }))
                .addNode("gap",node_async(s->{
                    step.accept("分析岗位差距");
                    return Map.of("focus",focus.get());
                }))
                .addNode("retrieve",node_async(s->{
                    step.accept("检索知识库");
                    refs.addAll(retrieve.apply(prompt));
                    return Map.of("hits",refs.size());
                }))
                .addNode("rewrite",node_async(s->{
                    step.accept("根据岗位补充检索");
                    refs.addAll(retrieve.apply(s.<String>value("focus").orElseThrow()));
                    return Map.of("hits",refs.size());
                }))
                .addNode("generate",node_async(s->{
                    boolean retry=s.value("revised").isPresent();
                    step.accept(retry?"复核初稿并重新生成":"生成回答");
                    if(generate==null) return Map.of("reason","model_disabled");
                    try {
                        String answer=generate.apply(List.copyOf(refs),new Draft(s.<String>value("focus").orElse(""),s.<String>value("answer").orElse("")));
                        return Map.of("answer",AgentChatService.sanitizeAnswer(answer));
                    } catch(RuntimeException e) {
                        String reason=e.getCause() instanceof java.util.concurrent.TimeoutException?"timeout":"model_error";
                        org.slf4j.LoggerFactory.getLogger(CareerWorkflow.class).warn("Generation failed: {} ({})",reason,e.getClass().getSimpleName());
                        return Map.of("reason",reason);
                    }
                }))
                .addNode("check",node_async(s->{
                    step.accept("检查回答完整性");
                    String reason=s.<String>value("reason").orElse("");
                    if(reason.isEmpty() && AgentChatService.shouldFallback(prompt,s.<String>value("answer").orElse("")))
                        reason="incomplete";
                    return Map.of("reason",reason);
                }))
                .addNode("reflect",node_async(s->{
                    step.accept("初稿不完整，准备一次修订");
                    return Map.of("revised",true,"reason","");
                }))
                .addNode("fallback",node_async(s->{
                    step.accept("使用规则回答 · "+s.value("reason").orElseThrow());
                    return Map.of("answer",fallback.apply(refs));
                }))
                .addEdge(START,"route")
                .addConditionalEdges("route",edge_async(s->focus!=null && !"GENERAL".equals(s.value("intent").orElseThrow())?"gap":"retrieve"),
                        Map.of("gap","gap","retrieve","retrieve"))
                .addEdge("gap","retrieve")
                .addConditionalEdges("retrieve",edge_async(s->s.<Integer>value("hits").orElseThrow()==0 &&
                        !s.<String>value("focus").orElse("").isBlank()?"rewrite":"generate"),
                        Map.of("rewrite","rewrite","generate","generate"))
                .addEdge("rewrite","generate")
                .addEdge("generate","check")
                .addConditionalEdges("check",edge_async(s->{
                    String reason=s.<String>value("reason").orElseThrow();
                    if(reason.isEmpty()) return "ok";
                    return reason.equals("incomplete") && s.value("revised").isEmpty()?"reflect":"fallback";
                }),Map.of("ok",END,"fallback","fallback","reflect","reflect"))
                .addEdge("reflect","generate")
                .addEdge("fallback",END).compile();
            var result=graph.invoke(Map.<String,Object>of()).orElseThrow();
            return new Result(result.<String>value("answer").orElseThrow(),result.<String>value("reason").orElseThrow(),steps,refs);
        } catch(GraphStateException e) {throw new IllegalStateException("Invalid career workflow",e);}
    }
}
