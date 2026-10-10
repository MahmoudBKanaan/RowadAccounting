package com.rowad.documents;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;

/** Test-only historical INSERT fixture using classes from the exact reviewed JAR. */
public final class LegacyReceiptFixture {
    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !(args[2].equals("receipt-v2") || args[2].equals("receipt-v3")))
            throw new IllegalArgumentException("Explicit supported fixture template required");
        Path input = Path.of(args[0]), output = Path.of(args[1]);
        ObjectMapper json = new ObjectMapper();
        @SuppressWarnings("unchecked")
        Map<String,Object> payload = json.readValue(Files.readString(input), Map.class);
        var source = new DocumentSnapshot(payload, "not used", args[2], null, null);
        var restored = new TaxInvoicePreviewService(null,null,null).input(source);
        if (restored.logo() != null || restored.company().logoAssetId() != null)
            throw new IllegalArgumentException("Historical fixture explicitly has no logo");
        var legacy = new java.util.LinkedHashMap<>(new ReceiptSnapshotFactory().create(restored).payload());
        legacy.put("assets", DocumentSnapshotContent.assets(restored.company(), null, args[2]));
        String html = args[2].equals("receipt-v2") ? ReceiptTemplateV2.render(restored) : ReceiptTemplateV3.render(restored);
        var document = new DocumentSnapshot(legacy,html,args[2],null,null);
        com.rowad.documents.render.TrustedSnapshotHtmlPolicy.validate(java.util.UUID.randomUUID(),document);
        Files.createDirectories(output);
        Files.writeString(output.resolve("snapshot.json"),json.writeValueAsString(legacy));
        Files.writeString(output.resolve("original.html"),html);
        Files.writeString(output.resolve("derived-base.html"),TaxInvoicePreviewTemplateV2.render(restored));
        System.out.println("PASS exact-JAR historical " + args[2] + " INSERT input");
    }
}
