package com.plant.eam.file.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.file.api.FilePayload;
import com.plant.eam.iam.api.CurrentUserApi;
import java.io.*;
import java.time.Clock;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class SignatureFileAdapterTest {
    @Test
    void validatesCompressedInkAndRejectsInvalidStructure() throws Exception {
        var file = mock(FileService.class);
        var jdbc = mock(JdbcTemplate.class);
        var adapter =
                new SignatureFileAdapter(
                        file,
                        jdbc,
                        mock(CurrentUserApi.class),
                        mock(DataScopeChecker.class),
                        Clock.systemUTC(),
                        new ObjectMapper());
        UUID id = UUID.randomUUID();
        when(jdbc.queryForObject(
                        "select max_size_mb from sys.file_category_rule where category = 'SIGNATURE_DATA'",
                        Integer.class))
                .thenReturn(1);
        byte[] valid =
                gzip(
                        "{\"strokes\":[[{\"x\":1,\"y\":2,\"t\":0,\"pressure\":0.5},{\"x\":2,\"y\":3,\"t\":1}]]}");
        when(file.content(id, false))
                .thenReturn(new FilePayload(valid, "application/gzip", "test.gz"));
        assertThat(adapter.inkHash(id)).hasSize(64);
        for (String bad :
                new String[] {
                    "{}",
                    "{invalid-json",
                    "{\"strokes\":[]}",
                    "{\"strokes\":[[{\"x\":1,\"y\":2,\"t\":-1}]]}",
                    "{\"strokes\":[[{\"x\":1,\"y\":2,\"t\":2},{\"x\":1,\"y\":2,\"t\":1}]]}"
                }) {
            when(file.content(id, false))
                    .thenReturn(new FilePayload(gzip(bad), "application/gzip", "test.gz"));
            assertThatThrownBy(() -> adapter.inkHash(id)).hasMessageContaining("不存在");
        }
        when(file.content(id, false))
                .thenReturn(
                        new FilePayload(
                                gzip(" ".repeat(1024 * 1024 + 1)), "application/gzip", "test.gz"));
        assertThatThrownBy(() -> adapter.inkHash(id)).hasMessageContaining("不存在");
    }

    private byte[] gzip(String content) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(output)) {
            gzip.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return output.toByteArray();
    }
}
