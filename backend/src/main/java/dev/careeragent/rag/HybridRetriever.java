package dev.careeragent.rag;

import dev.careeragent.domain.Models.*;
import org.springframework.ai.embedding.EmbeddingModel;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

final class HybridRetriever {
    private static final Pattern TOKEN = Pattern.compile("[a-z0-9+#]+|(?=(\\p{IsHan}{2}))");
    private final java.util.function.Function<List<String>,List<float[]>> embed;
    private static class Local {
        static final dev.langchain4j.model.embedding.EmbeddingModel BGE =
            new dev.langchain4j.model.embedding.onnx.bgesmallzhv15q.BgeSmallZhV15QuantizedEmbeddingModel();
    }
    private final Map<KnowledgeChunk,float[]> cache = new ConcurrentHashMap<>();
    HybridRetriever(EmbeddingModel model) { this(model,false); }
    HybridRetriever(EmbeddingModel model,boolean local) {
        if(model!=null) embed=model::embed;
        else if(local) embed=texts->Local.BGE.embedAll(texts.stream()
                .map(dev.langchain4j.data.segment.TextSegment::from).toList()).content().stream()
                .map(dev.langchain4j.data.embedding.Embedding::vector).toList();
        else embed=null;
    }

    private static Map<String,Integer> terms(String text) {
        Map<String,Integer> counts = new HashMap<>();
        var matcher=TOKEN.matcher(text.toLowerCase(Locale.ROOT));
        while(matcher.find()) {
            String word=matcher.group(1)==null?matcher.group():matcher.group(1);
            if(word.length()>1) counts.merge(word,1,Integer::sum);
        }
        return counts;
    }

    private static String document(KnowledgeChunk c) {
        return c.topic()+" "+c.section()+" "+c.title()+" "+c.content();
    }

    List<RetrievedKnowledge> search(String query,List<KnowledgeChunk> chunks,int limit) {
        return search(query, chunks, limit, Mode.DEFAULT);
    }

    enum Mode { DEFAULT, BM25, BGE, RRF, RERANK, WEIGHTED }

    List<RetrievedKnowledge> search(String query, List<KnowledgeChunk> chunks, int limit, Mode mode) {
        if(query==null || query.isBlank() || chunks.isEmpty()) return List.of();
        if (mode == Mode.BGE) return results(semantic(query, chunks), limit);
        var words=terms(query).keySet();
        Map<KnowledgeChunk,Map<String,Integer>> docs=new LinkedHashMap<>();
        Map<String,Integer> df=new HashMap<>();
        for(var chunk:chunks) {
            var counts=terms(document(chunk));
            docs.put(chunk,counts);
            counts.keySet().forEach(w->df.merge(w,1,Integer::sum));
        }
        double avg=Math.max(1,docs.values().stream().mapToInt(HybridRetriever::length).average().orElse(1));
        Map<KnowledgeChunk,Double> lexical=new HashMap<>();
        docs.forEach((chunk,counts)->{
            double norm=1.2*(0.25+0.75*length(counts)/avg);
            double score=0;
            for(String word:words) {
                int tf=counts.getOrDefault(word,0);
                if(tf==0) continue;
                double idf=Math.log((docs.size()+1.0)/(df.get(word)+0.5));
                score+=idf*tf*2.2/(tf+norm);
            }
            if(score>0) lexical.put(chunk,score);
        });
        if (mode == Mode.BM25) return results(lexical, limit);
        Map<KnowledgeChunk,Double> fused=new HashMap<>();
        // Keep exact technical terms competitive when both retrievers return long lists.
        Map<KnowledgeChunk,Double> vectors = Map.of();
        if (embed != null) {
            try {
                vectors = semantic(query, chunks);
            } catch (RuntimeException | LinkageError e) {
                if (mode != Mode.DEFAULT) throw e;
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Embedding unavailable, using BM25 ({})",e.getClass().getSimpleName());
            }
        }
        boolean weighted = !vectors.isEmpty() && (mode == Mode.DEFAULT || mode == Mode.WEIGHTED);
        int k = weighted ? 5 : 60;
        fuse(lexical, fused, k, weighted ? 1.25 : 1);
        fuse(vectors, fused, k, weighted ? 0.75 : 1);
        if (mode == Mode.RRF) return results(fused, limit);
        // Rerank the RRF shortlist by query coverage and exact phrases.
        String phrase=query.strip().toLowerCase(Locale.ROOT);
        fused.replaceAll((chunk,rrf)->{
            double hits=words.stream().filter(docs.get(chunk)::containsKey).count();
            double coverage=hits/Math.max(1,words.size());
            double exact=phrase.length()>1 && document(chunk).toLowerCase(Locale.ROOT).contains(phrase)?1:0;
            return 0.65*rrf*(k+1)/2+0.25*coverage+0.10*exact;
        });
        return results(fused, limit);
    }

    private static List<RetrievedKnowledge> results(Map<KnowledgeChunk, Double> fused, int limit) {
        Set<String> seen=new HashSet<>();
        return ranked(fused).stream().filter(c->seen.add(c.content())).limit(Math.max(1,Math.min(10,limit)))
                .map(c->new RetrievedKnowledge(c.id(),c.title(),c.source(),c.section(),c.content(),fused.get(c))).toList();
    }

    private static int length(Map<String,Integer> counts) {
        return counts.values().stream().mapToInt(Integer::intValue).sum();
    }

    private static List<KnowledgeChunk> ranked(Map<KnowledgeChunk,Double> scores) {
        return scores.keySet().stream().sorted(Comparator.<KnowledgeChunk>comparingDouble(scores::get)
                .reversed().thenComparingLong(KnowledgeChunk::id)).toList();
    }

    private static void fuse(Map<KnowledgeChunk,Double> scores,Map<KnowledgeChunk,Double> fused, int k, double weight) {
        int rank=0;
        for(var chunk:ranked(scores)) {
            if(++rank>20) break;
            fused.merge(chunk,weight/(k+rank),Double::sum);
        }
    }

    private Map<KnowledgeChunk,Double> semantic(String query,List<KnowledgeChunk> chunks) {
        var missing=chunks.stream().filter(c->!cache.containsKey(c)).toList();
        for(int start=0;start<missing.size();start+=16) {
            var batch=missing.subList(start,Math.min(start+16,missing.size()));
            var vectors=embed.apply(batch.stream().map(HybridRetriever::document).toList());
            for(int i=0;i<batch.size();i++) cache.put(batch.get(i),vectors.get(i));
        }
        var q=embed.apply(List.of(query)).get(0);
        Map<KnowledgeChunk,Double> scores=new HashMap<>();
        for(var c:chunks) {
            var v=cache.get(c);
            if(q.length!=v.length) continue;
            double dot=0,a=0,b=0;
            for(int i=0;i<q.length;i++){dot+=q[i]*v[i];a+=q[i]*q[i];b+=v[i]*v[i];}
            double similarity=dot/Math.sqrt(a*b);
            if(similarity>=0.45) scores.put(c,similarity);
        }
        return scores;
    }
}
