package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.config.StaffCommunicationWebSocketHandler;
import com.curamatrix.hsm.entity.StaffChatMessage;
import com.curamatrix.hsm.entity.User;
import com.curamatrix.hsm.enums.RoleName;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.StaffChatMessageRepository;
import com.curamatrix.hsm.repository.UserRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

@RestController
@RequestMapping("/api/comm")
@RequiredArgsConstructor
@PreAuthorize("isAuthenticated()")
@Tag(name = "Staff Communication", description = "Tenant-scoped staff directory, chat history, and WebRTC presence")
public class StaffCommunicationController {

    private final UserRepository userRepository;
    private final StaffChatMessageRepository chatMessageRepository;
    private final StaffCommunicationWebSocketHandler commWsHandler;

    @GetMapping("/contacts")
    @Operation(summary = "List active hospital colleagues with live presence and unread message counts")
    public ResponseEntity<List<Map<String, Object>>> getContacts(Authentication authentication) {
        User currentUser = resolveCurrentUser(authentication);
        Long tenantId = currentUser.getTenantId();
        if (tenantId == null) {
            return ResponseEntity.ok(List.of());
        }

        Map<Long, Long> unreadBySender = new HashMap<>();
        for (Object[] row : chatMessageRepository.countUnreadBySender(tenantId, currentUser.getId())) {
            if (row[0] != null && row[1] != null) {
                unreadBySender.put(((Number) row[0]).longValue(), ((Number) row[1]).longValue());
            }
        }

        List<User> tenantUsers = userRepository.findAllByTenantId(tenantId);
        List<Map<String, Object>> contacts = new ArrayList<>();

        for (User u : tenantUsers) {
            if (!Boolean.TRUE.equals(u.getIsActive())) continue;
            if (u.getId().equals(currentUser.getId())) continue;

            boolean isSuperAdmin = u.getRoles().stream()
                    .anyMatch(r -> r.getName() == RoleName.ROLE_SUPER_ADMIN);
            if (isSuperAdmin) continue;

            List<String> roleNames = u.getRoles().stream()
                    .map(r -> r.getName().name())
                    .toList();
            String primaryRole = roleNames.isEmpty() ? "ROLE_STAFF" : roleNames.get(0);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", u.getId());
            item.put("fullName", u.getFullName());
            item.put("email", u.getEmail());
            item.put("employeeId", u.getEmployeeId());
            item.put("primaryRole", primaryRole);
            item.put("roles", roleNames);
            item.put("online", commWsHandler.isUserOnline(u.getId()));
            item.put("inCall", commWsHandler.isUserInCall(u.getId()));
            item.put("unreadCount", unreadBySender.getOrDefault(u.getId(), 0L));
            contacts.add(item);
        }

        contacts.sort(Comparator
                .comparing((Map<String, Object> c) -> !(Boolean.TRUE.equals(c.get("online"))))
                .thenComparing(c -> String.valueOf(c.get("fullName")), String.CASE_INSENSITIVE_ORDER));

        return ResponseEntity.ok(contacts);
    }

    @GetMapping("/messages/{peerUserId}")
    @Operation(summary = "Get recent chat messages with a colleague in the same hospital")
    public ResponseEntity<List<Map<String, Object>>> getConversation(
            @PathVariable Long peerUserId,
            @RequestParam(defaultValue = "80") int limit,
            Authentication authentication) {
        User currentUser = resolveCurrentUser(authentication);
        User peer = userRepository.findById(peerUserId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", peerUserId));

        if (!Objects.equals(currentUser.getTenantId(), peer.getTenantId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cannot access conversations outside your hospital");
        }

        int boundedLimit = Math.max(1, Math.min(limit, 200));
        List<StaffChatMessage> recentDesc = chatMessageRepository.findRecentConversation(
                currentUser.getTenantId(), currentUser.getId(), peerUserId, PageRequest.of(0, boundedLimit));

        List<StaffChatMessage> chronological = new ArrayList<>(recentDesc);
        Collections.reverse(chronological);

        List<Map<String, Object>> result = new ArrayList<>(chronological.size());
        for (StaffChatMessage m : chronological) {
            Map<String, Object> dto = new LinkedHashMap<>();
            dto.put("id", m.getId());
            dto.put("senderId", m.getSenderId());
            dto.put("senderName", m.getSenderName());
            dto.put("recipientId", m.getRecipientId());
            dto.put("content", m.getContent());
            dto.put("messageType", m.getMessageType());
            dto.put("isRead", m.getIsRead());
            dto.put("createdAt", m.getCreatedAt() != null ? m.getCreatedAt().toString() : null);
            result.add(dto);
        }

        return ResponseEntity.ok(result);
    }

    @PostMapping("/messages/{peerUserId}/read")
    @Transactional
    @Operation(summary = "Mark all unread messages from a colleague as read")
    public ResponseEntity<Map<String, Object>> markRead(
            @PathVariable Long peerUserId,
            Authentication authentication) {
        User currentUser = resolveCurrentUser(authentication);
        int updated = chatMessageRepository.markConversationAsRead(
                currentUser.getTenantId(), peerUserId, currentUser.getId());
        return ResponseEntity.ok(Map.of("markedRead", updated));
    }

    private User resolveCurrentUser(Authentication authentication) {
        return userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated user not found"));
    }
}
