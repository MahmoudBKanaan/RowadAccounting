# Dashboard and pending routes

`DashboardPage.tsx` uses the authenticated effective-grant response to show
permitted navigation only. It does not fetch unfinished order, task, payment,
report or operations APIs or invent counts/amounts. `PendingScreen` is an
explicitly non-operational placeholder for order/task pages.
`PolicyBlockedScreen` leaves catalog management and company settings blocked
until their authorization rules are resolved. Reports and operations now have
separately recorded owner decisions. These frontend
gates never replace backend authorization or object-scope enforcement.
