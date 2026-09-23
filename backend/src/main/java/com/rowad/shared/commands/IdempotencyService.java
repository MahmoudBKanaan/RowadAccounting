package com.rowad.shared.commands;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.operations.BusinessRuleException;
import com.rowad.operations.BusinessMutationInterceptor;
import com.rowad.shared.validation.CommandHeaders;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Claim, business effect and completed result commit atomically in one PostgreSQL transaction. */
@Service
public class IdempotencyService {
    private final JdbcTemplate jdbc;
    private final AuthorizationPolicy authorization;
    private final CanonicalRequestHasher hasher;
    private final ObjectMapper mapper;
    private final BusinessMutationInterceptor mutationBarrier;

    public IdempotencyService(JdbcTemplate jdbc, AuthorizationPolicy authorization,
            CanonicalRequestHasher hasher, ObjectMapper mapper,
            BusinessMutationInterceptor mutationBarrier) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.hasher = hasher;
        this.mapper = mapper;
        this.mutationBarrier = mutationBarrier;
    }

    /**
     * The callback must make only transaction-bound database changes, including durable events.
     * `reauthorize` runs on every attempt (including exact replay) before the key is examined.
     */
    @Transactional
    public CommandResult execute(CommandOperation operation, String rawKey, UUID targetId,
            Map<String, ?> normalizedRequest,
            Consumer<Actor> reauthorize, Supplier<CommandResult> businessCommand) {
        mutationBarrier.admit();
        Objects.requireNonNull(operation, "operation");
        if (operation.requiresTarget() != (targetId != null)) {
            throw new IllegalArgumentException("Command target does not match operation");
        }
        String key = CommandHeaders.idempotencyKey(rawKey);
        String requestHash = targetId == null
                ? hasher.sha256(Map.of("payload", normalizedRequest))
                : hasher.sha256(Map.of("targetId", targetId, "payload", normalizedRequest));
        Objects.requireNonNull(reauthorize, "reauthorize");
        Objects.requireNonNull(businessCommand, "businessCommand");
        Actor actor = authorization.currentActor();
        operation.requireMinimumGrant(authorization, actor);
        reauthorize.accept(actor);

        UUID recordId = UUID.randomUUID();
        int inserted = jdbc.update("INSERT INTO idempotency_record "
                + "(id, actor_user_id, operation, idempotency_key, request_hash) "
                + "VALUES (?, ?, ?, ?, ?) "
                + "ON CONFLICT (actor_user_id, operation, idempotency_key) DO NOTHING",
                recordId, actor.id(), operation.code(), key, requestHash);
        if (inserted == 0) {
            List<StoredResult> existing = jdbc.query(
                    "SELECT request_hash, state, resource_id, result_code, result_location, "
                    + "response_body::text AS response_json FROM idempotency_record "
                    + "WHERE actor_user_id = ? AND operation = ? AND idempotency_key = ? FOR UPDATE",
                    (row, index) -> new StoredResult(row.getString("request_hash"),
                            row.getString("state"), row.getObject("resource_id", UUID.class),
                            row.getObject("result_code", Integer.class), row.getString("result_location"),
                            row.getString("response_json")), actor.id(), operation.code(), key);
            if (existing.size() != 1) throw new IllegalStateException("Idempotency claim disappeared");
            StoredResult saved = existing.getFirst();
            if (!saved.hash().equals(requestHash)) {
                throw BusinessRuleException.conflict("IDEMPOTENCY_KEY_REUSED",
                        "استُخدم مفتاح الطلب نفسه لبيانات مختلفة.");
            }
            if (!saved.state().equals("COMPLETED") || saved.resourceId() == null
                    || saved.code() == null || saved.bodyJson() == null) {
                throw BusinessRuleException.conflict("COMMAND_IN_PROGRESS",
                        "هذا الطلب قيد المعالجة. حدّث الحالة قبل إعادة المحاولة.");
            }
            return new CommandResult(saved.code(), saved.resourceId(),
                    saved.location(), saved.bodyJson());
        }

        CommandResult outcome = Objects.requireNonNull(businessCommand.get(), "command result");
        if (!mapper.readTree(outcome.bodyJson()).isObject()) {
            throw new IllegalArgumentException("Command response must be a JSON object");
        }
        int completed = jdbc.update("UPDATE idempotency_record SET state = 'COMPLETED', "
                + "resource_id = ?, result_code = ?, result_location = ?, "
                + "response_body = CAST(? AS jsonb), completed_at = CURRENT_TIMESTAMP "
                + "WHERE id = ? AND state = 'IN_PROGRESS'",
                outcome.resourceId(), outcome.statusCode(), outcome.location(),
                outcome.bodyJson(), recordId);
        if (completed != 1) throw new IllegalStateException("Idempotency completion failed");
        String storedBody = jdbc.queryForObject(
                "SELECT response_body::text FROM idempotency_record WHERE id = ?",
                String.class, recordId);
        return new CommandResult(outcome.statusCode(), outcome.resourceId(),
                outcome.location(), Objects.requireNonNull(storedBody));
    }

    private record StoredResult(String hash, String state, UUID resourceId,
            Integer code, String location, String bodyJson) {}
}
