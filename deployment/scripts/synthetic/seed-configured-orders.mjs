import { chromium } from '../../../tests/e2e/node_modules/playwright/index.mjs';

const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ ignoreHTTPSErrors: true });
const page = await context.newPage();
try {
  await page.goto('https://localhost:8443/');
  await page.getByLabel('اسم المستخدم').fill('syn26_sales_b');
  await page.getByLabel('كلمة المرور', { exact: true }).fill('Rowad-Test-2026!');
  await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
  await page.locator('.topbar__identity strong').waitFor({ timeout: 20000 });
  const result = await page.evaluate(async () => {
    const csrf = (await (await fetch('/api/v1/auth/csrf')).json()).token;
    const catalog = await (await fetch('/api/v1/catalog/items?page=0&size=100&status=active')).json();
    const find = code => {
      const item = catalog.items.find(x => x.sourceCode === code);
      if (!item) throw new Error(`Missing catalogue item ${code}`);
      return item;
    };
    const line = (code, quantity, count, length, width, label, discount, manual = null) => {
      const item = find(code);
      const option = label ? item.options.find(x => x.labelAr === label) : null;
      if (label && !option) throw new Error(`Missing option ${label}`);
      return { catalogItemId: item.id, catalogVersion: item.version, quantity,
        note: `بيانات اصطناعية: ${code}، تفاصيل المقاس والتشطيب`,
        configuration: { itemCount: count, lengthCm: length, widthCm: width,
          selectedOptionIds: option ? [option.id] : [], discountPercent: discount,
          manualUnitGross: manual } };
    };
    const scenarios = [
      { name: 'بيانات اصطناعية — أبعاد ومواصفات', phone: '0598110001',
        items: [line('AA01','12.000',2,'200.000','300.000','مع قص',5),
          line('AA34','4.500',3,'150.000',null,'هل الحرف البارز شعار',10),
          line('AA43','2.000',2,null,null,'مقاس وسط',0)] },
      { name: 'بيانات اصطناعية — سعر يدوي ومراجعة', phone: '0598110002',
        items: [line('AA58','2.000',2,null,null,null,0,'80.00')] },
      { name: 'بيانات اصطناعية — خصم عشرة بالمئة', phone: '0598110003',
        items: [line('AA01','3.000',1,'100.000','300.000',null,10)] },
    ];
    const created = [];
    for (let i = 0; i < scenarios.length; i++) {
      const scenario = scenarios[i];
      for (const item of scenario.items) {
        const { note: ignoredNote, ...previewItem } = item;
        const single = await fetch('/api/v1/orders/preview', { method: 'POST',
          headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrf },
          body: JSON.stringify({ pricingMode: 'CATALOG', discountPercent: 0, items: [previewItem] }) });
        if (single.status !== 200)
          throw new Error(`Single preview ${i}: ${single.status} ${await single.text()} request=${JSON.stringify(previewItem)}`);
      }
      const previewResponse = await fetch('/api/v1/orders/preview', { method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrf },
        body: JSON.stringify({ pricingMode: 'CATALOG', discountPercent: 0,
          items: scenario.items.map(({ note: ignoredNote, ...item }) => item) }) });
      const preview = await previewResponse.json();
      if (previewResponse.status !== 200)
        throw new Error(`Preview ${i}: ${previewResponse.status} ${JSON.stringify(preview)}`);
      const response = await fetch('/api/v1/orders', { method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrf,
          'Idempotency-Key': `synthetic-2026-configured-${i}` },
        body: JSON.stringify({ customerName: scenario.name, customerPhone: scenario.phone,
          pricingMode: 'CATALOG', discountPercent: 0, items: scenario.items }) });
      const order = await response.json();
      if (response.status !== 201)
        throw new Error(`Create ${i}: ${response.status} ${JSON.stringify(order)}`);
      const detail = await (await fetch(`/api/v1/orders/${order.id}`)).json();
      if (detail.grossTotal !== preview.grossTotal ||
          detail.manualReviewRequired !== (i === 1))
        throw new Error(`Persisted order mismatch ${i}: ${JSON.stringify(detail)}`);
      created.push({ id: order.id, name: scenario.name, gross: detail.grossTotal,
        manualReviewRequired: detail.manualReviewRequired,
        dimensions: detail.lines.map(x => ({ lengthCm: x.lengthCm, widthCm: x.widthCm })) });
    }
    return created;
  });
  console.log(JSON.stringify(result));
} finally { await browser.close(); }
