# Tasks feature boundary

Task draft creation and eligible Created-task editing use the real staging,
task-save and protected file APIs. `TaskEditor` keeps STAGED uploads distinct
from saved attachments. New tasks link selected saved order lines only when their
order is partially or fully paid; unpaid and refunded orders are excluded. Application
options and files are saved against each line, with at least one design file and
at most ten files across the task. Older task-wide options and files remain
readable and editable while the task is Created.
Saved item files display and download as `itemName[-width][-length].extension`
from the linked order-line snapshot; the original upload name remains available
to the server for provenance. Historical task-wide files keep their old names.
`TaskQueue` opens on tasks created in the last seven Riyadh calendar days in
every state except Completed. Search, six state choices, four date presets and
technician personal filtering remain in a collapsed filter card;
`TaskDetail` shows saved specifications, assignee, times, options and protected
downloads. START/COMPLETE/FAIL buttons appear only from backend action hints and
submit stable idempotency commands. Payment and post-start proof-upload
controls are outside this feature. Production host/staff acceptance remains a
separate release gate.
