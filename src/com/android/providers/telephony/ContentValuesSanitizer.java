/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.providers.telephony;

import android.content.ContentValues;
import java.util.Locale;
import java.util.Map;

/**
 * Utility class for sanitizing ContentValues objects by converting all the string keys to
 * lowercase.
 *
 * <p> Many keys in TelephonyProvider are directly mapped to column names in the mmssms.db database.
 * Since SQLite column names are case-insensitive, the filtering and column validation must be done
 * against sanitized keys for consistency.
 */
public final class ContentValuesSanitizer {
    private ContentValuesSanitizer() {}

    /**
     * Normalizes the keys of a ContentValues object by converting all the string keys to
     * lowercase.
     *
     * <p> In case of duplicate keys, the last one will be selected.
     *
     * @param clientValues The ContentValues object to normalize.
     * @return A new ContentValues object with the keys normalized to lowercase.
     */
    public static ContentValues normalizeKeys(ContentValues clientValues) {
        if (clientValues == null) {
            return null;
        }
        ContentValues normalized = new ContentValues(clientValues.size());
        for (Map.Entry<String, Object> entry : clientValues.valueSet()) {
            String lowerKey = entry.getKey().toLowerCase(Locale.US);
            Object value = entry.getValue();
            switch (value) {
                case null -> normalized.putNull(lowerKey);
                case String s -> normalized.put(lowerKey, s);
                case Byte b -> normalized.put(lowerKey, b);
                case Short s -> normalized.put(lowerKey, s);
                case Integer i -> normalized.put(lowerKey, i);
                case Long l -> normalized.put(lowerKey, l);
                case Float f -> normalized.put(lowerKey, f);
                case Double d -> normalized.put(lowerKey, d);
                case Boolean b -> normalized.put(lowerKey, b);
                case byte[] bArray -> normalized.put(lowerKey, bArray);
                default -> normalized.put(lowerKey, value.toString());
            }
        }
        return normalized;
    }
}