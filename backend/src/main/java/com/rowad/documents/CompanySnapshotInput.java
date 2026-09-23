package com.rowad.documents;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Value copied at issuance; old document renderers must never query current settings. */
public record CompanySnapshotInput(String legalName, String commercialRegistration,
        String vatRegistration, String address, String phone, String email,
        String website, String currency, String timeZone, UUID logoAssetId,
        Integer logoVersion, long settingsVersion) {

    public Map<String, Object> asSnapshotMap() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("legalName", legalName);
        values.put("commercialRegistration", commercialRegistration);
        values.put("vatRegistration", vatRegistration);
        values.put("address", address);
        values.put("phone", phone);
        values.put("email", email);
        values.put("website", website);
        values.put("currency", currency);
        values.put("timeZone", timeZone);
        values.put("logoAssetId", logoAssetId == null ? null : logoAssetId.toString());
        values.put("logoVersion", logoVersion);
        values.put("settingsVersion", settingsVersion);
        return Collections.unmodifiableMap(values);
    }
}
