package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.harrystation.ingest.auth.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.*;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc(print=MockMvcPrint.NONE)
class AccountBoundaryTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired com.harrystation.ingest.config.SystemConfigService config;
    AuthTestSupport.Session admin() throws Exception {
        String name="boundary-"+UUID.randomUUID().toString().substring(0,10);
        users.insert(name,encoder.encode("BoundaryGood-2026!"),"ADMIN",true,false);
        return AuthTestSupport.login(mvc,json,name,"BoundaryGood-2026!");
    }
    @Test void oversizedAsciiPasswordIsRejectedAsValidationNotServerFailure() throws Exception {
        var actor=admin();
        mvc.perform(post("/api/admin/users").header("Authorization",actor.bearer())
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of(
                "username","long-"+UUID.randomUUID().toString().substring(0,10),"password","x".repeat(73),"role","USER"))))
            .andExpect(status().isBadRequest());
    }
    @Test void passwordByteLimitAlsoAppliesToMultibytePasswordAndReset() throws Exception {
        var actor=admin();
        mvc.perform(post("/api/admin/users").header("Authorization",actor.bearer())
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of(
                "username","unicode-"+UUID.randomUUID().toString().substring(0,10),"password","中".repeat(25),"role","USER"))))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/users/"+actor.user().path("id").asText()+"/reset-password")
            .header("Authorization",actor.bearer()).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("newPassword","x".repeat(73)))))
            .andExpect(status().isBadRequest());
    }
    @Test void validByteBoundaryCanCreateAndLoginAndInvalidRoleCannot() throws Exception {
        var actor=admin();String name="exact-"+UUID.randomUUID().toString().substring(0,10);
        mvc.perform(post("/api/admin/users").header("Authorization",actor.bearer())
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of(
                "username",name,"password","x".repeat(72),"role","USER"))))
            .andExpect(status().isOk());
        assertEquals(name,AuthTestSupport.login(mvc,json,name,"x".repeat(72)).user().path("username").asText());
        mvc.perform(post("/api/admin/users").header("Authorization",actor.bearer())
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of(
                "username","role-"+UUID.randomUUID().toString().substring(0,10),"password","GoodPassword-2026!","role","SUPERADMIN"))))
            .andExpect(status().isBadRequest());
    }
    @Test void oversizedLoginAndOldPasswordDoNotBecomeServerErrors() throws Exception {
        var actor=admin();
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("username",actor.user().path("username").asText(),"password","x".repeat(73)))))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/change-password").header("Authorization",actor.bearer())
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of(
                "oldPassword","x".repeat(73),"newPassword","ValidNewPassword-2026!"))))
            .andExpect(status().isBadRequest());
    }
    @Test void registrationEnforcesSamePasswordByteBoundary() throws Exception {
        String key=com.harrystation.ingest.config.ConfigKeys.AUTH_REGISTRATION_ENABLED;
        String original=config.getString(key,"false");
        try {
            config.updateValues(Map.of(key,"true"),"boundary-fixture");
            mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("username","reg-"+UUID.randomUUID().toString().substring(0,10),"password","中".repeat(25)))))
                .andExpect(status().isBadRequest());
        } finally {config.updateValues(Map.of(key,original),"boundary-restore");}
    }
}
