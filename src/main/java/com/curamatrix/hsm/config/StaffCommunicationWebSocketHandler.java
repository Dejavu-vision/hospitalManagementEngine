package com.curamatrix.hsm.config;

import com.curamatrix.hsm.entity.StaffChatGroup;
import com.curamatrix.hsm.entity.StaffChatGroupMember;
import com.curamatrix.hsm.entity.StaffChatMessage;
import com.curamatrix.hsm.entity.User;
import com.curamatrix.hsm.repository.StaffChatGroupMemberRepository;
import com.curamatrix.hsm.repository.StaffChatGroupRepository;
import com.curamatrix.hsm.repository.StaffChatMessageRepository;
import com.curamatrix.hsm.repository.UserRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Real-time WebSocket hub for hospital staff communication:
 * - 1-on-1 & Group chat messaging (persisted per tenant)
 * - Live presence updates (online/offline/in-call) scoped by tenantId
 * - Typing indicators (1-on-1 & group)
 * - 1-on-1 WebRTC signaling (CALL_INVITE, CALL_ACCEPT, CALL_REJECT, CALL_END)
 * - Multi-user Mesh WebRTC rooms (ROOM_JOIN, ROOM_LEAVE, ROOM_PEERS, ROOM_PEER_JOINED, ROOM_PEER_LEFT)
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StaffCommunicationWebSocketHandler extends TextWebSocketHandler {

    private static final int MAX_MESH_ROOM_PEERS = 6;

    private final UserRepository userRepository;
    private final StaffChatMessageRepository chatMessageRepository;
    private final StaffChatGroupRepository chatGroupRepository;
    private final StaffChatGroupMemberRepository chatGroupMemberRepository;
    private final ObjectMapper objectMapper;
    private final CacheManager cacheManager;

    // userId -> open WebSocket sessions (supports multiple tabs per user)
    private final ConcurrentHashMap<Long, Set<WebSocketSession>> userSessions = new ConcurrentHashMap<>();
    // sessionId -> userId
    private final ConcurrentHashMap<String, Long> sessionToUser = new ConcurrentHashMap<>();
    // userId -> tenantId (strict multi-tenant boundary)
    private final ConcurrentHashMap<Long, Long> userTenants = new ConcurrentHashMap<>();
    // userId -> cached display name & primary role
    private final ConcurrentHashMap<Long, String> userNames = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, String> userRoles = new ConcurrentHashMap<>();
    // userId -> peerUserId for active 1-on-1 calls
    private final ConcurrentHashMap<Long, Long> activeCallPeer = new ConcurrentHashMap<>();

    // Mesh WebRTC Rooms (roomId -> userIds)
    private final ConcurrentHashMap<String, Set<Long>> meshRooms = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> meshRoomTenants = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> meshRoomMedia = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, String> userMeshRoom = new ConcurrentHashMap<>();

    public boolean isUserOnline(Long userId) {
        Set<WebSocketSession> sessions = userSessions.get(userId);
        return sessions != null && sessions.stream().anyMatch(WebSocketSession::isOpen);
    }

    public boolean isUserInCall(Long userId) {
        return activeCallPeer.containsKey(userId) || userMeshRoom.containsKey(userId);
    }

    public Map<String, Object> getGroupHuddleInfo(Long groupId, Long tenantId) {
        String roomId = "group_" + groupId;
        if (!Objects.equals(meshRoomTenants.get(roomId), tenantId)) {
            return Map.of("activeCount", 0, "participantIds", List.of(), "roomId", roomId, "mediaType", "video");
        }
        Set<Long> members = meshRooms.getOrDefault(roomId, Set.of());
        List<Long> ids = new ArrayList<>(members);
        return Map.of(
                "activeCount", ids.size(),
                "participantIds", ids,
                "roomId", roomId,
                "mediaType", meshRoomMedia.getOrDefault(roomId, "video")
        );
    }

    public void notifyGroupRefresh(Long tenantId, Collection<Long> targetUserIds) {
        Map<String, Object> msg = Map.of("type", "GROUP_REFRESH");
        if (targetUserIds == null) {
            broadcastToTenant(tenantId, msg, null);
            return;
        }
        for (Long uid : targetUserIds) {
            if (tenantId.equals(userTenants.get(uid))) {
                sendToUser(uid, msg);
            }
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String username = (String) session.getAttributes().get("username");
        if (username == null) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }

        User user = userRepository.findByEmail(username).orElse(null);
        if (user == null || !Boolean.TRUE.equals(user.getIsActive()) || user.getTenantId() == null) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }

        Long userId = user.getId();
        Long tenantId = user.getTenantId();
        boolean wasOffline = !isUserOnline(userId);

        String primaryRole = user.getRoles().stream()
                .map(r -> r.getName().name())
                .findFirst()
                .orElse("ROLE_STAFF");

        userSessions.computeIfAbsent(userId, k -> ConcurrentHashMap.newKeySet()).add(session);
        sessionToUser.put(session.getId(), userId);
        userTenants.put(userId, tenantId);
        userNames.put(userId, user.getFullName() != null ? user.getFullName() : user.getEmail());
        userRoles.put(userId, primaryRole);

        List<Long> onlineUserIds = new ArrayList<>();
        List<Long> inCallUserIds = new ArrayList<>();
        for (Map.Entry<Long, Long> entry : userTenants.entrySet()) {
            if (tenantId.equals(entry.getValue()) && isUserOnline(entry.getKey())) {
                onlineUserIds.add(entry.getKey());
                if (isUserInCall(entry.getKey())) {
                    inCallUserIds.add(entry.getKey());
                }
            }
        }

        sendToSession(session, Map.of(
                "type", "PRESENCE_SNAPSHOT",
                "selfUserId", userId,
                "onlineUserIds", onlineUserIds,
                "inCallUserIds", inCallUserIds
        ));

        if (wasOffline) {
            broadcastToTenant(tenantId, Map.of(
                    "type", "PRESENCE_UPDATE",
                    "userId", userId,
                    "online", true,
                    "inCall", isUserInCall(userId)
            ), userId);
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        Long senderId = sessionToUser.get(session.getId());
        if (senderId == null) return;
        Long tenantId = userTenants.get(senderId);
        if (tenantId == null) return;

        Map<String, Object> payload;
        try {
            payload = objectMapper.readValue(message.getPayload(), new TypeReference<>() {});
        } catch (Exception e) {
            log.warn("Invalid JSON payload on /ws/comm from user {}: {}", senderId, e.getMessage());
            return;
        }

        String type = stringVal(payload.get("type"));
        if (type == null) return;

        switch (type) {
            case "PING" -> {
                sendToSession(session, Map.of("type", "PONG", "ts", System.currentTimeMillis()));
                return;
            }
            case "GROUP_MESSAGE" -> {
                handleGroupMessage(session, senderId, tenantId, payload);
                return;
            }
            case "GROUP_TYPING" -> {
                handleGroupTyping(senderId, tenantId, payload);
                return;
            }
            case "ROOM_JOIN" -> {
                handleRoomJoin(session, senderId, tenantId, payload);
                return;
            }
            case "ROOM_LEAVE" -> {
                leaveCurrentMeshRoom(senderId, tenantId);
                return;
            }
            default -> {
                // Direct peer operations require valid same-tenant targetUserId
            }
        }

        Long targetUserId = longVal(payload.get("targetUserId"));
        if (targetUserId == null || targetUserId.equals(senderId)) {
            return;
        }

        if (!isSameTenantPeer(tenantId, targetUserId)) {
            sendToSession(session, Map.of(
                    "type", "COMM_ERROR",
                    "message", "Recipient is unavailable or outside your hospital."
            ));
            return;
        }

        switch (type) {
            case "CHAT_MESSAGE" -> handleDirectChatMessage(senderId, tenantId, targetUserId, payload);
            case "TYPING" -> sendToUser(targetUserId, Map.of(
                    "type", "TYPING",
                    "senderId", senderId,
                    "isTyping", Boolean.TRUE.equals(payload.get("isTyping"))
            ));
            case "CALL_INVITE" -> handleCallInvite(session, senderId, targetUserId, payload);
            case "CALL_ACCEPT" -> handleCallAccept(session, senderId, tenantId, targetUserId, payload);
            case "CALL_REJECT" -> handleCallReject(session, senderId, targetUserId, payload);
            case "CALL_END" -> handleCallEnd(senderId, tenantId, targetUserId, payload);
            case "WEBRTC_OFFER", "WEBRTC_ANSWER", "WEBRTC_ICE" -> relaySignaling(type, senderId, targetUserId, payload);
            default -> log.debug("Unhandled comm message type: {}", type);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Long userId = sessionToUser.remove(session.getId());
        if (userId == null) return;

        Set<WebSocketSession> sessions = userSessions.get(userId);
        if (sessions != null) {
            sessions.remove(session);
            if (sessions.isEmpty()) {
                userSessions.remove(userId);
                Long tenantId = userTenants.get(userId);

                if (tenantId != null) {
                    leaveCurrentMeshRoom(userId, tenantId);
                }

                Long peerId = activeCallPeer.remove(userId);
                if (peerId != null) {
                    activeCallPeer.remove(peerId, userId);
                    sendToUser(peerId, Map.of(
                            "type", "CALL_END",
                            "senderId", userId,
                            "reason", "DISCONNECTED"
                    ));
                    if (tenantId != null) {
                        broadcastPresence(tenantId, peerId);
                    }
                }

                if (tenantId != null) {
                    broadcastToTenant(tenantId, Map.of(
                            "type", "PRESENCE_UPDATE",
                            "userId", userId,
                            "online", false,
                            "inCall", false
                    ), userId);
                }
                userTenants.remove(userId);
                userNames.remove(userId);
                userRoles.remove(userId);
            }
        }
    }

    // ─── Direct 1-on-1 Chat ───────────────────────────────────────────────────

    private void handleDirectChatMessage(Long senderId, Long tenantId, Long recipientId, Map<String, Object> payload) {
        String content = sanitizeContent(payload.get("content"));
        if (content == null) return;

        String senderName = userNames.getOrDefault(senderId, "Staff");
        String messageType = Optional.ofNullable(stringVal(payload.get("messageType"))).orElse("TEXT");

        StaffChatMessage saved = StaffChatMessage.builder()
                .senderId(senderId)
                .senderName(senderName)
                .recipientId(recipientId)
                .content(content)
                .messageType(messageType)
                .isRead(false)
                .build();
        saved.setTenantId(tenantId);
        saved = chatMessageRepository.save(saved);

        Map<String, Object> outbound = toMessageMap("CHAT_MESSAGE", saved, payload.get("clientTempId"));
        sendToUser(recipientId, outbound);
        sendToUser(senderId, outbound);
    }

    // ─── Group Chat ───────────────────────────────────────────────────────────

    private void handleGroupMessage(WebSocketSession session, Long senderId, Long tenantId, Map<String, Object> payload) {
        Long groupId = longVal(payload.get("groupId"));
        String content = sanitizeContent(payload.get("content"));
        if (groupId == null || content == null) return;

        StaffChatGroup group = verifyGroupAccess(tenantId, groupId, senderId);
        if (group == null) {
            sendToSession(session, Map.of("type", "COMM_ERROR", "message", "You do not have access to this group."));
            return;
        }

        String senderName = userNames.getOrDefault(senderId, "Staff");
        StaffChatMessage saved = StaffChatMessage.builder()
                .senderId(senderId)
                .senderName(senderName)
                .groupId(groupId)
                .content(content)
                .messageType("TEXT")
                .isRead(false)
                .build();
        saved.setTenantId(tenantId);
        saved = chatMessageRepository.save(saved);

        Map<String, Object> outbound = toMessageMap("GROUP_MESSAGE", saved, payload.get("clientTempId"));
        broadcastToGroup(tenantId, group, outbound, null);
    }

    private void handleGroupTyping(Long senderId, Long tenantId, Map<String, Object> payload) {
        Long groupId = longVal(payload.get("groupId"));
        if (groupId == null) return;
        StaffChatGroup group = verifyGroupAccess(tenantId, groupId, senderId);
        if (group == null) return;

        Map<String, Object> event = Map.of(
                "type", "GROUP_TYPING",
                "groupId", groupId,
                "senderId", senderId,
                "senderName", userNames.getOrDefault(senderId, "Staff"),
                "isTyping", Boolean.TRUE.equals(payload.get("isTyping"))
        );
        broadcastToGroup(tenantId, group, event, senderId);
    }

    // ─── Multi-User Mesh WebRTC Room Signaling ────────────────────────────────

    private void handleRoomJoin(WebSocketSession session, Long userId, Long tenantId, Map<String, Object> payload) {
        String roomId = stringVal(payload.get("roomId"));
        if (roomId == null || roomId.isBlank()) return;

        // If group room ("group_<id>"), verify tenant & membership
        StaffChatGroup linkedGroup = null;
        if (roomId.startsWith("group_")) {
            Long gid = longVal(roomId.substring("group_".length()));
            if (gid == null) return;
            linkedGroup = verifyGroupAccess(tenantId, gid, userId);
            if (linkedGroup == null) {
                sendToSession(session, Map.of("type", "COMM_ERROR", "message", "No permission for this group huddle."));
                return;
            }
        }

        // Enforce strict tenant isolation per room
        Long existingRoomTenant = meshRoomTenants.putIfAbsent(roomId, tenantId);
        if (existingRoomTenant != null && !existingRoomTenant.equals(tenantId)) {
            sendToSession(session, Map.of("type", "COMM_ERROR", "message", "Room belongs to another hospital."));
            return;
        }

        // Leave any previous Mesh room cleanly
        String prevRoom = userMeshRoom.get(userId);
        if (prevRoom != null && !prevRoom.equals(roomId)) {
            leaveCurrentMeshRoom(userId, tenantId);
        }

        Set<Long> participants = meshRooms.computeIfAbsent(roomId, k -> ConcurrentHashMap.newKeySet());
        if (!participants.contains(userId) && participants.size() >= MAX_MESH_ROOM_PEERS) {
            sendToSession(session, Map.of(
                    "type", "ROOM_FULL",
                    "roomId", roomId,
                    "maxPeers", MAX_MESH_ROOM_PEERS
            ));
            return;
        }

        String mediaType = Optional.ofNullable(stringVal(payload.get("mediaType"))).orElse("video");
        meshRoomMedia.putIfAbsent(roomId, mediaType);

        // Snapshot existing peers BEFORE adding the new joiner
        List<Map<String, Object>> existingPeers = new ArrayList<>();
        for (Long peerId : participants) {
            if (!peerId.equals(userId)) {
                existingPeers.add(Map.of(
                        "userId", peerId,
                        "fullName", userNames.getOrDefault(peerId, "Colleague"),
                        "primaryRole", userRoles.getOrDefault(peerId, "ROLE_STAFF")
                ));
            }
        }

        participants.add(userId);
        userMeshRoom.put(userId, roomId);
        broadcastPresence(tenantId, userId);

        // Send existing peers to the newly joined user (joiner initiates WebRTC offers to avoid glare)
        sendToSession(session, Map.of(
                "type", "ROOM_PEERS",
                "roomId", roomId,
                "mediaType", meshRoomMedia.getOrDefault(roomId, mediaType),
                "peers", existingPeers
        ));

        // Notify existing peers that a new member entered the Mesh room
        Map<String, Object> joinedMsg = Map.of(
                "type", "ROOM_PEER_JOINED",
                "roomId", roomId,
                "userId", userId,
                "fullName", userNames.getOrDefault(userId, "Colleague"),
                "primaryRole", userRoles.getOrDefault(userId, "ROLE_STAFF")
        );
        for (Long peerId : participants) {
            if (!peerId.equals(userId)) {
                sendToUser(peerId, joinedMsg);
            }
        }

        if (linkedGroup != null) {
            broadcastGroupHuddleUpdate(tenantId, linkedGroup, roomId, participants);
        }
    }

    private void leaveCurrentMeshRoom(Long userId, Long tenantId) {
        String roomId = userMeshRoom.remove(userId);
        if (roomId == null) return;

        Set<Long> participants = meshRooms.get(roomId);
        if (participants != null) {
            participants.remove(userId);

            Map<String, Object> leftMsg = Map.of(
                    "type", "ROOM_PEER_LEFT",
                    "roomId", roomId,
                    "userId", userId
            );
            for (Long peerId : participants) {
                sendToUser(peerId, leftMsg);
            }

            if (participants.isEmpty()) {
                meshRooms.remove(roomId);
                meshRoomTenants.remove(roomId);
                meshRoomMedia.remove(roomId);
            }

            if (roomId.startsWith("group_")) {
                Long gid = longVal(roomId.substring("group_".length()));
                if (gid != null) {
                    chatGroupRepository.findById(gid)
                            .filter(g -> tenantId.equals(g.getTenantId()))
                            .ifPresent(g -> broadcastGroupHuddleUpdate(tenantId, g, roomId, participants));
                }
            }
        }
        broadcastPresence(tenantId, userId);
    }

    private void broadcastGroupHuddleUpdate(Long tenantId, StaffChatGroup group, String roomId, Set<Long> participants) {
        List<Long> ids = participants == null ? List.of() : new ArrayList<>(participants);
        Map<String, Object> update = Map.of(
                "type", "GROUP_HUDDLE_UPDATE",
                "groupId", group.getId(),
                "roomId", roomId,
                "activeCount", ids.size(),
                "participantIds", ids,
                "mediaType", meshRoomMedia.getOrDefault(roomId, "video")
        );
        broadcastToGroup(tenantId, group, update, null);
    }

    // ─── 1-on-1 Call Signaling ────────────────────────────────────────────────

    private void handleCallInvite(WebSocketSession senderSession, Long callerId, Long targetUserId, Map<String, Object> payload) {
        if (!isUserOnline(targetUserId)) {
            sendToSession(senderSession, Map.of(
                    "type", "CALL_UNAVAILABLE",
                    "targetUserId", targetUserId,
                    "callId", stringValOrEmpty(payload.get("callId")),
                    "reason", "OFFLINE"
            ));
            return;
        }
        if (isUserInCall(targetUserId)) {
            sendToSession(senderSession, Map.of(
                    "type", "CALL_BUSY",
                    "targetUserId", targetUserId,
                    "callId", stringValOrEmpty(payload.get("callId"))
            ));
            return;
        }

        Map<String, Object> invite = new LinkedHashMap<>();
        invite.put("type", "CALL_INVITE");
        invite.put("callId", stringValOrEmpty(payload.get("callId")));
        invite.put("callerId", callerId);
        invite.put("callerName", userNames.getOrDefault(callerId, stringValOrEmpty(payload.get("callerName"))));
        invite.put("callerRole", stringValOrEmpty(payload.get("callerRole")));
        invite.put("mediaType", Optional.ofNullable(stringVal(payload.get("mediaType"))).orElse("video"));
        invite.put("targetUserId", targetUserId);
        sendToUser(targetUserId, invite);
    }

    private void handleCallAccept(WebSocketSession accepterSession, Long accepterId, Long tenantId, Long callerId, Map<String, Object> payload) {
        activeCallPeer.put(accepterId, callerId);
        activeCallPeer.put(callerId, accepterId);
        broadcastPresence(tenantId, accepterId);
        broadcastPresence(tenantId, callerId);

        String callId = stringValOrEmpty(payload.get("callId"));
        sendToUser(callerId, Map.of(
                "type", "CALL_ACCEPT",
                "callId", callId,
                "senderId", accepterId,
                "accepterName", userNames.getOrDefault(accepterId, "Colleague")
        ));

        sendToOtherSessions(accepterId, accepterSession.getId(), Map.of(
                "type", "CALL_HANDLED",
                "callId", callId
        ));
    }

    private void handleCallReject(WebSocketSession rejecterSession, Long rejecterId, Long callerId, Map<String, Object> payload) {
        String callId = stringValOrEmpty(payload.get("callId"));
        sendToUser(callerId, Map.of(
                "type", "CALL_REJECT",
                "callId", callId,
                "senderId", rejecterId,
                "reason", Optional.ofNullable(stringVal(payload.get("reason"))).orElse("DECLINED")
        ));

        sendToOtherSessions(rejecterId, rejecterSession.getId(), Map.of(
                "type", "CALL_HANDLED",
                "callId", callId
        ));
    }

    private void handleCallEnd(Long senderId, Long tenantId, Long peerId, Map<String, Object> payload) {
        activeCallPeer.remove(senderId);
        activeCallPeer.remove(peerId, senderId);
        broadcastPresence(tenantId, senderId);
        broadcastPresence(tenantId, peerId);

        Map<String, Object> endMsg = new LinkedHashMap<>();
        endMsg.put("type", "CALL_END");
        endMsg.put("callId", stringValOrEmpty(payload.get("callId")));
        endMsg.put("senderId", senderId);
        endMsg.put("reason", Optional.ofNullable(stringVal(payload.get("reason"))).orElse("ENDED"));
        sendToUser(peerId, endMsg);
        sendToUser(senderId, endMsg);
    }

    private void relaySignaling(String type, Long senderId, Long targetUserId, Map<String, Object> payload) {
        Map<String, Object> relayed = new LinkedHashMap<>();
        relayed.put("type", type);
        relayed.put("callId", stringValOrEmpty(payload.get("callId")));
        if (payload.get("roomId") != null) relayed.put("roomId", stringValOrEmpty(payload.get("roomId")));
        relayed.put("senderId", senderId);
        if (payload.containsKey("sdp")) relayed.put("sdp", payload.get("sdp"));
        if (payload.containsKey("candidate")) relayed.put("candidate", payload.get("candidate"));
        sendToUser(targetUserId, relayed);
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private boolean isSameTenantPeer(Long tenantId, Long peerUserId) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_WS_PEER_TENANT);
        Long cachedTenantId = cache != null ? cache.get(peerUserId, Long.class) : null;
        if (cachedTenantId == null) {
            User target = userRepository.findById(peerUserId).orElse(null);
            cachedTenantId = (target != null && Boolean.TRUE.equals(target.getIsActive()) && target.getTenantId() != null)
                    ? target.getTenantId()
                    : -1L;
            if (cache != null) {
                cache.put(peerUserId, cachedTenantId);
            }
        }
        return tenantId.equals(cachedTenantId);
    }

    private StaffChatGroup verifyGroupAccess(Long tenantId, Long groupId, Long userId) {
        CachedGroup cached = getCachedGroup(groupId);
        if (cached == null || !tenantId.equals(cached.group().getTenantId())) {
            return null;
        }
        if (Boolean.TRUE.equals(cached.group().getIsDefault())) {
            return cached.group();
        }
        return cached.memberIds().contains(userId) ? cached.group() : null;
    }

    private void broadcastToGroup(Long tenantId, StaffChatGroup group, Map<String, Object> body, Long excludeUserId) {
        if (Boolean.TRUE.equals(group.getIsDefault())) {
            broadcastToTenant(tenantId, body, excludeUserId);
            return;
        }
        CachedGroup cached = getCachedGroup(group.getId());
        if (cached == null) return;
        for (Long memberId : cached.memberIds()) {
            if (excludeUserId == null || !excludeUserId.equals(memberId)) {
                sendToUser(memberId, body);
            }
        }
    }

    private CachedGroup getCachedGroup(Long groupId) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_WS_GROUP_MEMBERS);
        CachedGroup cached = cache != null ? cache.get(groupId, CachedGroup.class) : null;
        if (cached == null) {
            StaffChatGroup group = chatGroupRepository.findById(groupId).orElse(null);
            if (group == null) return null;
            Set<Long> memberIds = Boolean.TRUE.equals(group.getIsDefault())
                    ? Collections.emptySet()
                    : chatGroupMemberRepository.findAllByGroupId(groupId).stream()
                        .map(StaffChatGroupMember::getUserId)
                        .collect(java.util.stream.Collectors.toSet());
            cached = new CachedGroup(group, memberIds);
            if (cache != null) {
                cache.put(groupId, cached);
            }
        }
        return cached;
    }

    private record CachedGroup(StaffChatGroup group, Set<Long> memberIds) {}

    private Map<String, Object> toMessageMap(String wsType, StaffChatMessage saved, Object clientTempId) {
        Map<String, Object> outbound = new LinkedHashMap<>();
        outbound.put("type", wsType);
        outbound.put("id", saved.getId());
        outbound.put("senderId", saved.getSenderId());
        outbound.put("senderName", saved.getSenderName());
        if (saved.getRecipientId() != null) outbound.put("recipientId", saved.getRecipientId());
        if (saved.getGroupId() != null) outbound.put("groupId", saved.getGroupId());
        outbound.put("content", saved.getContent());
        outbound.put("messageType", saved.getMessageType());
        outbound.put("isRead", saved.getIsRead());
        outbound.put("createdAt", (saved.getCreatedAt() != null ? saved.getCreatedAt() : LocalDateTime.now()).toString());
        if (clientTempId != null) outbound.put("clientTempId", clientTempId);
        return outbound;
    }

    private void broadcastPresence(Long tenantId, Long userId) {
        broadcastToTenant(tenantId, Map.of(
                "type", "PRESENCE_UPDATE",
                "userId", userId,
                "online", isUserOnline(userId),
                "inCall", isUserInCall(userId)
        ), null);
    }

    private void broadcastToTenant(Long tenantId, Map<String, Object> body, Long excludeUserId) {
        for (Map.Entry<Long, Long> entry : userTenants.entrySet()) {
            Long uid = entry.getKey();
            if (tenantId.equals(entry.getValue()) && (excludeUserId == null || !excludeUserId.equals(uid))) {
                sendToUser(uid, body);
            }
        }
    }

    private void sendToUser(Long userId, Map<String, Object> body) {
        Set<WebSocketSession> sessions = userSessions.get(userId);
        if (sessions == null || sessions.isEmpty()) return;
        for (WebSocketSession s : sessions) {
            sendToSession(s, body);
        }
    }

    private void sendToOtherSessions(Long userId, String currentSessionId, Map<String, Object> body) {
        Set<WebSocketSession> sessions = userSessions.get(userId);
        if (sessions == null || sessions.isEmpty()) return;
        for (WebSocketSession s : sessions) {
            if (!s.getId().equals(currentSessionId)) {
                sendToSession(s, body);
            }
        }
    }

    private void sendToSession(WebSocketSession session, Map<String, Object> body) {
        if (session == null || !session.isOpen()) return;
        try {
            String json = objectMapper.writeValueAsString(body);
            synchronized (session) {
                if (session.isOpen()) {
                    session.sendMessage(new TextMessage(json));
                }
            }
        } catch (IOException e) {
            log.debug("Failed sending comm message to session {}: {}", session.getId(), e.getMessage());
        }
    }

    private static String sanitizeContent(Object raw) {
        String content = stringVal(raw);
        if (content == null || content.isBlank()) return null;
        String trimmed = content.trim();
        return trimmed.length() > 4000 ? trimmed.substring(0, 4000) : trimmed;
    }

    private static String stringVal(Object val) {
        return val != null ? String.valueOf(val) : null;
    }

    private static String stringValOrEmpty(Object val) {
        return val != null ? String.valueOf(val) : "";
    }

    private static Long longVal(Object val) {
        if (val == null) return null;
        if (val instanceof Number num) return num.longValue();
        try {
            return Long.parseLong(val.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
