package com.jankinwu.flynarwhal.web.controller;

import com.jankinwu.flynarwhal.web.security.WriteConfigEndpoints;
import com.jankinwu.flynarwhal.web.service.SeasonPreviewPolicyService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SeasonPreviewPolicyControllerTest {
    private static final String PATH = "/api/analysis/season/preview-policy";

    @Test
    void getAndPutUseExplicitChoiceAndRejectMissingValue() throws Exception {
        SeasonPreviewPolicyService service = mock(SeasonPreviewPolicyService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new SeasonPreviewPolicyController(service)).build();
        mvc.perform(get(PATH).param("seasonGuid", "a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.derivePreviewFromCredits").value(false));
        mvc.perform(put(PATH).param("seasonGuid", "a").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"derivePreviewFromCredits\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.derivePreviewFromCredits").value(true));
        verify(service).shouldDerive("a");
        verify(service).saveChoice("a", true);
        mvc.perform(put(PATH).param("seasonGuid", "a").contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.msg").value("derivePreviewFromCredits is required"));
        verifyNoMoreInteractions(service);
    }

    @Test
    void putIsProtectedByExistingReadOnlyScopeGate() {
        assertTrue(WriteConfigEndpoints.isWriteConfig("PUT", PATH));
        assertFalse(WriteConfigEndpoints.isWriteConfig("GET", PATH));
    }
}
