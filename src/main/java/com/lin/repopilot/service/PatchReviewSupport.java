package com.lin.repopilot.service;

import com.lin.repopilot.mapper.PatchSuggestionMapper;
import com.lin.repopilot.mapper.PatchValidationMapper;
import com.lin.repopilot.mapper.TicketInvestigationMapper;
import com.lin.repopilot.model.dto.PatchDeliveryView;
import com.lin.repopilot.model.dto.PatchReviewView;
import com.lin.repopilot.model.entity.PatchSuggestion;
import com.lin.repopilot.model.entity.PatchValidation;
import com.lin.repopilot.model.entity.TicketInvestigation;
import com.lin.repopilot.model.entity.TicketPatchDelivery;
import com.lin.repopilot.model.entity.TicketPatchReview;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.stereotype.Component;

/**
 * Shared server-side resolution for G2/G3. The review/delivery endpoints never accept patch or
 * validation ids from the client: they always resolve the latest linked investigation task, the
 * latest patch version of that task and the latest sandbox validation of that patch, then hash
 * the exact stored diff text. This keeps approval and delivery bound to one immutable artifact.
 */
@Component
public class PatchReviewSupport {

    private final TicketInvestigationMapper investigationMapper;
    private final PatchSuggestionMapper patchMapper;
    private final PatchValidationMapper validationMapper;

    public PatchReviewSupport(TicketInvestigationMapper investigationMapper, PatchSuggestionMapper patchMapper,
                              PatchValidationMapper validationMapper) {
        this.investigationMapper = investigationMapper;
        this.patchMapper = patchMapper;
        this.validationMapper = validationMapper;
    }

    public ResolvedCandidate resolve(Long ticketId) {
        TicketInvestigation latest = investigationMapper.findLatestByTicketId(ticketId);
        Long taskId = latest == null ? null : latest.getInvestigationTaskId();
        if (taskId == null) {
            return new ResolvedCandidate(null, null, null, null);
        }
        PatchSuggestion patch = patchMapper.findLatestByTaskId(taskId);
        if (patch == null) {
            return new ResolvedCandidate(taskId, null, null, null);
        }
        PatchValidation validation = validationMapper.findLatestByPatchId(patch.getId());
        String diff = patch.getDiffText();
        String hash = diff == null || diff.isBlank() ? null : sha256Hex(diff);
        return new ResolvedCandidate(taskId, patch, validation, hash);
    }

    public static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public static String deliveryFilename(Long ticketId, int patchVersion) {
        return "repopilot-ticket-" + ticketId + "-patch-v" + patchVersion + ".patch";
    }

    public static PatchReviewView toReviewView(TicketPatchReview r) {
        return new PatchReviewView(r.getId(), r.getTicketId(), r.getInvestigationTaskId(), r.getPatchSuggestionId(),
                r.getPatchVersion() == null ? 0 : r.getPatchVersion(), r.getPatchValidationId(), r.getDiffHash(),
                r.getDecision(), r.getReviewer(), r.getReason(), r.getCreatedAt());
    }

    public static PatchDeliveryView toDeliveryView(TicketPatchDelivery d) {
        return new PatchDeliveryView(d.getId(), d.getTicketId(), d.getReviewId(), d.getPatchSuggestionId(),
                d.getPatchVersion() == null ? 0 : d.getPatchVersion(), d.getPatchValidationId(), d.getDiffHash(),
                d.getFilename(), d.getDiffBytes() == null ? 0L : d.getDiffBytes(), d.getDeliveredBy(),
                d.getDeliveredAt());
    }

    public static boolean sameTuple(TicketPatchReview review, ResolvedCandidate candidate) {
        if (review == null || candidate == null || candidate.patch() == null || candidate.validation() == null
                || candidate.diffHash() == null) {
            return false;
        }
        PatchSuggestion patch = candidate.patch();
        PatchValidation validation = candidate.validation();
        return review.getPatchSuggestionId() != null
                && review.getPatchSuggestionId().equals(patch.getId())
                && review.getPatchVersion() != null
                && review.getPatchVersion().equals(patch.getVersion())
                && review.getPatchValidationId() != null
                && review.getPatchValidationId().equals(validation.getId())
                && candidate.diffHash().equals(review.getDiffHash());
    }

    public record ResolvedCandidate(Long investigationTaskId, PatchSuggestion patch, PatchValidation validation,
                                    String diffHash) {
    }
}
