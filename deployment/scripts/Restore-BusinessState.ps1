# Read-only current-schema relationship checks. Historical actors/labels are
# retained; tombstones deliberately have no FK to a task that may be deleted.
function Assert-RowadRestoredBusinessState {
    param([Parameter(Mandatory)] [scriptblock] $Query)
    $sql = @'
WITH documents AS (
 SELECT 'INVOICE' AS kind,id,order_id,number,number_value,issued_by,issued_at,snapshot_json,
        snapshot_html,template_version,logo_asset_id,logo_version,pdf_bytes,pdf_sha256,
        render_state,rendered_at,NULL::uuid AS payment_id
 FROM invoice
 UNION ALL
 SELECT 'RECEIPT',id,order_id,number,number_value,issued_by,issued_at,snapshot_json,snapshot_html,
        template_version,logo_asset_id,logo_version,pdf_bytes,pdf_sha256,
        render_state,rendered_at,payment_id FROM receipt
), bad_documents AS (
 SELECT d.id FROM documents d
 LEFT JOIN sales_order o ON o.id=d.order_id
 LEFT JOIN app_user actor ON actor.id=d.issued_by
 LEFT JOIN order_payment p ON p.id=d.payment_id
 LEFT JOIN brand_asset logo ON logo.id=d.logo_asset_id AND logo.asset_version=d.logo_version
 WHERE o.id IS NULL OR actor.id IS NULL OR d.issued_at IS NULL
 OR d.snapshot_json IS NULL OR jsonb_typeof(d.snapshot_json) IS DISTINCT FROM 'object'
 OR d.snapshot_json->>'schemaVersion' IS DISTINCT FROM '1'
 OR d.snapshot_json->>'documentType' IS DISTINCT FROM d.kind
 OR d.snapshot_json->>'number' IS DISTINCT FROM d.number
 OR d.snapshot_json->>'issuedBy' IS DISTINCT FROM d.issued_by::text
 OR (d.snapshot_json->>'issuedAt')::timestamptz IS DISTINCT FROM d.issued_at
 OR d.snapshot_json#>>'{order,id}' IS DISTINCT FROM d.order_id::text
 OR d.snapshot_json#>>'{order,number}' IS DISTINCT FROM lpad(o.number_value::text,8,'0')
 OR (d.snapshot_json#>>'{order,createdAt}')::timestamptz IS DISTINCT FROM o.created_at
 OR jsonb_typeof(d.snapshot_json#>'{order,buyer}') IS DISTINCT FROM 'object'
 OR d.snapshot_json#>>'{order,buyer,name}' IS DISTINCT FROM o.customer_name
 OR d.snapshot_json#>>'{order,buyer,phone}' IS DISTINCT FROM o.customer_phone
 OR d.snapshot_json#>>'{order,buyer,vatNumber}' IS DISTINCT FROM o.buyer_vat_number
 OR d.snapshot_json#>>'{order,buyer,address}' IS DISTINCT FROM o.buyer_address
 -- Earlier retained payloads predate COMPANY identity fields. Validate them
 -- whenever recorded; current installment templates must include them.
 OR ((d.snapshot_json#>'{order,buyer}') ? 'billingType' AND
     d.snapshot_json#>>'{order,buyer,billingType}' IS DISTINCT FROM o.billing_type)
 OR ((d.snapshot_json#>'{order,buyer}') ? 'idType' AND
     d.snapshot_json#>>'{order,buyer,idType}' IS DISTINCT FROM o.buyer_id_type)
 OR ((d.snapshot_json#>'{order,buyer}') ? 'idNumber' AND
     d.snapshot_json#>>'{order,buyer,idNumber}' IS DISTINCT FROM o.buyer_id_number)
 OR (d.template_version IN ('installment-receipt-v1','tax-invoice-preview-v3') AND
     NOT (d.snapshot_json#>'{order,buyer}') ?& ARRAY['billingType','idType','idNumber'])
 OR (d.snapshot_json#>>'{order,totals,beforeDiscount}')::numeric IS DISTINCT FROM o.total_before_discount
 OR (d.snapshot_json#>>'{order,totals,discount}')::numeric IS DISTINCT FROM o.discount_amount
 OR (d.snapshot_json#>>'{order,totals,net}')::numeric IS DISTINCT FROM o.net_amount
 OR (d.snapshot_json#>>'{order,totals,vat}')::numeric IS DISTINCT FROM o.vat_amount
 OR (d.snapshot_json#>>'{order,totals,gross}')::numeric IS DISTINCT FROM o.gross_total
 OR jsonb_typeof(d.snapshot_json->'company') IS DISTINCT FROM 'object'
 OR d.snapshot_html IS NULL OR btrim(d.snapshot_html)='' OR d.template_version IS NULL OR btrim(d.template_version)=''
 OR d.snapshot_json#>>'{assets,templateVersion}' IS DISTINCT FROM d.template_version
 OR d.snapshot_json#>>'{assets,logoAssetId}' IS DISTINCT FROM d.logo_asset_id::text
 OR d.snapshot_json#>>'{assets,logoVersion}' IS DISTINCT FROM d.logo_version::text
 OR (d.logo_asset_id IS NULL)<>(d.logo_version IS NULL)
 OR (d.logo_asset_id IS NOT NULL AND (logo.id IS NULL
     OR d.snapshot_json#>>'{assets,logoSha256}' IS DISTINCT FROM logo.checksum_sha256
     OR logo.checksum_sha256 IS DISTINCT FROM encode(sha256(logo.image_data),'hex')))
 OR jsonb_typeof(d.snapshot_json#>'{order,lines}') IS DISTINCT FROM 'array'
 OR NOT EXISTS (SELECT 1 FROM order_line l WHERE l.order_id=d.order_id)
 OR (SELECT count(*) FROM jsonb_array_elements(CASE WHEN jsonb_typeof(d.snapshot_json#>'{order,lines}')='array'
        THEN d.snapshot_json#>'{order,lines}' ELSE '[]'::jsonb END))
      <> (SELECT count(*) FROM order_line l WHERE l.order_id=d.order_id)
 OR EXISTS (SELECT 1 FROM jsonb_array_elements(CASE WHEN jsonb_typeof(d.snapshot_json#>'{order,lines}')='array'
        THEN d.snapshot_json#>'{order,lines}' ELSE '[]'::jsonb END) item
     LEFT JOIN order_line l ON l.order_id=d.order_id AND l.position=(item->>'position')::int
     WHERE l.id IS NULL OR item->>'catalogItemId' IS DISTINCT FROM l.catalog_item_id::text
        OR item->>'nameAr' IS DISTINCT FROM l.name_snapshot
        OR item->>'categoryCode' IS DISTINCT FROM l.category_code_snapshot
        OR item->>'categoryNameAr' IS DISTINCT FROM l.category_name_snapshot
        OR item->>'kind' IS DISTINCT FROM l.kind_snapshot
        OR item->>'unit' IS DISTINCT FROM l.unit_snapshot
        OR (item->>'quantity')::numeric IS DISTINCT FROM l.quantity
        OR (item->>'catalogUnitGross')::numeric IS DISTINCT FROM l.catalog_price_gross_snapshot
        OR (item->>'appliedUnitGross')::numeric IS DISTINCT FROM l.applied_unit_price_gross
        OR (item->>'grossBeforeDiscount')::numeric IS DISTINCT FROM l.gross_before_discount
        OR (item->>'discountAmount')::numeric IS DISTINCT FROM l.discount_amount
        OR (item->>'vatRatePercent')::int IS DISTINCT FROM l.vat_rate_pct
        OR (item->>'netAmount')::numeric IS DISTINCT FROM l.net_amount
        OR (item->>'vatAmount')::numeric IS DISTINCT FROM l.vat_amount
        OR (item->>'grossAfterDiscount')::numeric IS DISTINCT FROM l.gross_after_discount)
 OR (SELECT count(DISTINCT item->>'position') FROM jsonb_array_elements(CASE WHEN jsonb_typeof(d.snapshot_json#>'{order,lines}')='array'
        THEN d.snapshot_json#>'{order,lines}' ELSE '[]'::jsonb END) item)
      <> (SELECT count(*) FROM order_line l WHERE l.order_id=d.order_id)
 OR d.render_state IS NULL OR d.render_state NOT IN ('PENDING','READY','FAILED')
 OR (d.render_state='READY' AND (d.pdf_bytes IS NULL OR octet_length(d.pdf_bytes) NOT BETWEEN 1 AND 10000000
       OR d.pdf_sha256 IS DISTINCT FROM encode(sha256(d.pdf_bytes),'hex') OR d.rendered_at IS NULL))
 OR (d.render_state IN ('PENDING','FAILED') AND (d.pdf_bytes IS NOT NULL OR d.pdf_sha256 IS NOT NULL OR d.rendered_at IS NOT NULL))
 OR (d.kind='INVOICE' AND o.invoice_id IS DISTINCT FROM d.id)
 OR (d.kind='RECEIPT' AND (p.id IS NULL OR p.order_id IS DISTINCT FROM d.order_id
       OR p.confirmed_by IS DISTINCT FROM d.issued_by
       OR d.snapshot_json->>'paymentId' IS DISTINCT FROM d.payment_id::text
       OR (d.snapshot_json->>'paidNet')::numeric IS DISTINCT FROM p.net_amount
       OR (d.snapshot_json->>'paidVat')::numeric IS DISTINCT FROM p.vat_amount
       OR (d.snapshot_json->>'paidGross')::numeric IS DISTINCT FROM p.gross_amount
       OR d.snapshot_json->>'invoiceIdAtPayment' IS DISTINCT FROM
          (SELECT r.invoice_id::text FROM receipt r WHERE r.id=d.id)
       OR d.snapshot_json->>'invoiceNumberAtPayment' IS DISTINCT FROM
          (SELECT i.number FROM receipt r JOIN invoice i ON i.id=r.invoice_id WHERE r.id=d.id)
       OR (d.snapshot_json ? 'totalPaid' AND ((d.snapshot_json->>'totalPaid')::numeric<p.gross_amount
            OR (d.snapshot_json->>'totalPaid')::numeric>o.gross_total
            OR (d.snapshot_json->>'totalPaid')::numeric IS DISTINCT FROM
               (SELECT sum(previous.gross_amount) FROM order_payment previous JOIN receipt original ON original.payment_id=previous.id
                WHERE previous.order_id=d.order_id AND original.number_value<=d.number_value)
            OR (d.snapshot_json->>'remainingBalance')::numeric IS DISTINCT FROM
               o.gross_total-(d.snapshot_json->>'totalPaid')::numeric))
       OR (d.template_version IN ('installment-receipt-v1','tax-invoice-preview-v3') AND
            (NOT d.snapshot_json ? 'totalPaid' OR NOT d.snapshot_json ? 'remainingBalance'
             OR d.snapshot_json->>'paymentDocumentKind' IS DISTINCT FROM
                CASE WHEN d.template_version='installment-receipt-v1' THEN 'INSTALLMENT_RECEIPT' ELSE 'FULL_INVOICE' END
             OR (d.template_version='installment-receipt-v1' AND (d.snapshot_json->>'remainingBalance')::numeric<=0)
             OR (d.template_version='tax-invoice-preview-v3' AND (d.snapshot_json->>'remainingBalance')::numeric<>0)))))
)
SELECT json_build_object(
'complaints', (SELECT count(*) FROM complaint c LEFT JOIN app_user submitter ON submitter.id=c.submitted_by
 LEFT JOIN app_user decider ON decider.id=c.decided_by
 WHERE submitter.id IS NULL OR c.anonymous IS NULL OR c.created_at IS NULL
 OR c.type_code IS NULL OR c.type_code NOT IN ('ORDER_SERVICE','PRINT_QUALITY','DESIGN','DELAY','BILLING','PAYMENT','DELIVERY_INSTALLATION','STAFF_CONDUCT','SYSTEM','OTHER')
 OR c.title IS NULL OR btrim(c.title)='' OR c.body IS NULL OR btrim(c.body)=''
 OR c.status IS NULL OR c.status NOT IN ('PENDING','ACCEPTED','REJECTED') OR c.version IS NULL OR c.version<0
 OR (c.status='PENDING' AND (c.decision_reply IS NOT NULL OR c.decided_by IS NOT NULL OR c.decided_at IS NOT NULL))
 OR (c.status IN ('ACCEPTED','REJECTED') AND (c.decision_reply IS NULL OR btrim(c.decision_reply)=''
     OR decider.id IS NULL OR c.decided_at IS NULL OR c.decided_at<c.created_at))),
'complaintFiles', (SELECT count(*) FROM complaint_attachment a LEFT JOIN complaint c ON c.id=a.complaint_id
 LEFT JOIN file_object f ON f.id=a.file_id
 WHERE c.id IS NULL OR f.id IS NULL OR a.submitted_by IS DISTINCT FROM c.submitted_by
 OR a.submitted_by IS DISTINCT FROM f.uploader_id OR a.position IS NULL OR a.position NOT BETWEEN 1 AND 10
 OR f.byte_size IS NULL OR f.byte_size NOT BETWEEN 1 AND 100000000 OR f.sha256 IS NULL OR f.sha256 !~ '^[a-f0-9]{64}$'
 OR (SELECT count(*) FROM complaint_attachment x WHERE x.file_id=a.file_id)<>1
 OR (SELECT count(*) FROM complaint_attachment x WHERE x.complaint_id=a.complaint_id AND x.position=a.position)<>1),
'taskClaims', (SELECT count(*) FROM task_order_line link LEFT JOIN production_task t ON t.id=link.task_id
 LEFT JOIN order_line l ON l.id=link.order_line_id LEFT JOIN sales_order o ON o.id=l.order_id
 LEFT JOIN task_order_line_claim claim ON claim.order_line_id=link.order_line_id
 WHERE t.id IS NULL OR l.id IS NULL OR o.id IS NULL OR t.created_by IS DISTINCT FROM o.created_by
 OR o.status IS NULL OR o.status NOT IN ('PARTIALLY_PAID','PAID','REFUNDED')
 OR claim.first_task_id IS DISTINCT FROM link.task_id OR link.position IS NULL OR link.position NOT BETWEEN 1 AND 100
 OR t.delivery_hours IS NULL OR t.delivery_hours NOT BETWEEN 1 AND 8760
 OR t.delivery_deadline_at IS DISTINCT FROM t.created_at+make_interval(hours=>t.delivery_hours)
 OR (SELECT count(*) FROM task_order_line x WHERE x.order_line_id=link.order_line_id)<>1
 OR (SELECT count(*) FROM task_order_line x WHERE x.task_id=link.task_id AND x.position=link.position)<>1
 OR EXISTS (SELECT 1 FROM task_order_line x JOIN order_line xl ON xl.id=x.order_line_id WHERE x.task_id=link.task_id AND xl.order_id<>l.order_id))
 + (SELECT count(*) FROM task_order_line_claim claim LEFT JOIN order_line l ON l.id=claim.order_line_id
 WHERE l.id IS NULL OR claim.first_task_id IS NULL
 OR (EXISTS (SELECT 1 FROM production_task t WHERE t.id=claim.first_task_id)
     AND NOT EXISTS (SELECT 1 FROM task_order_line link WHERE link.task_id=claim.first_task_id AND link.order_line_id=claim.order_line_id))),
'taskResources', (SELECT count(*) FROM task_attachment a WHERE a.order_line_id IS NOT NULL AND NOT EXISTS
 (SELECT 1 FROM task_order_line l WHERE l.task_id=a.task_id AND l.order_line_id=a.order_line_id))
 + (SELECT count(*) FROM task_line_application_option x LEFT JOIN task_order_line l ON l.task_id=x.task_id AND l.order_line_id=x.order_line_id
 LEFT JOIN application_option opt ON opt.code=x.option_code WHERE l.task_id IS NULL OR opt.code IS NULL OR x.label_snapshot IS NULL OR btrim(x.label_snapshot)=''),
'documents', (SELECT count(*) FROM bad_documents)
 + (SELECT count(*) FROM sales_order o WHERE o.invoice_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM invoice i WHERE i.id=o.invoice_id AND i.order_id=o.id))
 + (SELECT count(*) FROM receipt r WHERE r.invoice_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM invoice i WHERE i.id=r.invoice_id AND i.order_id=r.order_id)),
'priceReviews', (SELECT count(*) FROM sales_order o LEFT JOIN app_user actor ON actor.id=o.reviewed_by
 WHERE o.manual_review_required IS NULL OR o.review_status IS NULL OR o.review_version IS NULL OR o.review_version<0
 OR (NOT o.manual_review_required AND o.review_status<>'NONE')
 OR (o.manual_review_required AND o.review_status NOT IN ('PENDING','INVESTIGATING','ACCEPTED'))
 OR ((o.pricing_mode='MANUAL' OR EXISTS (SELECT 1 FROM order_line l WHERE l.order_id=o.id AND l.manual_price_used)) AND NOT o.manual_review_required)
 OR (o.review_status IN ('NONE','PENDING') AND (o.review_note IS NOT NULL OR o.reviewed_by IS NOT NULL OR o.reviewed_at IS NOT NULL))
 OR (o.review_status IN ('INVESTIGATING','ACCEPTED') AND (actor.id IS NULL OR o.reviewed_at IS NULL
    OR NOT EXISTS (SELECT 1 FROM order_review_event e WHERE e.order_id=o.id AND e.actor_id=o.reviewed_by
      AND e.created_at=o.reviewed_at AND e.note IS NOT DISTINCT FROM o.review_note
      AND e.order_version=(SELECT max(x.order_version) FROM order_review_event x WHERE x.order_id=o.id)
      AND e.action=CASE WHEN o.review_status='ACCEPTED' THEN 'ACCEPT' ELSE 'INVESTIGATE' END)))
 OR (o.review_status IN ('NONE','PENDING') AND EXISTS (SELECT 1 FROM order_review_event e WHERE e.order_id=o.id)
     AND NOT EXISTS (SELECT 1 FROM order_review_event e WHERE e.order_id=o.id AND e.action='RESET'
       AND e.order_version=(SELECT max(x.order_version) FROM order_review_event x WHERE x.order_id=o.id))))
 + (SELECT count(*) FROM order_review_event e LEFT JOIN sales_order o ON o.id=e.order_id LEFT JOIN app_user actor ON actor.id=e.actor_id
 WHERE o.id IS NULL OR actor.id IS NULL OR e.action IS NULL OR e.action NOT IN ('ACCEPT','INVESTIGATE','RESET')
 OR e.created_at IS NULL OR e.order_version IS NULL OR e.order_version<0 OR e.order_version>o.version
 OR (e.action='INVESTIGATE' AND (e.note IS NULL OR btrim(e.note)=''))),
'managers', CASE WHEN NOT EXISTS (SELECT 1 FROM app_role r WHERE r.code='SYSTEM_MANAGER' AND r.protected
    AND EXISTS (SELECT 1 FROM role_permission p WHERE p.role_id=r.id AND p.permission_key='users.manage')
    AND EXISTS (SELECT 1 FROM role_permission p WHERE p.role_id=r.id AND p.permission_key='roles.manage')) THEN 1
 WHEN EXISTS (SELECT 1 FROM app_user u JOIN user_role ur ON ur.user_id=u.id JOIN app_role r ON r.id=ur.role_id
    WHERE u.active AND r.code='SYSTEM_MANAGER' AND r.protected) THEN 0
 WHEN NOT EXISTS (SELECT 1 FROM app_user) AND EXISTS (SELECT 1 FROM manager_bootstrap WHERE singleton_id=1 AND consumed_at IS NULL AND manager_user_id IS NULL)
    AND NOT EXISTS (SELECT 1 FROM sales_order) AND NOT EXISTS (SELECT 1 FROM production_task)
    AND NOT EXISTS (SELECT 1 FROM complaint) AND NOT EXISTS (SELECT 1 FROM invoice) AND NOT EXISTS (SELECT 1 FROM receipt)
    THEN 0 ELSE 1 END
)::text
'@
    $raw = & $Query $sql
    $facts = $raw | ConvertFrom-Json -AsHashtable
    $keys = @('complaints','complaintFiles','taskClaims','taskResources','documents','priceReviews','managers')
    if ($facts.Count -ne $keys.Count) { throw 'Restored business-state verification returned invalid facts.' }
    $bad = [Collections.Generic.List[string]]::new()
    foreach ($key in $keys) {
        if (-not $facts.ContainsKey($key) -or [string]$facts[$key] -notmatch '^[0-9]+$') { throw 'Restored business-state facts are incomplete.' }
        if ([long]$facts[$key] -ne 0) { $bad.Add("$key=$($facts[$key])") }
    }
    if ($bad.Count) { throw ('Restored business-state invariants failed: '+($bad -join ', ')) }
    return $facts
}
