package com.curamatrix.hsm.config;

import com.curamatrix.hsm.service.DeepgramKeyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.BinaryWebSocketHandler;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
@RequiredArgsConstructor
public class TranscriptionWebSocketHandler extends BinaryWebSocketHandler {

    private final DeepgramKeyService deepgramKeyService;

    // Shared HttpClient avoids leaking selector threads/pools on every consultation WebSocket
    private final HttpClient sharedHttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    // Active client session -> Deepgram websocket connection
    private final ConcurrentHashMap<String, WebSocket> deepgramSessions = new ConcurrentHashMap<>();

    private void safeSendText(WebSocketSession session, String payload) {
        synchronized (session) {
            if (session.isOpen()) {
                try {
                    session.sendMessage(new TextMessage(payload));
                } catch (Exception e) {
                    log.debug("Failed sending message to client session {}: {}", session.getId(), e.getMessage());
                }
            }
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String username = (String) session.getAttributes().get("username");
        log.info("WebSocket connection established with client: {} (session ID: {})", username, session.getId());

        if (!deepgramKeyService.isKeyConfigured()) {
            log.error("DEEPGRAM_API_KEY is not configured! Closing connection. " +
                    "Set via DEEPGRAM_API_KEY env var or PUT /api/admin/deepgram-key");
            session.close(new CloseStatus(1008, "Deepgram API key not configured"));
            return;
        }

        String keyToUse = deepgramKeyService.getApiKey();

        // Connect to Deepgram's streaming WebSocket asynchronously without blocking Tomcat WS thread
        String deepgramUrl = "wss://api.deepgram.com/v1/listen" +
                "?model=nova-2-medical" +
                "&interim_results=true" +
                "&punctuate=true" +
                "&endpointing=300";

        sharedHttpClient.newWebSocketBuilder()
                .header("Authorization", "Token " + keyToUse)
                .buildAsync(URI.create(deepgramUrl), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        safeSendText(session, data.toString());
                        webSocket.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                        log.info("Deepgram closed connection for session {}: status={}, reason={}", session.getId(), statusCode, reason);
                        deepgramSessions.remove(session.getId());
                        synchronized (session) {
                            try {
                                if (session.isOpen()) {
                                    session.close(new CloseStatus(statusCode, reason));
                                }
                            } catch (Exception e) {
                                log.error("Error closing client session: {}", e.getMessage());
                            }
                        }
                        return null;
                    }

                    @Override
                    public void onError(WebSocket webSocket, Throwable error) {
                        String errorMsg = error.getMessage();
                        log.error("Deepgram WebSocket error for session {}: {}", session.getId(), errorMsg);

                        if (errorMsg != null && (errorMsg.contains("401") || errorMsg.contains("403") ||
                                errorMsg.toLowerCase().contains("unauthorized") ||
                                errorMsg.toLowerCase().contains("forbidden"))) {
                            deepgramKeyService.recordFailure("Authentication error: " + errorMsg);
                        } else {
                            deepgramKeyService.recordFailure("Connection error: " + errorMsg);
                        }

                        safeSendText(session, "{\"error\": \"Deepgram connection error\", \"message\": \""
                                + (errorMsg != null ? errorMsg.replace("\"", "\\\"") : "") + "\"}");
                        synchronized (session) {
                            try {
                                if (session.isOpen()) {
                                    session.close(CloseStatus.SERVER_ERROR);
                                }
                            } catch (Exception e) {
                                log.error("Error closing client session: {}", e.getMessage());
                            }
                        }
                        deepgramSessions.remove(session.getId());
                    }
                })
                .whenComplete((deepgramWs, ex) -> {
                    if (ex != null || deepgramWs == null) {
                        String errorMsg = ex != null ? ex.getMessage() : "Unknown connection failure";
                        log.error("Failed to establish connection to Deepgram: {}", errorMsg, ex);
                        if (errorMsg != null && (errorMsg.contains("WebSocketHandshakeException") ||
                                errorMsg.contains("401") || errorMsg.contains("403"))) {
                            deepgramKeyService.recordFailure("Handshake failed (key may be expired/invalid): " + errorMsg);
                        } else {
                            deepgramKeyService.recordFailure("Connection failed: " + errorMsg);
                        }
                        synchronized (session) {
                            try {
                                if (session.isOpen()) {
                                    session.close(new CloseStatus(1011, "Failed to connect to speech engine: " + errorMsg));
                                }
                            } catch (Exception closeEx) {
                                log.debug("Close failed on Deepgram handshake error: {}", closeEx.getMessage());
                            }
                        }
                        return;
                    }
                    if (!session.isOpen()) {
                        try {
                            deepgramWs.sendClose(WebSocket.NORMAL_CLOSURE, "Client already closed");
                        } catch (Exception ignored) {}
                        return;
                    }
                    deepgramSessions.put(session.getId(), deepgramWs);
                    deepgramKeyService.recordSuccess();
                    log.info("Successfully tunneled session {} to Deepgram streaming API.", session.getId());
                });
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) throws Exception {
        WebSocket deepgramWs = deepgramSessions.get(session.getId());
        if (deepgramWs != null) {
            ByteBuffer payload = message.getPayload();
            deepgramWs.sendBinary(payload, true);
        } else {
            log.warn("Received binary audio message for session {}, but no Deepgram session is active.", session.getId());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
        log.info("WebSocket connection closed for session {} with status: {}", session.getId(), status);
        WebSocket deepgramWs = deepgramSessions.remove(session.getId());
        if (deepgramWs != null) {
            try {
                // Send an empty JSON message to close the stream gracefully in Deepgram
                deepgramWs.sendText("{\"type\": \"CloseStream\"}", true);
                deepgramWs.sendClose(WebSocket.NORMAL_CLOSURE, "Client disconnected");
            } catch (Exception e) {
                log.error("Error closing Deepgram WebSocket: {}", e.getMessage());
            }
        }
    }
}
