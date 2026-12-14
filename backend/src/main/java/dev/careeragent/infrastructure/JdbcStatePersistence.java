package dev.careeragent.infrastructure;

import dev.careeragent.domain.Models.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/** Relational durable storage for the application's in-memory working set. */
@Component
@ConditionalOnProperty(name = "app.persistence.mode", havingValue = "jdbc")
public class JdbcStatePersistence implements StatePersistence {
    private final JdbcClient jdbc; private final ObjectMapper json; private final TransactionTemplate transactions;
    public JdbcStatePersistence(JdbcClient jdbc,ObjectMapper json,TransactionTemplate transactions){this.jdbc=jdbc;this.json=json;this.transactions=transactions;}

    private StoreSnapshot committed;

    @Override public synchronized Optional<StoreSnapshot> load(){
        committed = null; // Legacy snapshots still need their first relational insert.
        Long lastId=jdbc.sql("SELECT last_value FROM app_sequence WHERE name='global'").query(Long.class).optional().orElse(null);
        if(lastId==null)return legacySnapshot();
        try{
            Map<Long,User> users=map(jdbc.sql("SELECT * FROM user_account").query((r,n)->new User(r.getLong("id"),r.getString("username"),r.getString("email"),r.getString("password_hash"),instant(r,"created_at"))).list(),User::id);
            Map<Long,Profile> profiles=map(jdbc.sql("SELECT * FROM career_profile").query((r,n)->new Profile(r.getLong("user_id"),r.getString("school"),r.getString("major"),r.getString("grade"),r.getString("target_position"),r.getString("target_city"),r.getString("self_description"))).list(),Profile::userId);
            Map<Long,Skill> skills=map(jdbc.sql("SELECT * FROM skill").query((r,n)->new Skill(r.getLong("id"),r.getString("code"),r.getString("name"),r.getString("category"),read(r.getString("aliases_json"),new TypeReference<List<String>>(){}))).list(),Skill::id);
            Map<Long,UserSkill> userSkills=map(jdbc.sql("SELECT * FROM user_skill").query((r,n)->new UserSkill(r.getLong("id"),r.getLong("user_id"),r.getLong("skill_id"),r.getInt("level"),r.getString("source"),r.getString("evidence"),nullableLong(r,"source_ref_id"),r.getBoolean("confirmed"))).list(),UserSkill::id);
            Map<Long,Resume> resumes=map(jdbc.sql("SELECT * FROM resume").query((r,n)->new Resume(r.getLong("id"),r.getLong("user_id"),r.getString("file_name"),r.getString("content_type"),r.getString("file_key"),r.getString("raw_text"),readNullable(r.getString("parsed_json"),StructuredResume.class),r.getString("status"),r.getBoolean("is_current"),r.getString("error_message"),instant(r,"created_at"))).list(),Resume::id);
            Map<Long,Job> jobs=map(jdbc.sql("SELECT * FROM job_description").query((r,n)->new Job(r.getLong("id"),r.getLong("user_id"),r.getString("company_name"),r.getString("position_name"),r.getString("raw_content"),read(r.getString("requirements_json"),new TypeReference<List<JobRequirement>>(){}),r.getString("status"),instant(r,"created_at"))).list(),Job::id);
            Map<Long,Conversation> conversations=map(jdbc.sql("SELECT * FROM conversation").query((r,n)->new Conversation(r.getLong("id"),r.getLong("user_id"),r.getString("scene"),r.getString("title"),nullableLong(r,"job_id"),instant(r,"created_at"))).list(),Conversation::id);
            Map<Long,Message> messages=map(jdbc.sql("SELECT * FROM message").query((r,n)->new Message(r.getLong("id"),r.getLong("conversation_id"),r.getString("role"),r.getString("content"),read(r.getString("metadata_json"),new TypeReference<Map<String,Object>>(){}),instant(r,"created_at"))).list(),Message::id);
            Map<Long,KnowledgeChunk> knowledge=map(jdbc.sql("SELECT * FROM knowledge_chunk").query((r,n)->new KnowledgeChunk(r.getLong("id"),r.getString("title"),r.getString("source"),r.getString("topic"),r.getString("section"),r.getString("content"))).list(),KnowledgeChunk::id);
            Map<Long,Interview> interviews=map(jdbc.sql("SELECT * FROM interview").query((r,n)->new Interview(r.getLong("id"),r.getLong("user_id"),r.getLong("job_id"),r.getString("status"),read(r.getString("question_ids_json"),new TypeReference<List<Long>>(){}),(Double)r.getObject("total_score"),readNullable(r.getString("report_json"),InterviewReport.class),instantNullable(r,"started_at"),instantNullable(r,"finished_at"))).list(),Interview::id);
            Map<Long,InterviewQuestion> questions=map(jdbc.sql("SELECT * FROM interview_question").query((r,n)->new InterviewQuestion(r.getLong("id"),r.getLong("interview_id"),r.getInt("sequence_no"),r.getString("question"),r.getString("skill_name"),r.getString("difficulty"),read(r.getString("reference_points_json"),new TypeReference<List<String>>(){}),r.getString("user_answer"),(Double)r.getObject("score"),readNullable(r.getString("evaluation_json"),QuestionEvaluation.class),nullableLong(r,"parent_question_id"))).list(),InterviewQuestion::id);
            committed = new StoreSnapshot(lastId,users,profiles,skills,userSkills,resumes,jobs,conversations,messages,knowledge,interviews,questions);
            return Optional.of(committed);
        }catch(Exception e){throw new IllegalStateException("无法读取关系型业务数据",e);}
    }

    private Optional<StoreSnapshot> legacySnapshot(){
        try{return jdbc.sql("SELECT payload FROM career_state WHERE id=1").query(String.class).optional().map(value->{try{return json.readValue(value,StoreSnapshot.class);}catch(Exception e){throw new IllegalStateException("无法迁移旧版数据",e);}});}catch(org.springframework.jdbc.BadSqlGrammarException tableMissing){return Optional.empty();}
    }

    @Override public synchronized void save(StoreSnapshot next) {
        if (next.equals(committed)) return;
        transactions.executeWithoutResult(status -> {
            StoreSnapshot old = committed == null ? EMPTY : committed;
            removeMissing("interview_question", "id", old.questions(), next.questions());
            removeMissing("interview", "id", old.interviews(), next.interviews());
            removeMissing("knowledge_chunk", "id", old.knowledge(), next.knowledge());
            removeMissing("message", "id", old.messages(), next.messages());
            removeMissing("conversation", "id", old.conversations(), next.conversations());
            removeMissing("job_description", "id", old.jobs(), next.jobs());
            removeMissing("resume", "id", old.resumes(), next.resumes());
            removeMissing("user_skill", "id", old.userSkills(), next.userSkills());
            removeMissing("skill", "id", old.skills(), next.skills());
            removeMissing("career_profile", "user_id", old.profiles(), next.profiles());
            removeMissing("user_account", "id", old.users(), next.users());
            writeChanges("user_account", "id, username, email, password_hash, created_at",
                    old.users(), next.users(), v -> new Object[]{
                        v.id(), v.username(), v.email(), v.passwordHash(), Timestamp.from(v.createdAt())});
            writeChanges("career_profile", "user_id, school, major, grade, target_position, target_city, self_description",
                    old.profiles(), next.profiles(), v -> new Object[]{
                        v.userId(), v.school(), v.major(), v.grade(), v.targetPosition(), v.targetCity(), v.selfDescription()});
            writeChanges("skill", "id, code, name, category, aliases_json",
                    old.skills(), next.skills(), v -> new Object[]{
                        v.id(), v.code(), v.name(), v.category(), write(v.aliases())});
            writeChanges("user_skill", "id, user_id, skill_id, level, source, evidence, source_ref_id, confirmed",
                    old.userSkills(), next.userSkills(), v -> new Object[]{
                        v.id(), v.userId(), v.skillId(), v.level(), v.source(), v.evidence(), v.sourceRefId(), v.confirmed()});
            writeChanges("resume", "id, user_id, file_name, content_type, file_key, raw_text, parsed_json, status, is_current, error_message, created_at",
                    old.resumes(), next.resumes(), v -> new Object[]{
                        v.id(), v.userId(), v.fileName(), v.contentType(), v.fileKey(), v.rawText(), writeNullable(v.parsed()), v.status(), v.current(), v.errorMessage(), Timestamp.from(v.createdAt())});
            writeChanges("job_description", "id, user_id, company_name, position_name, raw_content, requirements_json, status, created_at",
                    old.jobs(), next.jobs(), v -> new Object[]{
                        v.id(), v.userId(), v.companyName(), v.positionName(), v.rawContent(), write(v.requirements()), v.status(), Timestamp.from(v.createdAt())});
            writeChanges("conversation", "id, user_id, scene, title, job_id, created_at",
                    old.conversations(), next.conversations(), v -> new Object[]{
                        v.id(), v.userId(), v.scene(), v.title(), v.jobId(), Timestamp.from(v.createdAt())});
            writeChanges("message", "id, conversation_id, role, content, metadata_json, created_at",
                    old.messages(), next.messages(), v -> new Object[]{
                        v.id(), v.conversationId(), v.role(), v.content(), write(v.metadata()), Timestamp.from(v.createdAt())});
            writeChanges("knowledge_chunk", "id, title, source, topic, section, content",
                    old.knowledge(), next.knowledge(), v -> new Object[]{
                        v.id(), v.title(), v.source(), v.topic(), v.section(), v.content()});
            writeChanges("interview", "id, user_id, job_id, status, question_ids_json, total_score, report_json, started_at, finished_at",
                    old.interviews(), next.interviews(), v -> new Object[]{
                        v.id(), v.userId(), v.jobId(), v.status(), write(v.questionIds()), v.totalScore(), writeNullable(v.report()), timestamp(v.startedAt()), timestamp(v.finishedAt())});
            writeChanges("interview_question", "id, interview_id, sequence_no, question, skill_name, difficulty, reference_points_json, user_answer, score, evaluation_json, parent_question_id",
                    old.questions(), next.questions(), v -> new Object[]{
                        v.id(), v.interviewId(), v.sequenceNo(), v.question(), v.skillName(), v.difficulty(), write(v.referencePoints()), v.userAnswer(), v.score(), writeNullable(v.evaluation()), v.parentQuestionId()});
            if (committed == null) {
                jdbc.sql("INSERT INTO app_sequence(name,last_value) VALUES('global',?)").param(next.lastId()).update();
            } else if (old.lastId() != next.lastId()) {
                jdbc.sql("UPDATE app_sequence SET last_value=? WHERE name='global'").param(next.lastId()).update();
            }
        });
        // Advance only after commit. A failed transaction must retry the same changes.
        committed = next;
    }

    private static final StoreSnapshot EMPTY = new StoreSnapshot(0,
            Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
            Map.of(), Map.of(), Map.of(), Map.of(), Map.of());

    // Table and column names are constants above. All row values are bound parameters.
    private void removeMissing(String table, String key, Map<Long, ?> before, Map<Long, ?> after) {
        for (Long id : before.keySet()) {
            if (!after.containsKey(id)) {
                jdbc.sql("DELETE FROM " + table + " WHERE " + key + "=?").param(id).update();
            }
        }
    }

    private <T> void writeChanges(String table, String columns, Map<Long,T> before, Map<Long,T> after,
                                  java.util.function.Function<T,Object[]> values) {
        if (after.isEmpty()) return;
        String[] names = columns.split(", ");
        String insert = "INSERT INTO " + table + " (" + columns + ") VALUES ("
                + String.join(",", Collections.nCopies(names.length, "?")) + ")";
        String update = "UPDATE " + table + " SET "
                + String.join("=?, ", Arrays.copyOfRange(names, 1, names.length)) + "=? WHERE " + names[0] + "=?";
        after.forEach((id, row) -> {
            T previous = before.get(id);
            if (row.equals(previous)) return;
            Object[] params = values.apply(row);
            if (previous == null) {
                jdbc.sql(insert).params(params).update();
            } else {
                Collections.rotate(Arrays.asList(params), -1);
                if (jdbc.sql(update).params(params).update() != 1) {
                    throw new IllegalStateException("Missing row in " + table + " for id " + id);
                }
            }
        });
    }

    private String write(Object v){try{return json.writeValueAsString(v);}catch(Exception e){throw new IllegalStateException(e);}}
    private String writeNullable(Object v){return v==null?null:write(v);}
    private <T>T read(String v,TypeReference<T> t){try{return json.readValue(v,t);}catch(Exception e){throw new IllegalStateException(e);}}
    private <T>T readNullable(String v,Class<T> t){if(v==null)return null;try{return json.readValue(v,t);}catch(Exception e){throw new IllegalStateException(e);}}
    private static Instant instant(java.sql.ResultSet r,String c)throws java.sql.SQLException{return r.getTimestamp(c).toInstant();}
    private static Instant instantNullable(java.sql.ResultSet r,String c)throws java.sql.SQLException{Timestamp t=r.getTimestamp(c);return t==null?null:t.toInstant();}
    private static Long nullableLong(java.sql.ResultSet r,String c)throws java.sql.SQLException{long v=r.getLong(c);return r.wasNull()?null:v;}
    private static Timestamp timestamp(Instant v){return v==null?null:Timestamp.from(v);}
    private static <T>Map<Long,T> map(List<T> values,java.util.function.ToLongFunction<T> id){Map<Long,T> result=new HashMap<>();values.forEach(v->result.put(id.applyAsLong(v),v));return result;}
}
