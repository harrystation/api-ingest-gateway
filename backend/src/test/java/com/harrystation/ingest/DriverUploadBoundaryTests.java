package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.harrystation.ingest.auth.*;
import com.harrystation.ingest.config.*;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.jar.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class DriverUploadBoundaryTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired SystemConfigService config;
    @Autowired JdbcTemplate jdbc;

    AuthTestSupport.Session actor(String role) throws Exception {
        String name = "upload-" + UUID.randomUUID().toString().substring(0, 10);
        users.insert(name, encoder.encode("UploadBoundary-2026!"), role, true, false);
        return AuthTestSupport.login(mvc, json, name, "UploadBoundary-2026!");
    }

    void rejected(MockMultipartFile file, String driverClass, int expected, String role) throws Exception {
        long drivers = jdbc.queryForObject("SELECT COUNT(*) FROM jdbc_driver", Long.class);
        long files = jdbc.queryForObject("SELECT COUNT(*) FROM plugin_file", Long.class);
        var request = multipart("/api/admin/jdbc-drivers/upload").file(file)
            .param("code", "test-" + UUID.randomUUID().toString().substring(0, 10))
            .param("name", "boundary test").param("driverClass", driverClass);
        if (role != null) request.header("Authorization", actor(role).bearer());
        mvc.perform(request).andExpect(status().is(expected));
        assertEquals(drivers, jdbc.queryForObject("SELECT COUNT(*) FROM jdbc_driver", Long.class));
        assertEquals(files, jdbc.queryForObject("SELECT COUNT(*) FROM plugin_file", Long.class));
    }

    byte[] jar(String entry, byte[] bytes) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var jar = new JarOutputStream(output)) {
            jar.putNextEntry(new JarEntry(entry));
            jar.write(bytes);
            jar.closeEntry();
        }
        return output.toByteArray();
    }

    MockMultipartFile file(String name, byte[] bytes) {
        return new MockMultipartFile("file", name, "application/java-archive", bytes);
    }

    @Test void uploadRequiresLogin() throws Exception {
        rejected(file("driver.jar", new byte[]{1}), "org.h2.Driver", 401, null);
    }
    @Test void ordinaryUserCannotUploadExecutableDriver() throws Exception {
        rejected(file("driver.jar", new byte[]{1}), "org.h2.Driver", 403, "USER");
    }
    @Test void emptyUploadIsRejected() throws Exception {
        rejected(file("driver.jar", new byte[0]), "org.h2.Driver", 400, "ADMIN");
    }
    @Test void wrongExtensionIsRejected() throws Exception {
        rejected(file("driver.txt", new byte[]{1}), "org.h2.Driver", 400, "ADMIN");
    }
    @Test void malformedZipIsRejected() throws Exception {
        rejected(file("driver.jar", new byte[]{1, 2, 3}), "org.h2.Driver", 400, "ADMIN");
    }
    @Test void declaredDriverMustExistAndImplementJdbcDriver() throws Exception {
        rejected(file("driver.jar", jar("README.txt", new byte[]{1})), "org.h2.Driver", 400, "ADMIN");
        rejected(file("driver.jar", jar("invalid/Driver.class", new byte[]{1, 2, 3})), "invalid.Driver", 422, "ADMIN");
        rejected(file("driver.jar", jar("java/lang/String.class", new byte[]{1})), "java.lang.String", 422, "ADMIN");
    }
    @Test void actualBytesAreBoundedEvenWhenMultipartSizeUnderreports() throws Exception {
        String key = ConfigKeys.DRIVER_UPLOAD_MAX_SIZE_MB;
        String original = config.getString(key, "50");
        try {
            config.updateValues(Map.of(key, "1"), "upload-fixture");
            var file = new MockMultipartFile("file", "driver.jar", "application/java-archive", new byte[1024 * 1024 + 1]) {
                @Override public long getSize() { return 1; }
            };
            rejected(file, "org.h2.Driver", 413, "ADMIN");
        } finally {
            config.updateValues(Map.of(key, original), "upload-fixture-restore");
        }
    }
}
