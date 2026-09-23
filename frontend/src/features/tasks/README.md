# Tasks feature boundary

Task draft creation and eligible Created-task editing use the real staging,
task-save and protected file APIs. `TaskEditor` keeps STAGED uploads distinct
from saved attachments and supports the seven live application options.
`TaskQueue` lists server-scoped tasks by state with technician personal filtering;
`TaskDetail` shows saved specifications, assignee, times, options and protected
downloads. START/COMPLETE/FAIL buttons appear only from backend action hints and
submit stable idempotency commands. No order, payment or post-start proof-upload
control belongs to this feature. Production host/staff acceptance remains a
separate release gate.
