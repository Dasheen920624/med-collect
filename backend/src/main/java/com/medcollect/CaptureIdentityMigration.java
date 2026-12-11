package com.medcollect;

import java.io.IOException;
import java.sql.SQLException;

import liquibase.change.custom.CustomTaskChange;
import liquibase.database.Database;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.CustomChangeException;
import liquibase.exception.ValidationErrors;
import liquibase.resource.ResourceAccessor;

/** Indexes existing originals in place. Multiple historical copies keep their independent records. */
public class CaptureIdentityMigration implements CustomTaskChange {
    private String originalDir;
    private int indexed;
    private int unavailable;

    public void setOriginalDir(String originalDir) { this.originalDir = originalDir; }

    @Override
    public void execute(Database database) throws CustomChangeException {
        var files = new OriginalFiles(originalDir);
        var reader = new DocumentReader();
        var connection = ((JdbcConnection) database.getConnection()).getUnderlyingConnection();
        indexed = 0;
        unavailable = 0;
        try (var query = connection.prepareStatement("""
                SELECT m.id,m.format_code,m.source_name,m.source_url,m.fetched_url,m.external_ref,m.sha256,o.original_path
                FROM mc_material m LEFT JOIN mc_original o ON o.material_id=m.id
                """); var update = connection.prepareStatement("""
                UPDATE mc_material SET body_sha256=?, origin_key=?, doi_key=? WHERE id=?
                """)) {
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    String reference = rows.getString("external_ref");
                    if (CaptureIdentity.business(rows.getString("source_name"), reference)) continue;
                    String url = rows.getString("source_url");
                    String hash = null;
                    if ("HTML".equals(rows.getString("format_code"))) {
                        try {
                            var bytes = files.read(rows.getString("original_path"));
                            if (!Support.sha(bytes).equalsIgnoreCase(rows.getString("sha256"))) throw new IOException("Original fingerprint mismatch");
                            var document = reader.html(bytes, DocumentReader.withDefault(rows.getString("fetched_url"), url), "");
                            hash = CaptureIdentity.bodyHash(document, reader.downloadedPageTitle(document, ""));
                            if (hash != null) indexed++;
                        } catch (IOException | IllegalArgumentException unavailableFile) {
                            unavailable++;
                        }
                    }
                    update.setString(1, hash);
                    update.setString(2, CaptureIdentity.originKey(url));
                    update.setString(3, CaptureIdentity.doiKey(reference, url));
                    update.setString(4, rows.getString("id"));
                    update.addBatch();
                }
            }
            update.executeBatch();
            indexCaptureOrigins(connection);
        } catch (SQLException e) {
            throw new CustomChangeException("Could not index existing collection identities", e);
        }
    }

    private void indexCaptureOrigins(java.sql.Connection connection) throws SQLException {
        try (var query = connection.prepareStatement("SELECT id,url FROM mc_run_result WHERE material_id IS NOT NULL AND url IS NOT NULL");
             var update = connection.prepareStatement("UPDATE mc_run_result SET origin_key=? WHERE id=?");
             var rows = query.executeQuery()) {
            int batch = 0;
            while (rows.next()) {
                String key = CaptureIdentity.originKey(rows.getString("url"));
                if (key == null) continue;
                update.setString(1, key);
                update.setString(2, rows.getString("id"));
                update.addBatch();
                if (++batch % 250 == 0) update.executeBatch();
            }
            update.executeBatch();
        }
    }

    @Override public String getConfirmationMessage() {
        return "Indexed " + indexed + " HTML original bodies, unreadable originals: " + unavailable;
    }

    @Override public void setUp() {}
    @Override public void setFileOpener(ResourceAccessor accessor) {}
    @Override public ValidationErrors validate(Database database) {
        var errors = new ValidationErrors();
        if (originalDir == null || originalDir.isBlank() || "${originalDir}".equals(originalDir)) errors.addError("Original storage directory is required");
        return errors;
    }
}
