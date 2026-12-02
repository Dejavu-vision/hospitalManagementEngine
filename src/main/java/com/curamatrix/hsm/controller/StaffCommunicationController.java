package com.curamatrix.hsm.controller;

import com.curamatrix.hsm.config.StaffCommunicationWebSocketHandler;
import com.curamatrix.hsm.entity.StaffChatGroup;
import com.curamatrix.hsm.entity.StaffChatGroupMember;
import com.curamatrix.hsm.entity.StaffChatMessage;
import com.curamatrix.hsm.entity.User;
import com.curamatrix.hsm.enums.RoleName;
import com.curamatrix.hsm.exception.ResourceNotFoundException;
import com.curamatrix.hsm.repository.StaffChatGroupMemberRepository;
import com.curamatrix.hsm.repository.StaffChatGroupRepository;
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
@Tag(name = "Staff Communication", description = "Tenant-scoped staff directory, group channels, chat history, and WebRTC presence")
public class StaffCommunicationController {

    private final UserRepository userRepository;
    private final StaffChatMessageRepository chatMessageRepository;
    private final StaffChatGroupRepository chatGroupRepository;
    private final StaffChatGroupMemberRepository chatGroupMemberRepository;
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
    @Operation(summary = "Get recent 1-on-1 chat messages with a colleague in the same hospital")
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

        return ResponseEntity.ok(toChronologicalDtos(recentDesc));
    }

    @PostMapping("/messages/{peerUserId}/read")
    @Transactional
    @Operation(summary = "Mark all unread 1-on-1 messages from a colleague as read")
    public ResponseEntity<Map<String, Object>> markRead(
            @PathVariable Long peerUserId,
            Authentication authentication) {
        User currentUser = resolveCurrentUser(authentication);
        int updated = chatMessageRepository.markConversationAsRead(
                currentUser.getTenantId(), peerUserId, currentUser.getId());
        return ResponseEntity.ok(Map.of("markedRead", updated));
    }

    // ─── Group Chat Channels & Mesh Huddle Info ───────────────────────────────

    @GetMapping("/groups")
    @Transactional
    @Operation(summary = "List hospital group chat channels accessible to the current user")
    public ResponseEntity<List<Map<String, Object>>> getGroups(Authentication authentication) {
        User currentUser = resolveCurrentUser(authentication);
        Long tenantId = currentUser.getTenantId();
        if (tenantId == null) {
            return ResponseEntity.ok(List.of());
        }

        // Ensure default hospital-wide channel exists
        if (chatGroupRepository.findFirstByTenantIdAndIsDefaultTrue(tenantId).isEmpty()) {
            StaffChatGroup defaultGroup = StaffChatGroup.builder()
                    .name("All-Staff Hospital")
                    .description("Hospital-wide channel for doctors, nurses, reception, and lab")
                    .isDefault(true)
                    .build();
            defaultGroup.setTenantId(tenantId);
            chatGroupRepository.save(defaultGroup);
        }

        List<StaffChatGroup> allTenantGroups = chatGroupRepository.findAllByTenantIdOrderByIsDefaultDescCreatedAtAsc(tenantId);
        Set<Long> memberGroupIds = new HashSet<>();
        for (StaffChatGroupMember gm : chatGroupMemberRepository.findAllByTenantIdAndUserId(tenantId, currentUser.getId())) {
            memberGroupIds.add(gm.getGroupId());
        }

        List<Map<String, Object>> response = new ArrayList<>();
        for (StaffChatGroup g : allTenantGroups) {
            boolean isDefault = Boolean.TRUE.equals(g.getIsDefault());
            if (!isDefault && !memberGroupIds.contains(g.getId())) {
                continue;
            }
            List<Long> mIds = isDefault
                    ? List.of()
                    : chatGroupMemberRepository.findAllByGroupId(g.getId()).stream()
                            .map(StaffChatGroupMember::getUserId)
                            .toList();

            Map<String, Object> dto = new LinkedHashMap<>();
            dto.put("id", g.getId());
            dto.put("name", g.getName());
            dto.put("description", g.getDescription());
            dto.put("isDefault", isDefault);
            dto.put("memberIds", mIds);
            dto.put("memberCount", isDefault ? null : mIds.size());
            dto.put("huddle", commWsHandler.getGroupHuddleInfo(g.getId(), tenantId));
            response.add(dto);
        }

        return ResponseEntity.ok(response);
    }

    @PostMapping("/groups")
    @Transactional
    @Operation(summary = "Create a new staff group chat channel within the same hospital")
    public ResponseEntity<Map<String, Object>> createGroup(
            @RequestBody Map<String, Object> body,
            Authentication authentication) {
        User currentUser = resolveCurrentUser(authentication);
        Long tenantId = currentUser.getTenantId();
        String name = body.get("name") != null ? String.valueOf(body.get("name")).trim() : "";
        if (name.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Group name is required");
        }
        if (name.length() > 100) {
            name = name.substring(0, 100);
        }
        String description = body.get("description") != null ? String.valueOf(body.get("description")).trim() : "";

        StaffChatGroup group = StaffChatGroup.builder()
                .name(name)
                .description(description)
                .createdBy(currentUser.getId())
                .isDefault(false)
                .build();
        group.setTenantId(tenantId);
        group = chatGroupRepository.save(group);

        Set<Long> finalMembers = new LinkedHashSet<>();
        finalMembers.add(currentUser.getId());
        Object rawIds = body.get("memberIds");
        if (rawIds instanceof Collection<?> col) {
            for (Object item : col) {
                if (item instanceof Number n) {
                    Long uid = n.longValue();
                    userRepository.findById(uid)
                            .filter(u -> Boolean.TRUE.equals(u.getIsActive()) && tenantId.equals(u.getTenantId()))
                            .ifPresent(u -> finalMembers.add(u.getId()));
                }
            }
        }

        for (Long uid : finalMembers) {
            StaffChatGroupMember gm = StaffChatGroupMember.builder()
                    .groupId(group.getId())
                    .userId(uid)
                    .build();
            gm.setTenantId(tenantId);
            chatGroupMemberRepository.save(gm);
        }

        commWsHandler.notifyGroupRefresh(tenantId, finalMembers);

        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", group.getId());
        dto.put("name", group.getName());
        dto.put("description", group.getDescription());
        dto.put("isDefault", false);
        dto.put("memberIds", new ArrayList<>(finalMembers));
        dto.put("memberCount", finalMembers.size());
        dto.put("huddle", commWsHandler.getGroupHuddleInfo(group.getId(), tenantId));

        return ResponseEntity.status(HttpStatus.CREATED).body(dto);
    }

    @GetMapping("/groups/{groupId}/messages")
    @Operation(summary = "Get recent messages in a staff group channel")
    public ResponseEntity<List<Map<String, Object>>> getGroupMessages(
            @PathVariable Long groupId,
            @RequestParam(defaultValue = "80") int limit,
            Authentication authentication) {
        User currentUser = resolveCurrentUser(authentication);
        Long tenantId = currentUser.getTenantId();
        StaffChatGroup group = chatGroupRepository.findById(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Group", "id", groupId));

        if (!Objects.equals(tenantId, group.getTenantId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cannot access groups outside your hospital");
        }
        if (!Boolean.TRUE.equals(group.getIsDefault())
                && !chatGroupMemberRepository.existsByGroupIdAndUserId(groupId, currentUser.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You are not a member of this group");
        }

        int boundedLimit = Math.max(1, Math.min(limit, 200));
        List<StaffChatMessage> recentDesc = chatMessageRepository.findRecentGroupMessages(
                tenantId, groupId, PageRequest.of(0, boundedLimit));

        return ResponseEntity.ok(toChronologicalDtos(recentDesc));
    }

    private List<Map<String, Object>> toChronologicalDtos(List<StaffChatMessage> recentDesc) {
        List<StaffChatMessage> chronological = new ArrayList<>(recentDesc);
        Collections.reverse(chronological);

        List<Map<String, Object>> result = new ArrayList<>(chronological.size());
        for (StaffChatMessage m : chronological) {
            Map<String, Object> dto = new LinkedHashMap<>();
            dto.put("id", m.getId());
            dto.put("senderId", m.getSenderId());
            dto.put("senderName", m.getSenderName());
            dto.put("recipientId", m.getRecipientId());
            dto.put("groupId", m.getGroupId());
            dto.put("content", m.getContent());
            dto.put("messageType", m.getMessageType());
            dto.put("isRead", m.getIsRead());
            dto.put("createdAt", m.getCreatedAt() != null ? m.getCreatedAt().toString() : null);
            result.add(dto);
        }
        return result;
    }

    private User resolveCurrentUser(Authentication authentication) {
        return userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authenticated user not found"));
    }
}
