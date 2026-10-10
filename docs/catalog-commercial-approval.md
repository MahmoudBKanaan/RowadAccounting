# Catalog commercial approval package — instruction 49

**Approval PENDING. No commercial configuration has been applied.**

The executed V1–V46 fresh database contains 88 items: 30 V11 inactive/unpriced historical starters and 58 V22 active/priced AA01–AA58 items. Every seed field and all later options were compared with the SQL sources. This is a migration baseline, not owner approval.

The read-only current development export contains 89 items, 19 categories and 50 options. It is from `rowad-dev-db-1 / rowad_dev`, not an approved production target. Its Flyway history has 48 versions; the frozen source has 46. Additional V47 `single_system_manager_account` and V48 `user_action_audit` are not adopted into this release. Confirm this database's lineage before selecting commercial values.

Match records by stable UUID/source code, not similar Arabic names. Prices below are VAT-inclusive SAR; production-hour metadata is not a delivery promise. Do not activate the historical starter duplicates automatically.

## Complete item reconciliation

| Code | Stable item UUID | Current name | Fresh exact unit / gross / active | Current exact unit / gross / active | Current category / state | Current version |
| --- | --- | --- | --- | --- | --- | --- |
| AA01 | 114fe9c2-d8d0-5afd-88fd-6b2abde8aba2 | ستكر | المتر المربع / 70.00 / ACTIVE | المتر المربع / 70.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA02 | 6ec9906c-615b-5e1a-91d8-7e9a6fdeaee7 | بنر | المتر المربع / 70.00 / ACTIVE | المتر المربع / 70.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA03 | 540a2d86-f13a-5ce0-b031-4dde5e195477 | كانفس | المتر المربع / 100.00 / ACTIVE | المتر المربع / 100.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA04 | 7c0be92c-82ee-541f-b842-36d796befbdb | ملابس | القطعة / 35.00 / ACTIVE | القطعة / 35.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA05 | 6468da56-15f8-5d4d-a73c-d2546eb0b2f2 | ملابس DTF | القطعة / 50.00 / ACTIVE | القطعة / 50.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA06 | 01df52ea-d488-5b34-aa85-f2166e59cf66 | ختم | القطعة / 90.00 / ACTIVE | القطعة / 90.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA07 | 72d0f368-94ff-5077-afb0-2da0212fc60c | ستكر مثقب | المتر المربع / 100.00 / ACTIVE | المتر المربع / 100.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA08 | b8a23a78-6d41-5cce-8912-6025695be4c2 | فلم أبيض | المتر المربع / 100.00 / ACTIVE | المتر المربع / 100.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA09 | 35ebe5cb-edc9-50c8-9d18-2e9e957f50d0 | طاقية | القطعة / 25.00 / ACTIVE | القطعة / 25.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA10 | e93b2c71-4ff1-5786-ab7c-b279144102ef | اكواب | القطعة / 25.00 / ACTIVE | القطعة / 25.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA11 | 01b69774-d116-54c1-90b6-82082f6aeff5 | ميدالية | القطعة / 50.00 / ACTIVE | القطعة / 50.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA12 | df4a7601-ac63-54ec-8bf6-c040b828714c | وشاح | القطعة / 40.00 / ACTIVE | القطعة / 40.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA13 | a01d23e9-3371-5793-8194-a6f365aa95c5 | أكياس | القطعة / 30.00 / ACTIVE | القطعة / 30.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA14 | 92ea8142-b69f-509d-b972-46a362869662 | بطاقات بلاستيك | القطعة / 30.00 / ACTIVE | القطعة / 30.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA15 | bc09ee7e-b5a9-5b05-b1cf-796841d32e8d | مجلد مدرسي | القطعة / 60.00 / ACTIVE | القطعة / 60.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA16 | 89fb13bf-895d-5b1b-8b43-f0bff20287c2 | رول أب | القطعة / 180.00 / ACTIVE | القطعة / 180.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA17 | 6cbcb473-6f6f-5913-ad27-8db529e312db | تغليف فاخر | القطعة / 80.00 / ACTIVE | القطعة / 80.00 / ACTIVE | WORKBOOK_01 / ACTIVE | 0 |
| AA18 | b08668bd-7706-54da-862d-5f748ef679ab | لوحة فلين | المتر المربع / 120.00 / ACTIVE | المتر المربع / 120.00 / ACTIVE | WORKBOOK_02 / ACTIVE | 0 |
| AA19 | e28447df-5cd5-5240-b47b-e0aa845556ce | لوحة كريليك | المتر المربع / 450.00 / ACTIVE | المتر المربع / 450.00 / ACTIVE | WORKBOOK_02 / ACTIVE | 0 |
| AA20 | 62826ba2-006d-505b-8156-fbdd0f65830c | لوحة كانفس | المتر المربع / 100.00 / ACTIVE | المتر المربع / 100.00 / ACTIVE | WORKBOOK_02 / ACTIVE | 0 |
| AA21 | f5ee2b27-e002-5ce8-9e73-be9083b61979 | لوحة فوركس | المتر المربع / 140.00 / ACTIVE | المتر المربع / 140.00 / ACTIVE | WORKBOOK_02 / ACTIVE | 0 |
| AA22 | 6f0a0b7a-2015-5d47-ac2e-1accf8fadbad | لوحة بنر | المتر المربع / 140.00 / ACTIVE | المتر المربع / 140.00 / ACTIVE | WORKBOOK_02 / ACTIVE | 0 |
| AA23 | ae4b0ecc-af6a-55e5-8409-e3330e68bcde | بروش اكريليك | القطعة / 30.00 / ACTIVE | القطعة / 30.00 / ACTIVE | WORKBOOK_03 / ACTIVE | 0 |
| AA24 | 5e344c51-a68c-5541-bcd2-81a7cf7216c0 | بروش معدني | القطعة / 40.00 / ACTIVE | القطعة / 40.00 / ACTIVE | WORKBOOK_03 / ACTIVE | 0 |
| AA25 | 2231bb93-242c-5f3c-ad02-3471841e9c11 | بروش دائري | القطعة / 30.00 / ACTIVE | القطعة / 30.00 / ACTIVE | WORKBOOK_03 / ACTIVE | 0 |
| AA26 | 7091d889-503f-546c-86eb-9661975a5272 | صنوق فليكس | المتر المربع / 180.00 / ACTIVE | المتر المربع / 180.00 / ACTIVE | WORKBOOK_04 / ACTIVE | 0 |
| AA27 | 5d2e79e3-fe9a-530d-bafe-4c0f47850cca | صنوق أكريليك | المتر المربع / 600.00 / ACTIVE | المتر المربع / 600.00 / ACTIVE | WORKBOOK_04 / ACTIVE | 0 |
| AA28 | 450f11e4-0729-57b9-893f-e406b8206b8b | صندوق كلادينج | المتر المربع / 1200.00 / ACTIVE | المتر المربع / 1200.00 / ACTIVE | WORKBOOK_04 / ACTIVE | 0 |
| AA29 | 35083db6-0eec-5c42-bd98-4c7ba35c3195 | كرت شخصي | القطعة / 200.00 / ACTIVE | القطعة / 200.00 / ACTIVE | WORKBOOK_05 / ACTIVE | 0 |
| AA30 | 6611edae-9deb-5081-bfa3-46d6aae012b0 | بروشور | القطعة / 450.00 / ACTIVE | القطعة / 450.00 / ACTIVE | WORKBOOK_05 / ACTIVE | 0 |
| AA31 | c4ce3d18-d572-59c5-9137-614bbc14bf87 | كرت ورقي | المتر المربع / 150.00 / ACTIVE | المتر المربع / 150.00 / ACTIVE | WORKBOOK_05 / ACTIVE | 0 |
| AA32 | fe1245e7-7822-5f47-a2c5-9be113171dff | مغلف ورقي | القطعة / 5.00 / ACTIVE | القطعة / 5.00 / ACTIVE | WORKBOOK_05 / ACTIVE | 0 |
| AA33 | b12817e9-a90a-5efb-ac24-d72f8d17a8ef | مجلة | القطعة / 5.00 / ACTIVE | القطعة / 5.00 / ACTIVE | WORKBOOK_05 / ACTIVE | 0 |
| AA34 | f5cdde1e-0774-5c75-aac5-9a30f429474c | ستيل فضي | المتر الطولي / 750.00 / ACTIVE | المتر الطولي / 750.00 / ACTIVE | WORKBOOK_06 / ACTIVE | 0 |
| AA35 | 0244ef93-eae7-50ef-9850-10d0cf4bb280 | PVC | المتر الطولي / 450.00 / ACTIVE | المتر الطولي / 450.00 / ACTIVE | WORKBOOK_06 / ACTIVE | 0 |
| AA36 | 13a1f61b-473d-53d2-965d-39dc43db3789 | ستيل ذهبي | المتر الطولي / 750.00 / ACTIVE | المتر الطولي / 750.00 / ACTIVE | WORKBOOK_06 / ACTIVE | 0 |
| AA37 | 6f4b6fab-f246-5f73-a147-fc842d0e03fa | اكريليك | المتر الطولي / 600.00 / ACTIVE | المتر الطولي / 600.00 / ACTIVE | WORKBOOK_06 / ACTIVE | 1 |
| AA38 | 1f019867-5cd2-5527-b3af-918637a214c9 | زنكور مضيء | المتر الطولي / 750.00 / ACTIVE | المتر الطولي / 750.00 / ACTIVE | WORKBOOK_06 / ACTIVE | 0 |
| AA39 | 5f2bb1be-a1d3-5b83-b17f-ba72b2e1ac01 | زنكور | المتر الطولي / 450.00 / ACTIVE | المتر الطولي / 450.00 / ACTIVE | WORKBOOK_06 / ACTIVE | 0 |
| AA40 | ea431b94-3d81-5a97-a26f-494a6628a85b | ستيل بدون بروز | المتر الطولي / 350.00 / ACTIVE | المتر الطولي / 350.00 / ACTIVE | WORKBOOK_06 / ACTIVE | 0 |
| AA41 | 4aa9962d-6d00-552b-ad34-be445a9523aa | كلادينج سادة | المتر المربع / 180.00 / ACTIVE | المتر المربع / 180.00 / ACTIVE | WORKBOOK_07 / ACTIVE | 0 |
| AA42 | 642f1a1d-d7e0-597c-9555-1cbad49f3f32 | كلادينج مموج | المتر المربع / 200.00 / ACTIVE | المتر المربع / 200.00 / ACTIVE | WORKBOOK_07 / ACTIVE | 0 |
| AA43 | f5cb15a1-d510-5cf4-80dd-3b337b51d1c9 | درع جلد | القطعة / 140.00 / ACTIVE | القطعة / 140.00 / ACTIVE | WORKBOOK_08 / ACTIVE | 0 |
| AA44 | 83b031e2-7ba5-5e3d-8e64-bd97a26a115e | درع اكريليك | القطعة / 250.00 / ACTIVE | القطعة / 250.00 / ACTIVE | WORKBOOK_08 / ACTIVE | 0 |
| AA45 | 239cb68c-5671-5211-a6c8-22ff2deee7f0 | درع زجاج | القطعة / 100.00 / ACTIVE | القطعة / 100.00 / ACTIVE | WORKBOOK_08 / ACTIVE | 0 |
| AA46 | 6d0177ab-b62d-5408-a11f-c2cc39eab142 | درع تفصيل | القطعة / 80.00 / ACTIVE | القطعة / 80.00 / ACTIVE | WORKBOOK_08 / ACTIVE | 0 |
| AA47 | 38846b47-0d18-504f-8f84-0f5aea835c41 | درع سيف | القطعة / 800.00 / ACTIVE | القطعة / 800.00 / ACTIVE | WORKBOOK_08 / ACTIVE | 0 |
| AA48 | d92a54c9-e807-569b-9b47-cb170a8f6d90 | درع خشبي | القطعة / 250.00 / ACTIVE | القطعة / 250.00 / ACTIVE | WORKBOOK_08 / ACTIVE | 0 |
| AA49 | 8e38d800-c758-57a9-b995-d1835e60834c | درع الرتبة | القطعة / 550.00 / ACTIVE | القطعة / 550.00 / ACTIVE | WORKBOOK_08 / ACTIVE | 0 |
| AA50 | bc2f6086-a0f6-5398-8607-b3cd31d180c3 | درع كريستال | القطعة / 60.00 / ACTIVE | القطعة / 60.00 / ACTIVE | WORKBOOK_08 / ACTIVE | 0 |
| AA51 | 02a54fe6-6bdf-5a72-b7c9-e77779e02171 | درع مع مجسم | القطعة / 550.00 / ACTIVE | القطعة / 550.00 / ACTIVE | WORKBOOK_08 / ACTIVE | 0 |
| AA52 | 8e2fe97b-e346-5a8b-a606-ed0da456a343 | زجاج | القطعة / 180.00 / ACTIVE | القطعة / 180.00 / ACTIVE | WORKBOOK_09 / ACTIVE | 0 |
| AA53 | ce255d59-5f26-559e-a023-9e371e2e331a | جلد | القطعة / 220.00 / ACTIVE | القطعة / 220.00 / ACTIVE | WORKBOOK_09 / ACTIVE | 0 |
| AA54 | abe65ddd-e1c2-5e10-95db-c7ce22359751 | فخمة | القطعة / 350.00 / ACTIVE | القطعة / 350.00 / ACTIVE | WORKBOOK_09 / ACTIVE | 0 |
| AA55 | a5c62230-2b25-539c-9968-446c2c813473 | تفصيل | القطعة / 150.00 / ACTIVE | القطعة / 150.00 / ACTIVE | WORKBOOK_09 / ACTIVE | 0 |
| AA56 | 016e879a-0a5f-520a-85cd-3a2c2d3dcc35 | اكريليكك | المتر المربع / 350.00 / ACTIVE | المتر المربع / 350.00 / ACTIVE | WORKBOOK_10 / ACTIVE | 0 |
| AA57 | c5a75acd-a2f2-5e69-ba55-a044b7456bfa | ستاند معدني | المتر المربع / 180.00 / ACTIVE | المتر المربع / 180.00 / ACTIVE | WORKBOOK_11 / ACTIVE | 0 |
| AA58 | 4cc7e21f-59b2-5bf8-98f4-3864326da6f3 | تصميم | القطعة / 50.00 / ACTIVE | القطعة / 50.00 / ACTIVE | WORKBOOK_12 / ACTIVE | 0 |
| CUSTOM | f3b5046e-6018-431a-83af-960c0df954d0 | زيتون | REMOVED / ABSENT | المتر الطولي / 50.00 / INACTIVE | OTHER / ACTIVE | 1 |
| P001 | 00000000-0000-4000-8400-000000000001 | طباعة بنر | متر مربع / UNPRICED / INACTIVE | متر مربع / UNPRICED / INACTIVE | PRINTING / ACTIVE | 1 |
| P002 | 00000000-0000-4000-8400-000000000002 | واجهات كلادينج | متر مربع / UNPRICED / INACTIVE | متر مربع / UNPRICED / INACTIVE | SIGNAGE / ACTIVE | 0 |
| P003 | 00000000-0000-4000-8400-000000000003 | حروف بارزة مضيئة | قطعة / UNPRICED / INACTIVE | قطعة / UNPRICED / INACTIVE | SIGNAGE / ACTIVE | 0 |
| P004 | 00000000-0000-4000-8400-000000000004 | طباعة استيكرات | متر مربع / UNPRICED / INACTIVE | متر مربع / UNPRICED / INACTIVE | PRINTING / ACTIVE | 0 |
| P005 | 00000000-0000-4000-8400-000000000005 | تركيب استيكر سيارات | خدمة / UNPRICED / INACTIVE | خدمة / UNPRICED / INACTIVE | INSTALLATION / ACTIVE | 0 |
| P006 | 00000000-0000-4000-8400-000000000006 | تصنيع ستاندات | قطعة / UNPRICED / INACTIVE | قطعة / UNPRICED / INACTIVE | FABRICATION / ACTIVE | 0 |
| P007 | 00000000-0000-4000-8400-000000000007 | طباعة أعلام | قطعة / UNPRICED / INACTIVE | قطعة / UNPRICED / INACTIVE | PROMOTIONAL / ACTIVE | 0 |
| P008 | 00000000-0000-4000-8400-000000000008 | مطبوعات ورقية | قطعة / UNPRICED / INACTIVE | قطعة / UNPRICED / INACTIVE | PRINTING / ACTIVE | 1 |
| P009 | 00000000-0000-4000-8400-000000000009 | لوحات إرشادية | قطعة / UNPRICED / INACTIVE | قطعة / UNPRICED / INACTIVE | SIGNAGE / ACTIVE | 0 |
| P010 | 00000000-0000-4000-8400-000000000010 | طباعة تيشيرتات وملبوسات | قطعة / UNPRICED / INACTIVE | قطعة / UNPRICED / INACTIVE | PROMOTIONAL / ACTIVE | 0 |
| P011 | 00000000-0000-4000-8400-000000000011 | تصنيع دروع أكريليك | قطعة / UNPRICED / INACTIVE | قطعة / UNPRICED / INACTIVE | FABRICATION / ACTIVE | 0 |
| P012 | 00000000-0000-4000-8400-000000000012 | طباعة أختام | قطعة / UNPRICED / INACTIVE | قطعة / UNPRICED / INACTIVE | FABRICATION / ACTIVE | 0 |
| P013 | 00000000-0000-4000-8400-000000000013 | قواعد مكتب | قطعة / UNPRICED / INACTIVE | قطعة / UNPRICED / INACTIVE | PROMOTIONAL / ACTIVE | 0 |
| P014 | 00000000-0000-4000-8400-000000000014 | دروع كريستال | قطعة / UNPRICED / INACTIVE | قطعة / UNPRICED / INACTIVE | PROMOTIONAL / ACTIVE | 0 |
| P015 | 00000000-0000-4000-8400-000000000015 | تصميم هوية بصرية | خدمة / UNPRICED / INACTIVE | خدمة / UNPRICED / INACTIVE | DESIGN / ACTIVE | 0 |
| P016 | 00000000-0000-4000-8400-000000000016 | طباعة منتجات دعائية | قطعة / UNPRICED / INACTIVE | قطعة / UNPRICED / INACTIVE | PROMOTIONAL / ACTIVE | 0 |
| P017 | 00000000-0000-4000-8400-000000000017 | طباعة فلكس | متر مربع / UNPRICED / INACTIVE | متر مربع / UNPRICED / INACTIVE | PRINTING / ACTIVE | 0 |
| P018 | 00000000-0000-4000-8400-000000000018 | طباعة استيكر شفاف | متر مربع / UNPRICED / INACTIVE | متر مربع / UNPRICED / INACTIVE | PRINTING / ACTIVE | 0 |
| P019 | 00000000-0000-4000-8400-000000000019 | طباعة استيكر أرضيات | متر مربع / UNPRICED / INACTIVE | متر مربع / UNPRICED / INACTIVE | PRINTING / ACTIVE | 0 |
| P020 | 00000000-0000-4000-8400-000000000020 | طباعة كانفاس | متر مربع / UNPRICED / INACTIVE | متر مربع / UNPRICED / INACTIVE | PRINTING / ACTIVE | 0 |
| P021 | 00000000-0000-4000-8400-000000000021 | طباعة مباشرة على أكريليك | متر مربع / UNPRICED / INACTIVE | متر مربع / UNPRICED / INACTIVE | PRINTING / ACTIVE | 0 |
| P022 | 00000000-0000-4000-8400-000000000022 | طباعة مباشرة على فوركس | متر مربع / UNPRICED / INACTIVE | متر مربع / UNPRICED / INACTIVE | PRINTING / ACTIVE | 0 |
| P023 | 00000000-0000-4000-8400-000000000023 | طباعة بوسترات | قطعة / UNPRICED / INACTIVE | قطعة / UNPRICED / INACTIVE | PRINTING / ACTIVE | 0 |
| P024 | 00000000-0000-4000-8400-000000000024 | رول أب | قطعة / UNPRICED / INACTIVE | قطعة / 55.00 / INACTIVE | SIGNAGE / ACTIVE | 2 |
| P025 | 00000000-0000-4000-8400-000000000025 | قص استيكر | متر مربع / UNPRICED / INACTIVE | متر مربع / UNPRICED / INACTIVE | FABRICATION / ACTIVE | 0 |
| P026 | 00000000-0000-4000-8400-000000000026 | قص وحفر ليزر | خدمة / UNPRICED / INACTIVE | خدمة / UNPRICED / INACTIVE | FABRICATION / ACTIVE | 0 |
| P027 | 00000000-0000-4000-8400-000000000027 | تصميم جرافيك | خدمة / UNPRICED / INACTIVE | خدمة / 55.00 / INACTIVE | DESIGN / ACTIVE | 2 |
| P028 | 00000000-0000-4000-8400-000000000028 | تغليف مطبوعات بطبقة حماية | متر مربع / UNPRICED / INACTIVE | متر مربع / UNPRICED / INACTIVE | PRINTING / ACTIVE | 0 |
| P029 | 00000000-0000-4000-8400-000000000029 | تركيب لوحات | خدمة / UNPRICED / INACTIVE | خدمة / UNPRICED / INACTIVE | INSTALLATION / ACTIVE | 0 |
| P030 | 00000000-0000-4000-8400-000000000030 | تركيب مطبوعات على الجدران | متر مربع / UNPRICED / INACTIVE | متر مربع / 30.00 / INACTIVE | INSTALLATION / ACTIVE | 6 |

## Exact categories

| UUID | Code | Name | Fresh active | Current active |
| --- | --- | --- | --- | --- |
| 00000000-0000-4000-8000-000000000001 | PRINTING | الطباعة | True | True |
| 00000000-0000-4000-8000-000000000002 | SIGNAGE | اللوحات والواجهات | True | True |
| 00000000-0000-4000-8000-000000000003 | PROMOTIONAL | المنتجات الدعائية | True | True |
| 00000000-0000-4000-8000-000000000004 | DESIGN | التصميم والهوية | True | True |
| 00000000-0000-4000-8000-000000000005 | FABRICATION | التصنيع والقص | True | True |
| 00000000-0000-4000-8000-000000000006 | INSTALLATION | التركيب | True | True |
| 00000000-0000-4000-8000-000000000007 | OTHER | أخرى | True | True |
| 01d78849-b282-5eff-af0d-26937eb9ecef | WORKBOOK_12 | تصميم | True | True |
| 0aa6472f-0308-52a0-95b7-c99322462152 | WORKBOOK_11 | ستاند | True | True |
| 0ff34b00-898e-53be-9acc-5b1724ddfe9f | WORKBOOK_10 | خامات | True | True |
| 13628aa3-8c11-5f97-a32c-a21d5e0c401f | WORKBOOK_08 | درع | True | True |
| 188de02e-8e9f-5e3c-a950-d09218459277 | WORKBOOK_09 | لوحة مكتبية | True | True |
| 29e0f630-55b6-5b53-b133-fc1db3c8bb0e | WORKBOOK_04 | صندوق | True | True |
| 414a4578-8311-5a44-984d-436ae7633891 | WORKBOOK_02 | لوحات | True | True |
| 73f8baf2-a03f-5e65-a609-74e3277a10c1 | WORKBOOK_07 | جدران | True | True |
| 79f3af60-3ee7-59cf-9f57-fe5ddea8643a | WORKBOOK_01 | طباعة | True | True |
| 8f56993c-6f02-5f9c-9774-bd88bb4a67a1 | WORKBOOK_03 | بروش | True | True |
| cafaef7a-ec9c-5a6b-a111-2b4e5cd0ce57 | WORKBOOK_05 | طباعة ورقية | True | True |
| fa81d0f8-051c-5ec9-be0e-8de90c44105d | WORKBOOK_06 | أحرف بارزة | True | True |

## Complete current option inventory

| Item code / UUID | Option UUID | Position | Label | Rule | Value | Exclusive group |
| --- | --- | --- | --- | --- | --- | --- |
| AA06 / 01df52ea-d488-5b34-aa85-f2166e59cf66 | c19323b3-189f-5675-80d0-a67ab629a6ed | 1 | أوتاماتيك | ITEM_ADD | 50.00 | — |
| AA35 / 0244ef93-eae7-50ef-9850-10d0cf4bb280 | f0dba1e8-e89e-58a7-8f70-3771447c9e51 | 1 | هل الحرف البارز شعار | PERCENT | 50.00 | — |
| AA35 / 0244ef93-eae7-50ef-9850-10d0cf4bb280 | 230a558d-6d0e-5bbc-9394-4bed8e8aa1d5 | 2 | هل يوجد إضائة إضافية؟ | UNIT_ADD | 150.00 | — |
| AA01 / 114fe9c2-d8d0-5afd-88fd-6b2abde8aba2 | 2562d687-845c-5d76-9cfe-d1ffb81540d2 | 1 | مع قص | UNIT_ADD | 25.00 | — |
| AA01 / 114fe9c2-d8d0-5afd-88fd-6b2abde8aba2 | fb16beda-58db-5d2a-a22e-d2d5a8e90807 | 2 | مع تركيب خارجي | UNIT_ADD | 30.00 | — |
| AA36 / 13a1f61b-473d-53d2-965d-39dc43db3789 | 3e35f0ed-a8d6-5422-abd4-50ff2cac0f6a | 1 | هل الحرف البارز شعار | PERCENT | 50.00 | — |
| AA36 / 13a1f61b-473d-53d2-965d-39dc43db3789 | f9196994-e651-52b5-a0f2-d5167ce8488a | 2 | هل يوجد إضائة إضافية؟ | UNIT_ADD | 150.00 | — |
| AA38 / 1f019867-5cd2-5527-b3af-918637a214c9 | 0fcfee9b-c3ad-572f-9e7f-44a06e1d5f55 | 1 | هل الحرف البارز شعار | PERCENT | 50.00 | — |
| AA38 / 1f019867-5cd2-5527-b3af-918637a214c9 | 955f1203-0e50-56e4-9b7e-1039e8b663e2 | 2 | هل يوجد إضائة إضافية؟ | UNIT_ADD | 150.00 | — |
| AA45 / 239cb68c-5671-5211-a6c8-22ff2deee7f0 | b5e5eaf9-330b-5edf-bec1-6ee545ce3182 | 1 | مقاس وسط | UNIT_REPLACE | 140.00 | SIZE |
| AA45 / 239cb68c-5671-5211-a6c8-22ff2deee7f0 | a641d069-2a5a-59b9-be2c-4727077e9bc0 | 2 | مقاس كبير | UNIT_REPLACE | 180.00 | SIZE |
| AA47 / 38846b47-0d18-504f-8f84-0f5aea835c41 | 1bcc6e44-0ba0-5b2e-8fb8-d0d76badf458 | 1 | مقاس وسط | UNIT_REPLACE | 900.00 | SIZE |
| AA47 / 38846b47-0d18-504f-8f84-0f5aea835c41 | aae5c28c-1885-5329-830a-b24f6139e7c6 | 2 | مقاس كبير | UNIT_REPLACE | 1200.00 | SIZE |
| AA27 / 5d2e79e3-fe9a-530d-bafe-4c0f47850cca | 39c605b8-93dd-57b5-8edf-a08d332e7e78 | 1 | سماكة 6 mm | UNIT_ADD | 150.00 | — |
| AA39 / 5f2bb1be-a1d3-5b83-b17f-ba72b2e1ac01 | 9c79eb09-7157-5749-b9c8-5461f1c50651 | 1 | هل الحرف البارز شعار | PERCENT | 50.00 | — |
| AA39 / 5f2bb1be-a1d3-5b83-b17f-ba72b2e1ac01 | 3f11242a-db20-5fa4-81e6-92ded486e8a6 | 2 | هل يوجد إضائة إضافية؟ | UNIT_ADD | 150.00 | — |
| AA05 / 6468da56-15f8-5d4d-a73c-d2546eb0b2f2 | fe38a715-b2fd-55fb-b238-ce2a19b82bee | 1 | الطباعة على وجهين | UNIT_ADD | 20.00 | — |
| AA46 / 6d0177ab-b62d-5408-a11f-c2cc39eab142 | 9bfd1721-27d4-56fc-aff3-2986509020dc | 1 | مقاس وسط | UNIT_REPLACE | 160.00 | SIZE |
| AA46 / 6d0177ab-b62d-5408-a11f-c2cc39eab142 | e3b23d65-334f-5a8e-a448-97e417badbfb | 2 | مقاس كبير | UNIT_REPLACE | 200.00 | SIZE |
| AA46 / 6d0177ab-b62d-5408-a11f-c2cc39eab142 | 77f5ac4f-c7d0-5efe-977c-6cba518f55e1 | 3 | كبير جدا | UNIT_REPLACE | 250.00 | SIZE |
| AA02 / 6ec9906c-615b-5e1a-91d8-7e9a6fdeaee7 | 9a535847-a08d-54d3-b898-9f1dc046026d | 1 | مع حلقات | ITEM_ADD | 10.00 | — |
| AA02 / 6ec9906c-615b-5e1a-91d8-7e9a6fdeaee7 | 8d13dd3a-ec58-5f30-b893-6bb6b899bc3b | 2 | مع تركيب خارجي | UNIT_ADD | 30.00 | — |
| AA37 / 6f4b6fab-f246-5f73-a147-fc842d0e03fa | a24328cf-1f42-55ae-bdf6-d6009f97c392 | 1 | هل الحرف البارز شعار | PERCENT | 50.00 | — |
| AA37 / 6f4b6fab-f246-5f73-a147-fc842d0e03fa | 38bc0aa8-a433-58a5-9640-b70acd311258 | 2 | هل يوجد إضائة إضافية؟ | UNIT_ADD | 150.00 | — |
| AA37 / 6f4b6fab-f246-5f73-a147-fc842d0e03fa | f6ba57f7-b134-4b24-a2ec-0b2b3da67006 | 3 | هل السماكة 6مم | PERCENT | 100.00 | ACRYLIC_THICKNESS |
| AA37 / 6f4b6fab-f246-5f73-a147-fc842d0e03fa | f6ba57f7-b134-4b24-a2ec-0b2b3da67008 | 4 | هل السماكة 8مم | PERCENT | 170.00 | ACRYLIC_THICKNESS |
| AA37 / 6f4b6fab-f246-5f73-a147-fc842d0e03fa | f6ba57f7-b134-4b24-a2ec-0b2b3da67010 | 5 | هل السماكة 10مم | PERCENT | 200.00 | ACRYLIC_THICKNESS |
| AA07 / 72d0f368-94ff-5077-afb0-2da0212fc60c | 51cf1614-ab9a-534b-bfb2-e30f510ed39d | 1 | مع تركيب خارجي | UNIT_ADD | 30.00 | — |
| AA04 / 7c0be92c-82ee-541f-b842-36d796befbdb | 0accfc52-1f49-5f6b-b30d-f5d9becfde0d | 1 | الطباعة على وجهين | UNIT_ADD | 15.00 | — |
| AA44 / 83b031e2-7ba5-5e3d-8e64-bd97a26a115e | 325102d9-8ec8-565b-aff9-7b2e0a335f0a | 1 | مقاس وسط | UNIT_REPLACE | 300.00 | SIZE |
| AA44 / 83b031e2-7ba5-5e3d-8e64-bd97a26a115e | fccb52f9-50fa-5aca-9a78-3a3810958edd | 2 | مقاس كبير | UNIT_REPLACE | 350.00 | SIZE |
| AA52 / 8e2fe97b-e346-5a8b-a606-ed0da456a343 | 39c6b1ea-955b-599d-aa2a-e0d0b112114c | 1 | مقاس وسط | UNIT_REPLACE | 220.00 | SIZE |
| AA52 / 8e2fe97b-e346-5a8b-a606-ed0da456a343 | 987bec1b-c078-5820-a477-a9f9c8591be1 | 2 | مقاس كبير | UNIT_REPLACE | 260.00 | SIZE |
| AA55 / a5c62230-2b25-539c-9968-446c2c813473 | 87586147-2d14-5910-aa08-3c9309b78bdb | 1 | مقاس وسط | UNIT_REPLACE | 200.00 | SIZE |
| AA55 / a5c62230-2b25-539c-9968-446c2c813473 | 1d7d7ce5-ddec-5bd2-ab21-7deae4858ab8 | 2 | مقاس كبير | UNIT_REPLACE | 250.00 | SIZE |
| AA55 / a5c62230-2b25-539c-9968-446c2c813473 | 5fa53c0e-7c8f-5ea1-bb2f-8191fe0f7d5c | 3 | كبير جدا | UNIT_REPLACE | 300.00 | SIZE |
| AA33 / b12817e9-a90a-5efb-ac24-d72f8d17a8ef | 4f0b1cab-2340-5517-9636-18879e1d1902 | 1 | مقاس A5 | PERCENT | -50.00 | — |
| AA08 / b8a23a78-6d41-5cce-8912-6025695be4c2 | 7b59b4b4-2b89-5d89-912e-8c3e19900a46 | 1 | مع تركيب خارجي | UNIT_ADD | 30.00 | — |
| AA50 / bc2f6086-a0f6-5398-8607-b3cd31d180c3 | 54e750da-ad5e-5562-922e-8ecf613c5666 | 1 | مقاس وسط | UNIT_REPLACE | 90.00 | SIZE |
| AA50 / bc2f6086-a0f6-5398-8607-b3cd31d180c3 | c58a55cc-5986-55c5-8e84-0c39a099707f | 2 | مقاس كبير | UNIT_REPLACE | 120.00 | SIZE |
| AA53 / ce255d59-5f26-559e-a023-9e371e2e331a | 3adf6386-c352-5659-8107-61b8049e82c7 | 1 | مقاس وسط | UNIT_REPLACE | 260.00 | SIZE |
| AA53 / ce255d59-5f26-559e-a023-9e371e2e331a | 41e64aac-15e0-58f5-ac35-431f89c0377d | 2 | مقاس كبير | UNIT_REPLACE | 300.00 | SIZE |
| AA48 / d92a54c9-e807-569b-9b47-cb170a8f6d90 | 99167150-f356-50a9-843a-fdb83bc0b707 | 1 | مقاس وسط | UNIT_REPLACE | 300.00 | SIZE |
| AA48 / d92a54c9-e807-569b-9b47-cb170a8f6d90 | 1742ba8b-d16f-50f0-951c-01525f3f52d5 | 2 | مقاس كبير | UNIT_REPLACE | 350.00 | SIZE |
| AA40 / ea431b94-3d81-5a97-a26f-494a6628a85b | ea0e36a9-df45-576e-895e-9da7dfe602b8 | 1 | هل الحرف البارز شعار | PERCENT | 50.00 | — |
| AA40 / ea431b94-3d81-5a97-a26f-494a6628a85b | 98c3ccf8-45a5-57a8-a5ac-d8edc4f36d29 | 2 | هل يوجد إضائة إضافية؟ | UNIT_ADD | 150.00 | — |
| AA43 / f5cb15a1-d510-5cf4-80dd-3b337b51d1c9 | 02b7a61c-f267-5f9e-aabe-4f38d4037c30 | 1 | مقاس وسط | UNIT_REPLACE | 160.00 | SIZE |
| AA43 / f5cb15a1-d510-5cf4-80dd-3b337b51d1c9 | a0d63551-507a-57c1-8a72-ba0a8d9ef17d | 2 | مقاس كبير | UNIT_REPLACE | 200.00 | SIZE |
| AA34 / f5cdde1e-0774-5c75-aac5-9a30f429474c | e1a10187-063c-5efd-8d55-65e083071975 | 1 | هل الحرف البارز شعار | PERCENT | 50.00 | — |
| AA34 / f5cdde1e-0774-5c75-aac5-9a30f429474c | 1d879cdc-f792-52fd-8cf3-0ce0bf0ba160 | 2 | هل يوجد إضائة إضافية؟ | UNIT_ADD | 150.00 | — |

## Approval decisions required

Name the accountable business approver and confirm whether this development export is the intended source. Review all current rows, including CUSTOM and altered historical starters, rather than approving AA codes alone. Specify corrections or explicit acceptance of the exact prices, units, item/category states and all option rules; approvals must bind the export/reconciliation SHA-256. No default approval is inferred.

Only exact `المتر الطولي` uses length × count / 100 and exact `المتر المربع` uses length × width × count / 10000, with centimetres and quantity rounded to three decimals. Other text, including historical `متر مربع`, uses item count in configured pricing. Changing a unit spelling can change the formula. Quantities must match the server calculation.

Options apply UNIT_REPLACE, then PERCENT, then UNIT_ADD / ITEM_ADD; ITEM_ADD is per item count, not measured quantity. At most three distinct options may be selected and a group permits one choice. AA37 base 600.00 has 6/8/10 mm +100/+170/+200% (2×/2.7×/3×), before later add-ons. AA54 unpriced size labels are absent. A manual override replaces the unit and zeroes item add-ons while retaining selected specifications and price-review metadata.

Selectable requires item active, category active and positive price. The manager inactive filter selects item.active=false, so an active item in an inactive category is excluded from active selection but not returned by the inactive-item filter. The all filter is necessary for reconciliation.

The current administration API edits only nameAr/categoryId/kind/unit/grossPrice/active, with decimal-string money and If-Match current version. It does not expose option/category/description/material/warranty/hour editing. Do not invent an option administration endpoint. Any approved option/schema change requires a separately reviewed forward change; never edit an applied seed migration.

DELETE retires referenced items and P001–P030 historical seed IDs. An unused workbook AA row is not protected by the historical-ID predicate and can be hard-deleted, with its options cascading. Do not bulk delete or duplicate/import items to reconcile values. Existing saved order and document snapshots retain historical values.

After explicit approval, use the authorized catalog administration flow for supported fields, preserve order snapshots, and export the approved target again. Compare its exact values and hashes against approved decisions and real agency preview/printed samples. Production application, installed acceptance and launch remain NOT RUN / NOT APPROVED.

Fresh export SHA-256: `ef3c0a35e3813b870786574925cfaf6816dabc6a92f8b2d83340730e0283cfda`
Current development export SHA-256: `ac66244479964a4410e5f1709e41d19891f7c59b17f3955e2225d615e605208a`
Reconciliation SHA-256: `063ae276fa9e32f7499372562b0a0d0f7c352d02fd11b1147c3d560f1b8c980a`

See catalog-commercial-reconciliation.json for every field-level difference, catalog-commercial-approval-register.json for pending decisions, and catalog-commercial-verification.txt for execution evidence.
