package com.faceid.storage;

import com.faceid.core.EnrolledTemplate;
import com.faceid.core.TemplateCrypto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

public class FaceStoreTest {

    @TempDir
    Path tempDir;

    private FaceStore store;
    private TemplateCrypto crypto;

    @BeforeEach
    void setUp() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        crypto = new TemplateCrypto(key);
        Path dbPath = tempDir.resolve("test_faceid");
        store = new FaceStore(dbPath.toString(), crypto);
    }

    @AfterEach
    void tearDown() {
        if (store != null) {
            store.close();
        }
    }

    private float[] randomEmbedding() {
        float[] emb = new float[512];
        SecureRandom rng = new SecureRandom();
        for (int i = 0; i < 512; i++) {
            emb[i] = rng.nextFloat();
        }
        return emb;
    }

    @Test
    void testEnrollAndLoadTemplates() {
        float[] emb1 = randomEmbedding();
        float[] emb2 = randomEmbedding();

        store.enroll("Alice", emb1);
        store.enroll("Alice", emb2);
        store.enroll("Bob", randomEmbedding());

        assertEquals(2, store.getPeopleCount());
        assertEquals(3, store.getTemplatesCount());

        List<Person> people = store.listPeople();
        assertEquals(2, people.size());
        assertEquals("Alice", people.get(0).name());
        assertEquals("Bob", people.get(1).name());

        List<EnrolledTemplate> templates = store.loadAllTemplates();
        assertEquals(3, templates.size());

        // Verify decrypted values match original
        assertEquals("Alice", templates.get(0).personName());
        assertArrayEquals(emb1, templates.get(0).embedding(), 1e-6f);

        assertEquals("Alice", templates.get(1).personName());
        assertArrayEquals(emb2, templates.get(1).embedding(), 1e-6f);
    }

    @Test
    void testDeletePersonCascadesToTemplates() {
        store.enroll("Charlie", randomEmbedding());
        store.enroll("Charlie", randomEmbedding());
        store.enroll("David", randomEmbedding());

        assertEquals(2, store.getPeopleCount());
        assertEquals(3, store.getTemplatesCount());

        boolean deleted = store.deletePerson("Charlie");
        assertTrue(deleted);

        assertEquals(1, store.getPeopleCount());
        assertEquals(1, store.getTemplatesCount());

        List<EnrolledTemplate> templates = store.loadAllTemplates();
        assertEquals(1, templates.size());
        assertEquals("David", templates.get(0).personName());
    }

    @Test
    void testDatabaseBytesAreCiphertext() {
        float[] emb = randomEmbedding();
        store.enroll("Eve", emb);

        List<FaceStore.RawTemplateRecord> rawTemplates = store.getRawTemplates();
        assertEquals(1, rawTemplates.size());

        FaceStore.RawTemplateRecord record = rawTemplates.get(0);
        byte[] encryptedBytes = record.encryptedBytes();

        // 12 bytes nonce + 2048 bytes ciphertext + 16 bytes auth tag = 2076 bytes
        assertEquals(2076, encryptedBytes.length);

        // Plaintext embedding would contain exact float bytes; verify that raw bytes cannot be decrypted without key
        TemplateCrypto wrongCrypto = new TemplateCrypto(new byte[32]);
        assertThrows(RuntimeException.class, () -> wrongCrypto.decrypt(encryptedBytes));
    }

    @Test
    void testRenamePersonAndReplaceTemplatesSubset() {
        float[] oldEmb = randomEmbedding();
        float[] newEmb = randomEmbedding();

        store.enroll("Alice", oldEmb);
        store.enroll("Bob", randomEmbedding());

        List<Person> people = store.listPeople();
        long aliceId = people.stream().filter(p -> p.name().equals("Alice")).findFirst().orElseThrow().id();

        assertTrue(store.renamePerson(aliceId, "Alice Updated"));
        Optional<Person> renamed = store.findPersonById(aliceId);
        assertTrue(renamed.isPresent());
        assertEquals("Alice Updated", renamed.get().name());

        assertThrows(IllegalStateException.class, () -> store.renamePerson(aliceId, "Bob"));
        assertThrows(IllegalArgumentException.class, () -> store.renamePerson(aliceId, "   "));

        long cutoff = store.getMaxTemplateId(aliceId);
        store.enroll("Alice Updated", newEmb);
        int removed = store.deleteTemplatesUpTo(aliceId, cutoff);
        assertEquals(1, removed);

        Map<Long, Integer> counts = store.getTemplateCountsByPerson();
        assertEquals(1, counts.get(aliceId));

        List<EnrolledTemplate> loaded = store.loadAllTemplates();
        EnrolledTemplate updated = loaded.stream()
                .filter(t -> t.personName().equals("Alice Updated"))
                .findFirst()
                .orElseThrow();
        assertArrayEquals(newEmb, updated.embedding(), 1e-6f);
    }
}
