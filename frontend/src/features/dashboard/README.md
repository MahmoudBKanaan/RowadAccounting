# Dashboard

The main page fetches the current user's dashboard from `/api/v1/dashboard` and
shows six chosen metrics instead of a welcome card. Account settings lets the
user choose six of the metrics allowed by current order and task read grants.
Saved preferences are versioned and revalidated on every read and write, so a
later permission removal does not reveal a saved metric.

The backend computes 15 metrics from SQL aggregates. `orders.read.all` and
`tasks.read.all` allow all records in the respective domain. An `.own` grant
limits that domain to `created_by = current user`; a user without either grant
receives no metrics from that domain. A technician with task access receives
task metrics only. Monthly sales include orders both created and paid between
the first day of the current month in Riyadh and the current instant, with
currently refunded orders excluded. Money is transferred as exact decimal text.
