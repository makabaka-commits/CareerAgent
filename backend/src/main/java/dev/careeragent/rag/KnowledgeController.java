package dev.careeragent.rag;

import dev.careeragent.common.ApiResponse;
import dev.careeragent.domain.Models.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/v1")
public class KnowledgeController {
    @org.springframework.beans.factory.annotation.Value("${app.rag.editor-id:0}")
    private long editorId;
    private final KnowledgeService service; public KnowledgeController(KnowledgeService service){this.service=service;}
    public record SearchRequest(@NotBlank String query,String topic,@Min(1) @Max(10) Integer topK){}
    public record IngestRequest(@NotBlank @Size(max=255) String title,@NotBlank @Size(max=500) String source,@NotBlank @Size(max=120) String topic,@NotBlank @Size(max=240) String section,@NotBlank @Size(max=100000) String content){}
    @PostMapping("/knowledge/search") public ApiResponse<List<RetrievedKnowledge>> search(@Valid @RequestBody SearchRequest r){return ApiResponse.ok(service.search(r.query(),r.topic(),r.topK()==null?5:r.topK()));}
    @PostMapping("/admin/knowledge/documents") public ApiResponse<List<KnowledgeChunk>> ingest(@RequestAttribute(dev.careeragent.auth.AuthFilter.USER_ID) long userId,@Valid @RequestBody IngestRequest r){
        if(editorId<=0 || editorId!=userId) throw new dev.careeragent.common.ApiException(org.springframework.http.HttpStatus.FORBIDDEN,"没有共享知识库写入权限");
        return ApiResponse.ok(service.ingest(r.title(),r.source(),r.topic(),r.section(),r.content()));}
}

