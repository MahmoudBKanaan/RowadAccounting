# Reporting feature boundary

The project owner resolved 00.02 in favor of delegated explicit report grants.
`ReportsPage.tsx` exposes the eight fixed report routes to accounts with
`reports.read`. Order register, current financial position, payment/refund
activity, employee sales, products/services, the internal VAT summary, task
overview and technician activity have real filtered reads and Arabic pages.
The product report sums matching saved lines and groups quantity by unit.
The VAT view requires an explicit issue or event date basis and labels its
values as internal operational data rather than a statutory return.
The unified page uses URL filters, shared Arabic filter/table components,
summary cards and labelled charts backed only by authorized report responses.
Each report can send its current validated filters and explicit date basis to
the durable report-job API when the account has `reports.export`. The Arabic
control shows queue/render progress, keeps the captured filter and data time
visible, and downloads the resulting PDF or multipart ZIP through a fresh
authorized request. Expired output requires an explicit new export request;
report downloads never issue an invoice or alter payment data.
