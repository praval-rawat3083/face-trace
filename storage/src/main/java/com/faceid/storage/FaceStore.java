package com.faceid.storage;

import com.faceid.core.EnrolledTemplate;
import com.faceid.core.TemplateCrypto;
import com.faceid.core.TemplateStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * H2 persistent database store for people and encrypted face templates.
 * Enforces AES-256-GCM encryption of biometric templates at rest.
 */
public class FaceStore implements TemplateStore, AutoCloseable {

    public static final String DEFAULT_DB_PATH = "data/faceid";

    private final Connection connection;
    private final TemplateCrypto crypto;

    public FaceStore() {
        this(DEFAULT_DB_PATH, new TemplateCrypto());
    }

    public FaceStore(TemplateCrypto crypto) {
        this(DEFAULT_DB_PATH, crypto);
    }

    public FaceStore(String dbPath, TemplateCrypto crypto) {
        this.crypto = crypto;
        try {
            Path path = Paths.get(dbPath).toAbsolutePath().normalize();
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }

            String url = "jdbc:h2:file:" + path.toString().replace('\\', '/') + ";AUTO_SERVER=TRUE;DB_CLOSE_DELAY=-1";
            this.connection = DriverManager.getConnection(url, "sa", "");
            initSchema();
        } catch (SQLException | IOException e) {
            throw new RuntimeException("Failed to initialize FaceStore H2 database at " + dbPath + ": " + e.getMessage(), e);
        }
    }

    private void initSchema() throws SQLException {
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS people (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    name VARCHAR(255) NOT NULL UNIQUE
                );
            """);

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS templates (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    person_id BIGINT NOT NULL,
                    encrypted_embedding VARBINARY(4096) NOT NULL,
                    created_at TIMESTAMP NOT NULL,
                    FOREIGN KEY (person_id) REFERENCES people(id) ON DELETE CASCADE
                );
            """);
        }
    }

    /**
     * Enrolls a template for the specified person name, encrypting the embedding before persisting.
     */
    @Override
    public synchronized void enroll(String personName, float[] embedding) {
        if (personName == null || personName.trim().isEmpty()) {
            throw new IllegalArgumentException("Person name cannot be null or empty.");
        }
        if (embedding == null) {
            throw new IllegalArgumentException("Embedding vector cannot be null.");
        }

        long personId = getOrCreatePersonId(personName.trim());
        byte[] encryptedEmbedding = crypto.encrypt(embedding);

        String insertSql = "INSERT INTO templates (person_id, encrypted_embedding, created_at) VALUES (?, ?, ?);";
        try (PreparedStatement stmt = connection.prepareStatement(insertSql)) {
            stmt.setLong(1, personId);
            stmt.setBytes(2, encryptedEmbedding);
            stmt.setTimestamp(3, Timestamp.from(Instant.now()));
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Failed to enroll template for " + personName + ": " + e.getMessage(), e);
        }
    }

    private long getOrCreatePersonId(String personName) {
        String selectSql = "SELECT id FROM people WHERE name = ?;";
        try (PreparedStatement stmt = connection.prepareStatement(selectSql)) {
            stmt.setString(1, personName);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong("id");
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to query person " + personName + ": " + e.getMessage(), e);
        }

        String insertSql = "INSERT INTO people (name) VALUES (?);";
        try (PreparedStatement stmt = connection.prepareStatement(insertSql, Statement.RETURN_GENERATED_KEYS)) {
            stmt.setString(1, personName);
            stmt.executeUpdate();
            try (ResultSet rs = stmt.getGeneratedKeys()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to insert person " + personName + ": " + e.getMessage(), e);
        }

        throw new IllegalStateException("Failed to retrieve generated ID for person " + personName);
    }

    /**
     * Lists all enrolled people.
     */
    public synchronized List<Person> listPeople() {
        List<Person> people = new ArrayList<>();
        String sql = "SELECT id, name FROM people ORDER BY name ASC;";
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                people.add(new Person(rs.getLong("id"), rs.getString("name")));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to list people: " + e.getMessage(), e);
        }
        return people;
    }

    /**
     * Loads all templates from the database, decrypting them into memory.
     */
    @Override
    public synchronized List<EnrolledTemplate> loadAllTemplates() {
        List<EnrolledTemplate> templates = new ArrayList<>();
        String sql = """
            SELECT t.id, p.name, t.encrypted_embedding
            FROM templates t
            JOIN people p ON t.person_id = p.id
            ORDER BY t.id ASC;
        """;
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                long templateId = rs.getLong("id");
                String name = rs.getString("name");
                byte[] encrypted = rs.getBytes("encrypted_embedding");
                float[] embedding = crypto.decrypt(encrypted);
                templates.add(new EnrolledTemplate(templateId, name, embedding));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to load templates: " + e.getMessage(), e);
        }
        return templates;
    }

    /**
     * Finds a person by database ID.
     */
    public synchronized Optional<Person> findPersonById(long personId) {
        String sql = "SELECT id, name FROM people WHERE id = ?;";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setLong(1, personId);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new Person(rs.getLong("id"), rs.getString("name")));
                }
            }
            return Optional.empty();
        } catch (SQLException e) {
            throw new RuntimeException("Failed to look up person with ID " + personId + ": " + e.getMessage(), e);
        }
    }

    /**
     * Renames an existing person by ID.
     *
     * @throws IllegalArgumentException if newName is null or blank
     * @throws IllegalStateException    if another person already uses newName
     */
    public synchronized boolean renamePerson(long personId, String newName) {
        if (newName == null || newName.trim().isEmpty()) {
            throw new IllegalArgumentException("Person name cannot be null or empty.");
        }
        String trimmed = newName.trim();

        String conflictSql = "SELECT id FROM people WHERE name = ? AND id <> ?;";
        try (PreparedStatement stmt = connection.prepareStatement(conflictSql)) {
            stmt.setString(1, trimmed);
            stmt.setLong(2, personId);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    throw new IllegalStateException("A person named '" + trimmed + "' already exists.");
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to validate rename for person ID " + personId + ": " + e.getMessage(), e);
        }

        String updateSql = "UPDATE people SET name = ? WHERE id = ?;";
        try (PreparedStatement stmt = connection.prepareStatement(updateSql)) {
            stmt.setString(1, trimmed);
            stmt.setLong(2, personId);
            int rows = stmt.executeUpdate();
            return rows > 0;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to rename person ID " + personId + ": " + e.getMessage(), e);
        }
    }

    /**
     * Returns a map of person ID to enrolled template count.
     */
    public synchronized Map<Long, Integer> getTemplateCountsByPerson() {
        Map<Long, Integer> counts = new HashMap<>();
        String sql = "SELECT person_id, COUNT(*) AS cnt FROM templates GROUP BY person_id;";
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                counts.put(rs.getLong("person_id"), rs.getInt("cnt"));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to count templates per person: " + e.getMessage(), e);
        }
        return counts;
    }

    /**
     * Returns the highest template ID currently stored for the given person, or 0 if none.
     */
    public synchronized long getMaxTemplateId(long personId) {
        String sql = "SELECT COALESCE(MAX(id), 0) FROM templates WHERE person_id = ?;";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setLong(1, personId);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getLong(1);
                }
            }
            return 0L;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to query max template ID for person " + personId + ": " + e.getMessage(), e);
        }
    }

    /**
     * Deletes templates for a person up to and including maxTemplateId.
     */
    public synchronized int deleteTemplatesUpTo(long personId, long maxTemplateId) {
        String sql = "DELETE FROM templates WHERE person_id = ? AND id <= ?;";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setLong(1, personId);
            stmt.setLong(2, maxTemplateId);
            return stmt.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Failed to clean up old templates for person " + personId + ": " + e.getMessage(), e);
        }
    }

    /**
     * Deletes a person and cascades deletion of all their enrolled templates.
     */
    public synchronized boolean deletePerson(String personName) {
        String sql = "DELETE FROM people WHERE name = ?;";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, personName);
            int rows = stmt.executeUpdate();
            return rows > 0;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to delete person " + personName + ": " + e.getMessage(), e);
        }
    }

    /**
     * Deletes a person by their database ID and cascades deletion of all their enrolled templates.
     */
    public synchronized boolean deletePerson(long personId) {
        String sql = "DELETE FROM people WHERE id = ?;";
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setLong(1, personId);
            int rows = stmt.executeUpdate();
            return rows > 0;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to delete person with ID " + personId + ": " + e.getMessage(), e);
        }
    }

    public synchronized int getPeopleCount() {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM people;")) {
            if (rs.next()) {
                return rs.getInt(1);
            }
            return 0;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to get people count: " + e.getMessage(), e);
        }
    }

    public synchronized int getTemplatesCount() {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM templates;")) {
            if (rs.next()) {
                return rs.getInt(1);
            }
            return 0;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to get templates count: " + e.getMessage(), e);
        }
    }

    public record RawTemplateRecord(
            long id,
            long personId,
            String personName,
            byte[] encryptedBytes,
            Timestamp createdAt
    ) {}

    /**
     * Returns raw template records directly from database for inspection/verification.
     */
    public synchronized List<RawTemplateRecord> getRawTemplates() {
        List<RawTemplateRecord> records = new ArrayList<>();
        String sql = """
            SELECT t.id, t.person_id, p.name, t.encrypted_embedding, t.created_at
            FROM templates t
            JOIN people p ON t.person_id = p.id
            ORDER BY t.id ASC;
        """;
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                records.add(new RawTemplateRecord(
                        rs.getLong("id"),
                        rs.getLong("person_id"),
                        rs.getString("name"),
                        rs.getBytes("encrypted_embedding"),
                        rs.getTimestamp("created_at")
                ));
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to get raw templates: " + e.getMessage(), e);
        }
        return records;
    }

    @Override
    public synchronized void close() {
        try {
            if (connection != null && !connection.isClosed()) {
                connection.close();
            }
        } catch (SQLException ignored) {
        }
    }
}
