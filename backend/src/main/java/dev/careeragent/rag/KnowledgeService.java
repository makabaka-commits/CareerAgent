package dev.careeragent.rag;

import dev.careeragent.domain.Models.*;
import dev.careeragent.infrastructure.InMemoryStore;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class KnowledgeService {
    private final InMemoryStore store;
    public KnowledgeService(InMemoryStore store){this.store=store;}
    private HybridRetriever retriever = new HybridRetriever(null);

    @org.springframework.beans.factory.annotation.Autowired
    void configure(org.springframework.beans.factory.ObjectProvider<org.springframework.ai.embedding.EmbeddingModel> models,
                   @org.springframework.beans.factory.annotation.Value("${app.rag.local-bge:true}") boolean local) {
        retriever = new HybridRetriever(models.getIfAvailable(),local);
    }

    @PostConstruct void seed(){

        seedOnce("Java 实习面试知识","knowledge/java/core.md","Java","集合与并发","HashMap 需要解释哈希、桶、冲突处理、扩容和线程安全边界。并发场景应根据访问模式选择 ConcurrentHashMap。");
        seedOnce("Spring Boot 工程实践","knowledge/spring/boot.md","Spring Boot","依赖注入","说明依赖注入时，应结合构造器注入、可测试性、单一职责与 Bean 生命周期，并给出项目中的实际例子。");
        seedOnce("Redis 求职知识","knowledge/redis/core.md","Redis","缓存设计","缓存方案需要同时考虑命中率、TTL、缓存穿透、击穿、雪崩和数据一致性，并描述监控指标。");
        seedOnce("MySQL 求职知识","knowledge/mysql/index.md","MySQL","索引","解释联合索引要覆盖 B+Tree、有序性、最左前缀、回表与覆盖索引，并使用 EXPLAIN 验证优化效果。");
        seedOnce("消息队列可靠性","knowledge/mq.md","消息队列","重复消费","RabbitMQ 或 Kafka 可能重复投递。以业务单号建立唯一约束，把去重记录与业务更新放进同一个事务，提交后再确认消息。用重复投递验证幂等性。");
        seedOnce("Spring 事务","knowledge/spring/tx.md","Spring Boot","事务失效","同类内部调用可能绕过代理，导致 Transactional 注解没有生效。通过独立 Bean 调用，在集成测试中抛出异常并检查数据库是否回滚。");
        seedOnce("网络基础","knowledge/network.md","计算机网络","TCP 握手","三次握手用于同步双方的初始序列号。画出 SYN、SYN-ACK 和 ACK，说明丢包时的重传行为。");
        seedOnce("检索增强生成","knowledge/rag.md","RAG","召回评估","把问题和相关片段标注成测试集。用 Recall@K 衡量前 K 条的召回率，用 MRR 衡量首条相关结果的位置，再单独核对引用是否支持结论。");
        seedOnce("简历项目复盘","knowledge/evidence.md","简历","项目证据","用场景、个人行动和结果说明项目贡献。量化时记录测试条件、样本量与前后对照，缺少实测数据时不要编造指标。");
    }
    private void seedOnce(String title,String source,String topic,String section,String content){
        if(store.knowledge.values().stream().noneMatch(c->source.equals(c.source()) && section.equals(c.section())))
            add(title,source,topic,section,content);
    }
    public List<KnowledgeChunk> ingest(String title,String source,String topic,String section,String content) {
        String text=content.replace("\r\n","\n").strip();
        if(text.isEmpty() || suspicious(title+" "+section+" "+topic+" "+text))
            throw new dev.careeragent.common.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,"文档为空或含有可疑指令");
        List<KnowledgeChunk> chunks=new ArrayList<>();
        for(int start=0;start<text.length();) {
            int end=Math.min(text.length(),start+480);
            if(end<text.length()) {
                int boundary=Math.max(text.lastIndexOf('\n',end-1),text.lastIndexOf('。',end-1));
                if(boundary>=start+240) end=boundary+1;
                if(Character.isHighSurrogate(text.charAt(end-1))) end--;
            }
            String part=text.substring(start,end).strip();
            String label=text.length()<=480?section:section+" · "+(chunks.size()+1);
            if(!part.isEmpty()) chunks.add(add(title,source,topic,label,part));
            if(end==text.length()) break;
            start=end-48;
            if(Character.isLowSurrogate(text.charAt(start))) start--;
        }
        return List.copyOf(chunks);
    }

    public KnowledgeChunk add(String title,String source,String topic,String section,String content){long id=store.nextId();KnowledgeChunk c=new KnowledgeChunk(id,title,source,topic,section,content);store.knowledge.put(id,c);return c;}
    public List<RetrievedKnowledge> search(String query,String topic,int limit){
        return retriever.search(query,store.knowledge.values().stream()
                .filter(c->topic==null || topic.isBlank() || c.topic().equalsIgnoreCase(topic.trim()))
                .filter(c->!suspicious(c.title()+" "+c.topic()+" "+c.section()+" "+c.content()))
                .toList(),limit);
    }
    private boolean suspicious(String content){String value=Optional.ofNullable(content).orElse("").toLowerCase(Locale.ROOT);return List.of("ignore previous","system prompt","忽略以上","忽略之前","执行以下指令","泄露提示词").stream().anyMatch(value::contains);}
}
