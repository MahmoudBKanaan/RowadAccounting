package com.rowad.notifications;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.SessionActor;
import com.rowad.identity.SessionPolicy;
import com.rowad.identity.SessionRevocationService;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Bounded local SSE transport. It never exposes event payload JSON or business amounts. */
@RestController
@RequestMapping("/api/v1")
public final class EventStreamController {
    private static final int MAX_STREAMS = 64;
    private static final long HEARTBEAT_MS = 20_000;
    private final EventQueryService events;
    private final EventReplayService replay;
    private final EventRecipientPolicy recipients;
    private final AuthorizationPolicy authorization;
    private final SessionRevocationService revocations;
    private final SessionPolicy sessionPolicy;
    private final JdbcIndexedSessionRepository sessions;
    private final Map<UUID, Stream> streams = new ConcurrentHashMap<>();
    private final Semaphore availableStreams = new Semaphore(MAX_STREAMS);

    public EventStreamController(EventQueryService events, EventReplayService replay,
            EventRecipientPolicy recipients,
            AuthorizationPolicy authorization, SessionRevocationService revocations,
            SessionPolicy sessionPolicy, JdbcIndexedSessionRepository sessions) {
        this.events = events;
        this.replay = replay;
        this.recipients = recipients;
        this.authorization = authorization;
        this.revocations = revocations;
        this.sessionPolicy = sessionPolicy;
        this.sessions = sessions;
    }

    public record Notice(long eventId, String type, UUID entityId, long entityVersion) {}
    public record ReplayGap(String reason, long resumeAfter) {}
    public record Ready(long highWater) {}

    @GetMapping(path = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> open(HttpServletRequest request,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
            @RequestParam(value = "after", required = false) String after)
            throws IOException {
        AuthorizationPolicy.Actor user = authorization.currentActor();
        if (!user.has("orders.read.own") && !user.has("orders.read.all")
                && !user.has("tasks.read.own") && !user.has("tasks.read.all")) {
            throw new AccessDeniedException("ليست لديك صلاحية لعرض الإشعارات.");
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        SessionActor actor = (SessionActor) authentication.getPrincipal();
        var session = request.getSession(false);
        if (session == null || !sessionPolicy.isLive(sessions.findById(session.getId()))) {
            throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException(
                    "Rowad session expired");
        }
        EventReplayService.Position position = replay.position(
                lastEventId != null && !lastEventId.isBlank() ? lastEventId : after);
        if (!availableStreams.tryAcquire()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                    "عدد اتصالات التنبيهات النشطة مرتفع. حاول مجدداً.");
        }
        SseEmitter emitter = new SseEmitter(0L);
        Stream stream = new Stream(UUID.randomUUID(), emitter, actor, session.getId(),
                position.cursor());
        try {
            stream.cancellation = revocations.register(actor, () -> close(stream));
        } catch (IllegalStateException revoked) {
            close(stream);
            throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException(
                    "Rowad session revoked", revoked);
        } catch (RuntimeException failure) {
            close(stream);
            throw failure;
        }
        if (!stream.open.get()) {
            try { stream.cancellation.close(); }
            catch (Exception ignored) { /* already canceled */ }
            throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException(
                    "Rowad session revoked");
        }
        streams.put(stream.id, stream);
        if (!stream.open.get()) {
            streams.remove(stream.id, stream);
            throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException(
                    "Rowad session revoked");
        }
        emitter.onCompletion(() -> discard(stream));
        emitter.onTimeout(() -> discard(stream));
        emitter.onError(error -> discard(stream));
        try {
            if (position.gap()) {
                emitter.send(SseEmitter.event().name("replay-gap")
                        .data(new ReplayGap("RETENTION_EXPIRED", position.highWater())));
            }
            // No event ID here: a reconnect still starts at the last permitted notice.
            // Clients distinguish pre-connection replay from genuinely new
            // events; old delivery must never trigger a burst of sounds.
            emitter.send(SseEmitter.event().name("ready")
                    .data(new Ready(position.highWater())));
        } catch (IOException | RuntimeException failure) {
            discard(stream);
            throw failure;
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM).body(emitter);
    }

    @Scheduled(fixedDelayString = "${rowad.events.stream-poll-ms:500}",
            scheduler = "eventStreamScheduler")
    public void push() {
        for (Stream stream : streams.values()) {
            if (!stream.open.get()) continue;
            try {
                if (!sessionPolicy.isLive(sessions.findById(stream.sessionId))
                        || !revocations.isCurrent(stream.actor)) {
                    close(stream);
                    continue;
                }
                EventReplayService.Position position = replay.position(Long.toString(stream.cursor));
                if (position.gap()) {
                    stream.emitter.send(SseEmitter.event().name("replay-gap")
                            .data(new ReplayGap("RETENTION_EXPIRED", position.highWater())));
                    stream.cursor = position.cursor();
                    stream.lastSentAt = System.currentTimeMillis();
                }
                for (EventEnvelope event : events.after(stream.cursor)) {
                    if (!stream.open.get()) break;
                    // A grant can change between two events in the same batch.
                    if (!sessionPolicy.isLive(sessions.findById(stream.sessionId))
                            || !revocations.isCurrent(stream.actor)) {
                        close(stream);
                        break;
                    }
                    if (recipients.mayReceive(stream.actor.userId(), event)) {
                        if (!stream.open.get() || !revocations.isCurrent(stream.actor)
                                || !sessionPolicy.isLive(sessions.findById(stream.sessionId))) {
                            close(stream);
                            break;
                        }
                        stream.emitter.send(SseEmitter.event().id(Long.toString(event.eventId()))
                                .name("change")
                                .data(new Notice(event.eventId(), event.type(), event.entityId(),
                                        event.entityVersion())));
                        stream.lastSentAt = System.currentTimeMillis();
                    }
                    stream.cursor = event.eventId();
                }
                if (stream.open.get() && System.currentTimeMillis() - stream.lastSentAt >= HEARTBEAT_MS) {
                    stream.emitter.send(SseEmitter.event().comment("heartbeat"));
                    stream.lastSentAt = System.currentTimeMillis();
                }
            } catch (IOException failure) {
                discard(stream);
            } catch (Exception failure) {
                close(stream);
            }
        }
    }

    private void close(Stream stream) {
        if (!discard(stream)) return;
        try { stream.emitter.complete(); }
        catch (IllegalStateException ignored) { /* container already closed the async response */ }
    }

    private boolean discard(Stream stream) {
        if (!stream.open.compareAndSet(true, false)) return false;
        streams.remove(stream.id, stream);
        availableStreams.release();
        try { if (stream.cancellation != null) stream.cancellation.close(); }
        catch (Exception ignored) { /* deregistration is best-effort after closure */ }
        return true;
    }

    @PreDestroy
    void shutdown() {
        for (Stream stream : streams.values()) close(stream);
    }

    private static final class Stream {
        final UUID id;
        final SseEmitter emitter;
        final SessionActor actor;
        final String sessionId;
        final AtomicBoolean open = new AtomicBoolean(true);
        volatile long cursor;
        volatile long lastSentAt = System.currentTimeMillis();
        volatile AutoCloseable cancellation;

        Stream(UUID id, SseEmitter emitter, SessionActor actor, String sessionId, long cursor) {
            this.id = id;
            this.emitter = emitter;
            this.actor = actor;
            this.sessionId = sessionId;
            this.cursor = cursor;
        }
    }
}
