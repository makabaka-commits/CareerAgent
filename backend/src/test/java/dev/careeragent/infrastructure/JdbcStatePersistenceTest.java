package dev.careeragent.infrastructure;

import dev.careeragent.domain.Models.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class JdbcStatePersistenceTest {
    private final DriverManagerDataSource ds = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
    private final JdbcClient jdbc = JdbcClient.create(ds);
    private InMemoryStore store;

    private InMemoryStore restart() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("persistence", new JdbcStatePersistence(jdbc, new ObjectMapper(),
                new TransactionTemplate(new DataSourceTransactionManager(ds))));
        var result = new InMemoryStore(beans.getBeanProvider(StatePersistence.class));
        result.initialize();
        return result;
    }

    @BeforeEach void setup() {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V001__business_schema.sql")).execute(ds);
        store = restart();
        store.users.put(1L, new User(1,"alice","a@example.org","hash",Instant.EPOCH));
        store.jobs.put(2L, new Job(2,1,"company","dev","java",List.of(),"READY",Instant.EPOCH));
        store.conversations.put(3L, new Conversation(3,1,"JOB","title",2L,Instant.EPOCH));
        store.messages.put(4L, new Message(4,3,"user","hello",Map.of(),Instant.EPOCH));
        store.interviews.put(5L, new Interview(5,1,2,"OPEN",List.of(),null,null,null,null));
        store.flush();
    }

    @Test void updatesOneOfThousandMessagesWithoutRewritingOthers() {
        for (long i=1;i<1000;i++) {
            long id=store.nextId();
            store.messages.put(id,new Message(id,3,"user","history",Map.of(),Instant.EPOCH));
        }
        store.flush();
        jdbc.sql("UPDATE user_account SET role='ADMIN' WHERE id=1").update();
        jdbc.sql("UPDATE message SET content='untouched' WHERE id<>4").update();
        store.flush();
        store.messages.put(4L,new Message(4,3,"user","edited",Map.of(),Instant.EPOCH));
        store.flush();
        assertEquals(999, jdbc.sql("SELECT COUNT(*) FROM message WHERE content='untouched'").query(Integer.class).single());
        assertEquals("ADMIN",jdbc.sql("SELECT role FROM user_account WHERE id=1").query(String.class).single());
        assertEquals("edited",restart().messages.get(4L).content());
    }

    @Test void failedWriteRollsBackDeletionAndRetries() {
        store.messages.remove(4L);
        store.users.put(6L,new User(6,"alice","b@example.org","hash",Instant.EPOCH));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,store::flush);
        assertTrue(restart().messages.containsKey(4L));
        store.users.put(6L,new User(6,"bob","b@example.org","hash",Instant.EPOCH));
        store.flush();
        var saved=restart();
        assertTrue(saved.messages.isEmpty());
        assertEquals(2,saved.users.size());
    }

    @Test void jobDeletionRetainsConversationAndRemovesInterview() {
        store.jobs.remove(2L);
        store.flush();
        var saved=restart();
        assertNull(saved.conversations.get(3L).jobId());
        assertTrue(saved.interviews.isEmpty());
        assertEquals(1,saved.messages.size());
    }
}
