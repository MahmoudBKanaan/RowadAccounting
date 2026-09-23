package com.rowad.tasks;

import com.rowad.identity.AuthorizationPolicy.Actor;
import com.rowad.identity.PolicyDecision;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** No role union can bypass creator, assignee or task-state checks. */
@Component
public class TaskPolicy {
    public enum Action { UPDATE, DELETE, START, COMPLETE, FAIL }
    public record Facts(UUID id, UUID createdBy, TaskStatus status, UUID assignedTechnicianId,
            long version) {
        public static Facts of(ProductionTask task) {
            return new Facts(task.getId(), task.getCreatedBy(), task.getStatus(),
                    task.getAssignedTechnicianId(), task.getVersion());
        }
    }

    public List<PolicyDecision> availableActions(Actor actor, Facts task) {
        return Arrays.stream(Action.values()).map(action -> decide(actor, task, action, task.version()))
                .toList();
    }

    public PolicyDecision decide(Actor actor, Facts task, Action action, long expectedVersion) {
        String name = action.name();
        String grant = switch (action) {
            case UPDATE -> "tasks.update.own";
            case DELETE -> "tasks.delete.own";
            case START -> "tasks.start";
            case COMPLETE -> "tasks.complete.assigned";
            case FAIL -> "tasks.fail.assigned";
        };
        if (!actor.has(grant)) {
            return PolicyDecision.forbidden(name, "ليست لديك صلاحية لتنفيذ هذا الإجراء.");
        }
        if ((action == Action.UPDATE || action == Action.DELETE)
                && !actor.id().equals(task.createdBy())) {
            return PolicyDecision.forbidden(name, "يمكن لمنشئ المهمة فقط تعديلها أو حذفها.");
        }
        if ((action == Action.COMPLETE || action == Action.FAIL)
                && !actor.id().equals(task.assignedTechnicianId())) {
            return PolicyDecision.forbidden(name, "هذا الإجراء متاح للفني المسندة إليه المهمة فقط.");
        }
        if (action == Action.START) {
            if (task.status() != TaskStatus.CREATED || task.assignedTechnicianId() != null) {
                return PolicyDecision.conflict(name,
                        "بدأ فني آخر تنفيذ هذه المهمة. حدّث الصفحة للاطلاع على حالة المهمة.");
            }
        } else if (action == Action.COMPLETE || action == Action.FAIL) {
            if (task.status() != TaskStatus.IN_PROGRESS) {
                return PolicyDecision.conflict(name, "المهمة ليست قيد التنفيذ.");
            }
        } else if (task.status() != TaskStatus.CREATED) {
            return PolicyDecision.conflict(name, "لا يمكن تعديل المهمة أو حذفها بعد بدء التنفيذ.");
        }
        if (task.version() != expectedVersion) {
            return PolicyDecision.conflict(name, "تغيرت المهمة منذ فتحها. حدّث الصفحة وحاول مجدداً.");
        }
        return PolicyDecision.allowed(name);
    }

    public void require(Actor actor, Facts lockedTask, Action action, long expectedVersion) {
        decide(actor, lockedTask, action, expectedVersion).enforce();
    }
}
