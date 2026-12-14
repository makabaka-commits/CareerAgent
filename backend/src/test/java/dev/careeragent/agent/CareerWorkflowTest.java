package dev.careeragent.agent;

import dev.careeragent.domain.Models.RetrievedKnowledge;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

class CareerWorkflowTest {
    @Test void rewritesOnceAndPassesEvidenceToGeneration() {
        var ref=new RetrievedKnowledge(1,"Redis","test","TTL","过期时间",1);
        List<String> queries=new ArrayList<>();
        var result=CareerWorkflow.run("面试","INTERVIEW",()->"Redis",q->{
            queries.add(q);
            return q.equals("Redis")?List.of(ref):List.of();
        },(refs,focus)->refs.get(0).title()+" 缓存设计与过期时间",refs->"fallback",step->{});
        assertThat(queries).containsExactly("面试","Redis");
        assertThat(result.reason()).isEmpty();
        assertThat(result.answer()).contains("Redis");
    }

    @Test void generalSkipsJobAndIncompletePlanFallsBack() {
        var result=CareerWorkflow.run("三天计划","GENERAL",()->{throw new AssertionError();},
                q->List.of(),(refs,focus)->"标题",refs->"完整计划",step->{});
        assertThat(result.reason()).isEqualTo("incomplete");
        assertThat(result.answer()).isEqualTo("完整计划");
    }

    @Test void disabledModelDoesNotCallGenerator() {
        var result=CareerWorkflow.run("你好","GENERAL",null,q->List.of(),null,refs->"帮助",step->{});
        assertThat(result.reason()).isEqualTo("model_disabled");
    }

    @Test void revisionUsesFirstDraftAndStopsAfterOneRetry() {
        List<String> drafts=new ArrayList<>();
        var result=CareerWorkflow.run("三天计划","PLAN",null,q->List.of(),(refs,draft)->{
            drafts.add(draft.previous());
            return draft.previous().isEmpty()?"标题":"第一天第二天第三天"+"完成项目和复盘。".repeat(20);
        },refs->"fallback",step->{});
        assertThat(drafts).containsExactly("","标题");
        assertThat(result.reason()).isEmpty();
        assertThat(result.answer()).contains("第三天");
    }
}
