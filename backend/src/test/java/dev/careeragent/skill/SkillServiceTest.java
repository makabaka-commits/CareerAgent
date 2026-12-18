package dev.careeragent.skill;

import dev.careeragent.domain.Models.*;
import dev.careeragent.infrastructure.InMemoryStore;
import org.junit.jupiter.api.*;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class SkillServiceTest {
    private InMemoryStore store; private SkillService service; private Skill java; private Skill redis;
    @BeforeEach void setUp(){store=new InMemoryStore();store.seedSkills();service=new SkillService(store);java=service.normalize("java").orElseThrow();redis=service.normalize("Redis").orElseThrow();}
    @Test void parsesAgentJobAfterCatalogUpgrade(){
        store.skills.values().removeIf(s -> s.category().equals("AI"));
        store.seedSkills();
        store.seedSkills();
        assertThat(service.normalize("Java")).contains(java);
        assertThat(service.detect("熟练使用Codex或Claude Code进行AI辅助开发，Context 工程、Tool Calling、长期记忆(Memory)与RAG模块搭建"))
                .extracting(Skill::code).containsExactlyInAnyOrder("AI_CODING","CONTEXT_ENGINEERING","TOOL_CALLING","LONG_TERM_MEMORY","RAG");
        assertThat(service.detect("storage")).isEmpty();
    }
    @Test void infersAgentSkillsOnlyFromRelevantActions(){
        String resume="用 Spring AI 封装画像、简历、岗位、技能差距和检索 5 个工具，校验资源归属。\n按用户与岗位读取近 3 次面试报告，保留各技能最新评分。\n模拟首次检索无结果，验证补查内容传入生成节点。";
        for(String code:List.of("TOOL_CALLING","LONG_TERM_MEMORY","CONTEXT_ENGINEERING"))
            assertThat(SkillService.agentEvidence(resume,code)).isNotBlank();
        assertThat(SkillService.agentEvidence(resume,"AI_CODING")).isEmpty();
        assertThat(SkillService.agentEvidence("Spring AI 尚未实现工具调用","TOOL_CALLING")).isEmpty();
    }
    @Test void normalizesAliases(){assertThat(service.normalize("SpringBoot")).get().extracting(Skill::code).isEqualTo("SPRING_BOOT");}
    @Test void calculatesDeterministicWeightedScore(){
        long uid=1;store.userSkills.put(1L,new UserSkill(1,uid,java.id(),4,"RESUME","项目中使用 Java 17 开发 REST API",1L,true));
        Job job=new Job(2,uid,"Acme","Java 实习", "", List.of(
                new JobRequirement(java.id(),java.name(),"REQUIRED",3,"熟练 Java"),
                new JobRequirement(redis.id(),redis.name(),"PREFERRED",2,"了解 Redis")),"PARSED", Instant.now());
        SkillGapReport report=service.calculate(uid,job);
        assertThat(report.score()).isBetween(60.0, 75.0);
        assertThat(report.requiredRate()).isEqualTo(100.0);
        assertThat(report.preferredRate()).isEqualTo(0.0);
        assertThat(report.dimensions().evidenceStrength()).isGreaterThan(40.0);
        assertThat(report.missingSkills()).containsExactly("Redis");
    }

    @Test void reportsNoPreferredDimensionAsNotApplicable(){
        Job job=new Job(3,1,"Acme","Java 实习","",List.of(
                new JobRequirement(java.id(),java.name(),"REQUIRED",3,"熟练 Java")),"PARSED",Instant.now());
        assertThat(service.calculate(1,job).preferredRate()).isNull();
    }
}
