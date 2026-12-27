package com.jankinwu.flynarwhal.web.controller;

import com.jankinwu.flynarwhal.core.dto.response.Result;
import com.jankinwu.flynarwhal.web.service.SeasonPreviewPolicyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Season-specific preview policy; the choice is shared across users. */
@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/analysis/season/preview-policy")
public class SeasonPreviewPolicyController {
    private final SeasonPreviewPolicyService service;

    @GetMapping
    public Result<Policy> get(@RequestParam String seasonGuid) {
        try {
            return Result.success(new Policy(service.shouldDerive(seasonGuid)));
        } catch (IllegalArgumentException e) {
            return Result.error(e.getMessage());
        } catch (Exception e) {
            log.error("Error reading season preview policy", e);
            return Result.error("Error: " + e.getMessage());
        }
    }

    @PutMapping
    public Result<Policy> put(@RequestParam String seasonGuid, @RequestBody Policy request) {
        try {
            if (request == null || request.derivePreviewFromCredits() == null) {
                throw new IllegalArgumentException("derivePreviewFromCredits is required");
            }
            service.saveChoice(seasonGuid, request.derivePreviewFromCredits());
            return Result.success(request);
        } catch (IllegalArgumentException e) {
            return Result.error(e.getMessage());
        } catch (Exception e) {
            log.error("Error saving season preview policy", e);
            return Result.error("Error: " + e.getMessage());
        }
    }

    /** Explicit per-season choice. Null is rejected on writes. */
    public record Policy(Boolean derivePreviewFromCredits) { }
}
