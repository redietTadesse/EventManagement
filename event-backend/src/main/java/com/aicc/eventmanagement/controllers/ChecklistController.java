package com.aicc.eventmanagement.controllers;

import com.aicc.eventmanagement.entities.Checklist;
import com.aicc.eventmanagement.payload.ChecklistResponse;
import com.aicc.eventmanagement.payload.CreateChecklistRequest;
import com.aicc.eventmanagement.payload.UpdateChecklistRequest;
import com.aicc.eventmanagement.services.ChecklistService;
import com.aicc.eventmanagement.services.RecordAccessService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Manages event checklists. Coordinators and admins change tasks, vendors can complete permitted tasks, and
 * clients and vendors can only read checklists for events they can access.
 */
@RestController
@RequestMapping("/api/v1/checklists")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Checklist Management", description = "Endpoints for managing event checklists")
public class ChecklistController {

    private final ChecklistService checklistService;
    private final RecordAccessService recordAccessService;

    @Transactional
    @PostMapping
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Create a checklist item", description = "Creates a new checklist item for an event")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "201", description = "Checklist item created successfully",
                    content = @Content(schema = @Schema(implementation = ChecklistResponse.class))),
            @ApiResponse(responseCode = "400", description = "Invalid input"),
            @ApiResponse(responseCode = "401", description = "Unauthorized"),
            @ApiResponse(responseCode = "403", description = "Forbidden")
    })
    public ResponseEntity<ChecklistResponse> createChecklist(@Valid @RequestBody CreateChecklistRequest request,
            @AuthenticationPrincipal UserDetails principal) {
        recordAccessService.requireEventWriteOwnership(request.getEventId(), principal.getUsername());
        log.info("Creating checklist item for event: {}", request.getEventId());
        Checklist created = checklistService.createChecklist(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ChecklistResponse.from(created));
    }

    @GetMapping("/event/{eventId}")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN', 'CLIENT', 'VENDOR')")
    @Operation(summary = "Get checklist items by event ID")
    public ResponseEntity<List<ChecklistResponse>> getChecklistByEvent(
            @PathVariable Long eventId,
            @AuthenticationPrincipal UserDetails principal) {
        recordAccessService.requireEventAccess(eventId, principal.getUsername());
        log.info("Fetching checklist for event: {}", eventId);
        List<Checklist> checklists = checklistService.getChecklistByEvent(eventId);
        List<ChecklistResponse> responses = checklists.stream()
                .map(ChecklistResponse::from)
                .collect(Collectors.toList());
        return ResponseEntity.ok(responses);
    }

    /** Adds only missing template tasks, preserving any checklist items and progress already recorded. */
    @Transactional
    @PostMapping("/event/{eventId}/generate")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Add missing template tasks without changing existing checklist work")
    public ResponseEntity<List<ChecklistResponse>> generateMissingTemplateTasks(@PathVariable Long eventId,
            @AuthenticationPrincipal UserDetails principal) {
        recordAccessService.requireEventWriteOwnership(eventId, principal.getUsername());
        return ResponseEntity.ok(checklistService.generateMissingTemplateTasks(eventId).stream()
                .map(ChecklistResponse::from)
                .toList());
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN', 'CLIENT', 'VENDOR')")
    @Operation(summary = "Get checklist item by ID")
    public ResponseEntity<ChecklistResponse> getChecklistById(
            @Parameter(description = "Checklist ID", example = "1") @PathVariable Long id,
            @AuthenticationPrincipal UserDetails principal) {
        recordAccessService.requireChecklistAccess(id, principal.getUsername(), false);
        log.info("Fetching checklist item with id: {}", id);
        Checklist checklist = checklistService.getChecklistById(id);
        return ResponseEntity.ok(ChecklistResponse.from(checklist));
    }

    @Transactional
    @PatchMapping("/{id}/complete")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN', 'VENDOR')")
    @Operation(summary = "Mark checklist item as complete")
    public ResponseEntity<ChecklistResponse> markAsComplete(
            @PathVariable Long id,
            @AuthenticationPrincipal UserDetails principal) {
        recordAccessService.requireChecklistAccess(id, principal.getUsername(), true);
        recordAccessService.requireChecklistWriteOwnership(id, principal.getUsername());
        log.info("Marking checklist item {} as complete", id);
        Checklist updated = checklistService.markAsComplete(id);
        return ResponseEntity.ok(ChecklistResponse.from(updated));
    }

    @Transactional
    @PatchMapping("/{id}/incomplete")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Mark checklist item as incomplete")
    public ResponseEntity<ChecklistResponse> markAsIncomplete(@PathVariable Long id,
            @AuthenticationPrincipal UserDetails principal) {
        recordAccessService.requireChecklistWriteOwnership(id, principal.getUsername());
        log.info("Marking checklist item {} as incomplete", id);
        Checklist updated = checklistService.markAsIncomplete(id);
        return ResponseEntity.ok(ChecklistResponse.from(updated));
    }

    @Transactional
    @PutMapping("/{id}")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN')")
    @Operation(summary = "Update checklist item")
    public ResponseEntity<ChecklistResponse> updateChecklist(
            @PathVariable Long id,
            @Valid @RequestBody UpdateChecklistRequest request,
            @AuthenticationPrincipal UserDetails principal) {
        recordAccessService.requireChecklistWriteOwnership(id, principal.getUsername());
        log.info("Updating checklist item {}", id);
        Checklist updated = checklistService.updateChecklist(id, request);
        return ResponseEntity.ok(ChecklistResponse.from(updated));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Delete checklist item", description = "Deletes a checklist item (admin only)")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "204", description = "Checklist item deleted successfully"),
            @ApiResponse(responseCode = "404", description = "Checklist item not found"),
            @ApiResponse(responseCode = "403", description = "Forbidden")
    })
    public ResponseEntity<Void> deleteChecklist(@PathVariable Long id) {
        log.info("Deleting checklist item {}", id);
        checklistService.deleteChecklist(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/event/{eventId}/pending")
    @PreAuthorize("hasAnyRole('COORDINATOR', 'ADMIN', 'CLIENT', 'VENDOR')")
    @Operation(summary = "Get pending checklist items for an event")
    public ResponseEntity<List<ChecklistResponse>> getPendingChecklist(
            @PathVariable Long eventId,
            @AuthenticationPrincipal UserDetails principal) {
        recordAccessService.requireEventAccess(eventId, principal.getUsername());
        log.info("Fetching pending checklist items for event: {}", eventId);
        List<Checklist> checklists = checklistService.getPendingChecklist(eventId);
        List<ChecklistResponse> responses = checklists.stream()
                .map(ChecklistResponse::from)
                .collect(Collectors.toList());
        return ResponseEntity.ok(responses);
    }
}
