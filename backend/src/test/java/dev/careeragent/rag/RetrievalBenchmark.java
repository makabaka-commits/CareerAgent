package dev.careeragent.rag;

import dev.careeragent.domain.Models.KnowledgeChunk;
import dev.careeragent.domain.Models.RetrievedKnowledge;
import dev.careeragent.infrastructure.InMemoryStore;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RetrievalBenchmark {
    record Sample(String section, String query) {}

    @Test void compareRankings() throws Exception {
        var store = new InMemoryStore();
        var service = new KnowledgeService(store);
        service.seedCore(); // Keep the original 27-chunk benchmark corpus fixed.
        for (String line : Files.readAllLines(Path.of("src/test/resources/distractors.txt"))) {
            String[] fields = line.split("\\|");
            service.add(fields[0] + " 面试知识", "benchmark", fields[0], fields[1], fields[2]);
        }
        assertEquals(27, store.knowledge.size());
        var docs = store.knowledge.values().stream().sorted(Comparator.comparingLong(KnowledgeChunk::id)).toList();
        var samples = new ArrayList<Sample>();
        for (String line : Files.readAllLines(Path.of("src/test/resources/retrieval.txt"))) {
            String[] fields = line.split("\\|");
            if (!fields[0].equals("-")) {
                assertEquals(1, docs.stream().filter(c -> c.section().equals(fields[0])).count());
            }
            for (int i=1; i<fields.length; i++) samples.add(new Sample(fields[0], fields[i]));
        }
        assertEquals(60, samples.stream().map(Sample::query).distinct().count());
        Collections.shuffle(samples, new Random(42));
        var details = new ArrayList<String>();
        details.add("mode\tquery\texpected\tresults\tmicroseconds");
        for (var mode : HybridRetriever.Mode.values()) {
            if (mode == HybridRetriever.Mode.DEFAULT) continue;
            var retriever = new HybridRetriever(null, true);
            for (int i=0; i<5; i++) retriever.search("预热", docs, 3, mode);
            int hits=0, positives=0, rejected=0;
            double reciprocal=0;
            var times = new ArrayList<Long>();
            for (var sample : samples) {
                long start = System.nanoTime();
                var results = retriever.search(sample.query(), docs, 3, mode);
                long micros = (System.nanoTime()-start)/1000;
                times.add(micros);
                var sections = results.stream().map(RetrievedKnowledge::section).toList();
                details.add(String.join("\t", mode.name(), sample.query(), sample.section(),
                        String.join(",", sections), Long.toString(micros)));
                if (sample.section().equals("-")) {
                    if (sections.isEmpty()) rejected++;
                    continue;
                }
                positives++;
                int rank = sections.indexOf(sample.section()) + 1;
                if (rank > 0) {
                    hits++;
                    reciprocal += 1.0 / rank;
                }
            }
            assertEquals(54, positives);
            if (mode == HybridRetriever.Mode.WEIGHTED) {
                assertTrue(hits >= 47 && reciprocal / positives >= 0.78, "Hybrid ranking regression");
            }
            Collections.sort(times);
            System.out.printf(Locale.ROOT, "%s hit=%d/%d MRR@3=%.4f empty=%d/%d p95=%.3fms%n",
                    mode, hits, positives, reciprocal/positives, rejected, samples.size()-positives,
                    times.get((int)Math.ceil(times.size()*0.95)-1)/1000.0);
        }
        Files.write(Path.of("target/retrieval.tsv"), details);
    }
}
