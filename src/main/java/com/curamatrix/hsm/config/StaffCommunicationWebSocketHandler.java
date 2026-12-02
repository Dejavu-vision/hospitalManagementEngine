package com.curamatrix.hsm.config;

import com.curamatrix.hsm.entity.StaffChatMessage;
import com.curamatrix.hsm.entity.User;
import com.curamatrix.hsm.repository.StaffChatMessageRepository;
import com.curamatrix.hsm.repository.UserRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
 * - Instant 1-on-1 chat messaging (persisted per tenant)
 * - Live presence updates (online/offline/in-call) scoped by tenantId
 * - Typing indicators
 * - WebRTC audio/video call signaling (CALL_INVITE, CALL_ACCEPT, CALL_REJECT, CALL_END, WEBRTC_OFFER, WEBRTC_ANSWER, WEBRTC_ICE)
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StaffCommunicationWebSocketHandler extends TextWebSocketHandler {

    private final UserRepository userRepository;
    private final StaffChatMessageRepository chatMessageRepository;
    private final ObjectMapper objectMapper;

    // userId -> open WebSocket sessions (supports multiple tabs per user)
    private final ConcurrentHashMap<Long, Set<WebSocketSession>> userSessions = new ConcurrentHashMap<>();
    // sessionId -> userId
    private final ConcurrentHashMap<String, Long> sessionToUser = new ConcurrentHashMap<>();
    // userId -> tenantId (strict multi-tenant boundary)
    private final ConcurrentHashMap<Long, Long> userTenants = new ConcurrentHashMap<>();
    // userId -> cached display name
    private final ConcurrentHashMap<Long, String> userNames = new ConcurrentHashMap<>();
    // userId -> peerUserId for active 1-on-1 calls
    private final ConcurrentHashMap<Long, Long> activeCallPeer = new ConcurrentHashMap<>();

    public boolean isUserOnline(Long userId) {
        Set<WebSocketSession> sessions = userSessions.get(userId);
        return sessions != null && sessions.stream().anyMatch(WebSocketSession::isOpen);
    }

    public boolean isUserInCall(Long userId) {
        return activeCallPeer.containsKey(userId);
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

        userSessions.computeIfAbsent(userId, k -> ConcurrentHashMap.newKeySet()).add(session);
        sessionToUser.put(session.getId(), userId);
        userTenants.put(userId, tenantId);
        userNames.put(userId, user.getFullName() != null ? user.getFullName() : user.getEmail());

        log.debug("Comm WebSocket connected: userId={} tenantId={} sessionId={}", userId, tenantId, session.getId());

        // Send snapshot of currently online users in this hospital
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

        if ("PING".equals(type)) {
            sendToSession(session, Map.of("type", "PONG", "ts", System.currentTimeMillis()));
            return;
        }

        Long targetUserId = longVal(payload.get("targetUserId"));
        if (targetUserId == null || targetUserId.equals(senderId)) {
            return;
        }

        // Verify target user belongs to the exact same hospital tenant
        User targetUser = verifySameTenantPeer(tenantId, targetUserId);
        if (targetUser == null) {
            sendToSession(session, Map.of(
                    "type", "COMM_ERROR",
                    "message", "Recipient is unavailable or outside your hospital."
            ));
            return;
        }

        switch (type) {
            case "CHAT_MESSAGE" -> handleChatMessage(session, senderId, tenantId, targetUserId, payload);
            case "TYPING" -> sendToUser(targetUserId, Map.of(
                    "type", "TYPING",
                    "senderId", senderId,
                    "isTyping", Boolean.TRUE.equals(payload.get("isTyping"))
            ));
            case "CALL_INVITE" -> handleCallInvite(session, senderId, tenantId, targetUserId, payload);
            case "CALL_ACCEPT" -> handleCallAccept(session, senderId, tenantId, targetUserId, payload);
            case "CALL_REJECT" -> handleCallReject(session, senderId, tenantId, targetUserId, payload);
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

                // Notify active call peer if user dropped abruptly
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
            }
        }
    }

    private void handleChatMessage(WebSocketSession senderSession,
                                   Long senderId,
                                   Long tenantId,
                                   Long recipientId,
                                   Map<String, Object> payload) {
        String content = stringVal(payload.get("content"));
        if (content == null || content.isBlank()) return;
        if (content.length() > 4000) {
            content = content.substring(0, 4000);
        }

        String senderName = userNames.getOrDefault(senderId, "Staff");
        String messageType = Optional.ofNullable(stringVal(payload.get("messageType"))).orElse("TEXT");

        StaffChatMessage saved = StaffChatMessage.builder()
                .senderId(senderId)
                .senderName(senderName)
                .recipientId(recipientId)
                .content(content.trim())
                .messageType(messageType)
                .isRead(false)
                .build();
        saved.setTenantId(tenantId);
        saved = chatMessageRepository.save(saved);

        Map<String, Object> outbound = new LinkedHashMap<>();
        outbound.put("type", "CHAT_MESSAGE");
        outbound.put("id", saved.getId());
        outbound.put("senderId", saved.getSenderId());
        outbound.put("senderName", saved.getSenderName());
        outbound.put("recipientId", saved.getRecipientId());
        outbound.put("content", saved.getContent());
        outbound.put("messageType", saved.getMessageType());
        outbound.put("isRead", saved.getIsRead());
        outbound.put("createdAt", (saved.getCreatedAt() != null ? saved.getCreatedAt() : LocalDateTime.now()).toString());
        if (payload.get("clientTempId") != null) {
            outbound.put("clientTempId", payload.get("clientTempId"));
        }

        sendToUser(recipientId, outbound);
        sendToUser(senderId, outbound);
    }

    private void handleCallInvite(WebSocketSession senderSession,
                                  Long callerId,
                                  Long tenantId,
                                  Long targetUserId,
                                  Map<String, Object> payload) {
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

    private void handleCallAccept(WebSocketSession accepterSession,
                                  Long accepterId,
                                  Long tenantId,
                                  Long callerId,
                                  Map<String, Object> payload) {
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

        // Dismiss ringing on other tabs of the same accepting user
        sendToOtherSessions(accepterId, accepterSession.getId(), Map.of(
                "type", "CALL_HANDLED",
                "callId", callId
        ));
    }

    private void handleCallReject(WebSocketSession rejecterSession,
                                  Long rejecterId,
                                  Long tenantId,
                                  Long callerId,
                                  Map<String, Object> payload) {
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

    private void handleCallEnd(Long senderId,
                               Long tenantId,
                               Long peerId,
                               Map<String, Object> payload) {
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
        relayed.put("senderId", senderId);
        if (payload.containsKey("sdp")) relayed.put("sdp", payload.get("sdp"));
        if (payload.containsKey("candidate")) relayed.put("candidate", payload.get("candidate"));
        sendToUser(targetUserId, relayed);
    }

    private User verifySameTenantPeer(Long tenantId, Long peerUserId) {
        User target = userRepository.findById(peerUserId).orElse(null);
        if (target == null || !Boolean.TRUE.equals(target.getIsActive())) {
            return null;
        }
        return tenantId.equals(target.getTenantId()) ? target : null;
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
